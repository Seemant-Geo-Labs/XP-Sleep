package com.seemantgeolabs.xpsleep.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.*
import com.seemantgeolabs.xpsleep.core.BioSignals
import com.seemantgeolabs.xpsleep.core.BleInput
import com.seemantgeolabs.xpsleep.core.BleRole
import com.seemantgeolabs.xpsleep.core.limitedTo
import java.io.Closeable
import java.util.UUID

fun Context.granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

fun bluetoothPermissions() = if (Build.VERSION.SDK_INT >= 31)
    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

fun Context.canConnect() = Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT)

data class SensorDevice(val name: String, val address: String, val paired: Boolean)

private fun uuid(code: String) = UUID.fromString("0000$code-0000-1000-8000-00805f9b34fb")
private val heartService = uuid("180d")
private val oximeterService = uuid("1822")
private val batteryService = uuid("180f")
private val batteryLevel = uuid("2a19")
private val heart = uuid("2a37")
private val spot = uuid("2a5e")
private val continuous = uuid("2a5f")
private val cccd = uuid("2902")

@SuppressLint("MissingPermission")
class SensorScan(
    private val context: Context,
    private val update: (List<SensorDevice>, String) -> Unit,
) : Closeable {
    private val devices = linkedMapOf<String, SensorDevice>()
    private val main = Handler(Looper.getMainLooper())
    private var scanner: BluetoothLeScanner? = null
    private var current: ScanCallback? = null
    private var oxygenOnly = false
    private var excluded = emptySet<String>()
    private fun newCallback() = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            if (current === this && context.canConnect()) runCatching {
                add(result.device, result.scanRecord?.deviceName)
                report()
            }
        }
        override fun onScanFailed(errorCode: Int) {
            if (current !== this) return
            close()
            update(devices.values.toList(), "Scan unavailable ($errorCode). Check Bluetooth and try again.")
        }
    }

    private fun add(device: BluetoothDevice, name: String? = null) {
        if (device.address in excluded) return
        devices[device.address] = SensorDevice(
            (name ?: device.name).orEmpty().trim().ifBlank { "Bluetooth sensor" }.limitedTo(128),
            device.address, device.bondState == BluetoothDevice.BOND_BONDED,
        )
    }

    private fun report() = update(devices.values.toList(),
        if (oxygenOnly) "Looking for pulse oximeters…" else "Looking for nearby sensors…")

    fun start(oximeter: Boolean, selected: Set<String>) {
        close()
        oxygenOnly = oximeter
        excluded = selected
        if (!bluetoothPermissions().all(context::granted)) {
            update(emptyList(), "Allow nearby devices to find sensors.")
            return
        }
        try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null || !adapter.isEnabled) {
                update(emptyList(), "Turn on Bluetooth to find a sensor.")
                return
            }
            devices.clear()
            adapter.bondedDevices.filter { it.type != BluetoothDevice.DEVICE_TYPE_CLASSIC }.forEach { add(it) }
            scanner = requireNotNull(adapter.bluetoothLeScanner)
            val callback = newCallback()
            current = callback
            val services = if (oximeter) listOf(oximeterService) else listOf(heartService, oximeterService)
            val filters = services.map {
                ScanFilter.Builder().setServiceUuid(ParcelUuid(it)).build()
            }
            scanner?.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            report()
            main.postDelayed({
                close()
                update(devices.values.toList(), if (devices.isEmpty()) "No sensor found. Wake it and try again." else "Scan complete.")
            }, 15_000)
        } catch (_: Exception) {
            close()
            update(emptyList(), "Couldn’t scan. Check permissions and Bluetooth.")
        }
    }

    override fun close() {
        val callback = current
        current = null
        main.removeCallbacksAndMessages(null)
        if (callback != null) runCatching { scanner?.stopScan(callback) }
        scanner = null
    }
}

