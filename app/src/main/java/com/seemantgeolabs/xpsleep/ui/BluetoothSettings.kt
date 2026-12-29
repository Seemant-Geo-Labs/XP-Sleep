package com.seemantgeolabs.xpsleep.ui

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.BleSensor
import com.seemantgeolabs.xpsleep.core.Preferences
import com.seemantgeolabs.xpsleep.sensors.*

@Composable
internal fun BluetoothSettings(vm: SleepModel, prefs: Preferences) {
    Section("Bluetooth sensor")
    Hint("Use a Bluetooth LE device with the standard Heart Rate or Pulse Oximeter service. Some watches use a private protocol.")
    if (Build.VERSION.SDK_INT < 31) {
        Gap()
        Hint("Android requires location permission for Bluetooth scanning. XP-Sleep does not read your location.")
    }
    val primary = prefs.bleAddress.isNotEmpty()
    val oxygen = prefs.oximeter
    if (primary) {
        ListRow(Icons.Rounded.Bluetooth, prefs.bleName.ifBlank { "Primary sensor" }, prefs.bleAddress,
            tail = { TextButton({ vm.settings { it.copy(bleAddress = "", bleName = "") } }) { Text("Forget") } })
        if (!prefs.motion && !prefs.sonar) {
            Hint("Pulse alone can miss time awake. If the phone is on your mattress, turn on Phone motion too.",
                color = palette.tertiary)
            Gap(8)
        }
    }
    if (oxygen != null) {
        ListRow(Icons.Rounded.Bloodtype, oxygen.name.ifBlank { "Oximeter" }, "${oxygen.address} · Oxygen only")
        TextButton({ vm.settings { it.copy(oximeter = null) } }, contentPadding = PaddingValues(0.dp)) {
            Text("Forget oximeter")
        }
    }
    if (primary) Hint(if (oxygen == null)
        "Add a separate oximeter to keep pulse and HRV on this sensor and measure oxygen on the other."
        else "Only the primary sensor supplies pulse and HRV. If either device disconnects, its readings stay blank.")
    else if (oxygen != null) Hint("Choose a primary sensor for pulse and HRV.")
    if (prefs.usesBluetooth) {
        Gap(8)
        Hint("Test sensors shows battery levels and skin contact warnings when the device reports them.")
    }
    Gap()
    SensorPicker(vm, prefs)
}

@Composable
private fun SensorPicker(vm: SleepModel, prefs: Preferences) {
    val context = LocalContext.current
    var devices by remember { mutableStateOf(listOf<SensorDevice>()) }
    var status by remember { mutableStateOf("") }
    var oxygenOnly by rememberSaveable { mutableStateOf(false) }
    val scan = remember(context) { SensorScan(context) { list, text -> devices = list; status = text } }
    fun start() = scan.start(oxygenOnly, setOfNotNull(prefs.bleAddress, prefs.oximeter?.address))
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (bluetoothPermissions().all(context::granted)) start()
        else status = if (Build.VERSION.SDK_INT >= 31) "Allow nearby devices in app settings."
            else "Allow location access for Bluetooth scanning in app settings."
    }
    fun find(oximeter: Boolean) {
        oxygenOnly = oximeter
        if (bluetoothPermissions().all(context::granted)) start() else permission.launch(bluetoothPermissions())
    }
    LifecycleResumeEffect(scan, prefs.bleAddress, prefs.oximeter) {
        onPauseOrDispose {
            scan.close()
            devices = emptyList()
            status = ""
        }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Secondary("Find sensors", Icons.AutoMirrored.Rounded.BluetoothSearching) { find(false) }
        if (prefs.bleAddress.isNotEmpty() && prefs.oximeter == null) {
            Secondary("Add oximeter", Icons.Rounded.Add) { find(true) }
        }
    }
    if (status.isNotEmpty()) { Gap(); Hint(status) }
    SensorChoices(devices, oxygenOnly, prefs.bleAddress.isNotEmpty()) { device, oxygen ->
        vm.settings {
            if (oxygen) it.copy(oximeter = BleSensor(device.name, device.address))
            else it.copy(bleName = device.name, bleAddress = device.address)
        }
        scan.close()
        devices = emptyList()
        status = ""
    }
}

@Composable
private fun SensorChoices(
    devices: List<SensorDevice>, oxygenOnly: Boolean, replacing: Boolean, select: (SensorDevice, Boolean) -> Unit,
) {
    val role = when {
        oxygenOnly -> "Oxygen only"
        replacing -> "Replace primary sensor"
        else -> "Primary sensor"
    }
    for (d in devices) {
        val details = d.address + if (d.paired) " · paired" else ""
        ListRow(Icons.Rounded.MonitorHeart, d.name, "$role · $details") { select(d, oxygenOnly) }
    }
}