/** Serializes GATT operations; only one descriptor write can be pending at once. */
@SuppressLint("MissingPermission")
internal class BleLink(
    private val context: Context, private val input: BleInput,
    private val window: SensorWindow,
) : Closeable {
    private val handler = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private val pending = ArrayDeque<BluetoothGattCharacteristic>()
    @Volatile private var closed = false
    private var subscribed = 0
    private var heartSubscribed = false
    private var receiving = false
    private val timeout = Runnable { if (!closed) retry("No readings yet") }

    private fun status(text: String) {
        if (input.role == BleRole.OXYGEN) window.oxygenStatus = text else window.btStatus = text
    }

    fun start() {
        status("Connecting…")
        handler.post { connect() }
    }
    private fun connect() {
        if (closed) return
        if (!context.canConnect()) { status("Nearby devices permission needed"); return }
        try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null || !adapter.isEnabled) { retry("Bluetooth is off"); return }
            status("Connecting…")
            subscribed = 0
            heartSubscribed = false
            receiving = false
            pending.clear()
            gatt = adapter.getRemoteDevice(input.address).connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            handler.postDelayed(timeout, 45_000)
        } catch (_: Exception) { retry("Can’t connect") }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, result: Int, state: Int) {
            handler.post {
                if (g !== gatt || closed) return@post
                if (result == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) {
                    status("Checking sensor…")
                    if (!runCatching { g.discoverServices() }.getOrDefault(false)) retry("Service discovery failed")
                } else if (state == BluetoothProfile.STATE_DISCONNECTED || result != BluetoothGatt.GATT_SUCCESS)
                    retry("Disconnected")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, result: Int) {
            handler.post {
                if (g !== gatt || closed) return@post
                if (result != BluetoothGatt.GATT_SUCCESS) { retry("Can’t read services"); return@post }
                if (input.role.acceptsHeart()) g.getService(heartService)?.getCharacteristic(heart)?.let(pending::addLast)
                val plx = g.getService(oximeterService)
                plx?.getCharacteristic(continuous)?.let(pending::addLast)
                plx?.getCharacteristic(spot)?.let(pending::addLast)
                if (pending.isEmpty()) {
                    status(if (input.role == BleRole.OXYGEN) "No standard pulse oximeter service"
                        else "No standard HR or pulse oximeter service")
                    disconnect()
                } else subscribe(g)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, result: Int) {
            handler.post {
                if (closed || g !== gatt) return@post
                if (result == BluetoothGatt.GATT_SUCCESS) {
                    subscribed++
                    if (descriptor.characteristic.uuid == heart) heartSubscribed = true
                }
                subscribe(g)
            }
        }

        @Deprecated("Callback for Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            c.value?.let { changed(g, c.uuid, it.copyOf()) }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            changed(g, c.uuid, value)
        }

        @Deprecated("Callback for Android 12 and older")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            batteryRead(g, c.uuid, c.value, status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            batteryRead(g, c.uuid, value, status)
        }
    }

    /** Optional reads come after all measurement subscriptions. A failed read leaves tracking alone. */
    private fun readBattery(g: BluetoothGatt) {
        if (closed || g !== gatt) return
        val level = g.getService(batteryService)?.getCharacteristic(batteryLevel) ?: return
        if (level.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0) return
        if (!runCatching { g.readCharacteristic(level) }.getOrDefault(false)) window.battery(input.role, null)
    }

    private fun batteryRead(g: BluetoothGatt, id: UUID, value: ByteArray?, status: Int) {
        if (id != batteryLevel) return
        val percent = if (status == BluetoothGatt.GATT_SUCCESS) value?.let(BioSignals::battery) else null
        handler.post {
            if (closed || g !== gatt) return@post
            window.battery(input.role, percent)
            if (percent != null) handler.postDelayed({ readBattery(g) }, 15 * 60_000L)
        }
    }

    private fun changed(g: BluetoothGatt, id: UUID, value: ByteArray) {
        val received = SystemClock.elapsedRealtime()
        val data = when (id) {
            heart -> BioSignals.heart(value)
            continuous, spot -> BioSignals.oximeter(value, spotCheck = id == spot)
            else -> null
        }
        val noContact = id == heart && data == null && BioSignals.noContact(value)
        handler.post {
            if (closed || g !== gatt) return@post
            if (data == null) {
                if (id != heart || !heartSubscribed) return@post
                if (!noContact) return@post window.invalidBeats(received)
                window.noContact(received)
            } else {
                val reading = input.role.reading(data, id == heart, heartSubscribed) ?: return@post
                window.pulse(reading, received)
                status("Connected")
            }
            receiving = true
            handler.removeCallbacks(timeout)
            handler.postDelayed(timeout, 120_000)
        }
    }

    private fun subscribe(g: BluetoothGatt) {
        while (pending.isNotEmpty()) {
            val c = pending.removeFirst()
            if (c.uuid != heart && !input.role.acceptsOximeter(heartSubscribed)) continue
            if (enable(g, c)) return
        }
        if (subscribed == 0) return retry("Can’t subscribe to this sensor")
        if (!receiving) status("Connected · waiting for data")
        readBattery(g)
    }

    @Suppress("DEPRECATION")
    private fun enable(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        val descriptor = c.getDescriptor(cccd) ?: return false
        val mode = when {
            c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            else -> return false
        }
        return runCatching {
            if (!g.setCharacteristicNotification(c, true)) false
            else if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(descriptor, mode) == BluetoothStatusCodes.SUCCESS
            else { descriptor.value = mode; g.writeDescriptor(descriptor) }
        }.getOrDefault(false)
    }

    private fun disconnect() {
        handler.removeCallbacksAndMessages(null)
        val old = gatt
        gatt = null
        runCatching { old?.disconnect() }
        runCatching { old?.close() }
    }

    private fun retry(reason: String) {
        disconnect()
        if (closed) return
        window.lost(input.role)
        status("$reason · retrying in 30 s")
        handler.postDelayed({ connect() }, 30_000)
    }

    override fun close() {
        closed = true
        handler.post { disconnect() }
    }
}
