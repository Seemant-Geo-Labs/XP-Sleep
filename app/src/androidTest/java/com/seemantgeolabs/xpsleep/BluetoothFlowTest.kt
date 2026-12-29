package com.seemantgeolabs.xpsleep

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.bluetoothPermissions
import com.seemantgeolabs.xpsleep.sensors.granted
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** quality/ble_test.py supplies deterministic peripherals through the emulator's Bluetooth controller. */
@RunWith(AndroidJUnit4::class)
class BluetoothFlowTest : TrackingFixture() {
    private val values get() = TrackingService.live.value.signals
    private enum class Accessory(val label: String, val address: String) {
        BAND("XP Test Band", "EC:56:01:02:03:04"),
        STRAP("XP Test Strap", "EC:56:11:12:13:14"),
        OXIMETER("XP Test O2", "EC:56:21:22:23:24"),
        LOOSE("XP Fit Test", "EC:56:31:32:33:34");

        val sensor get() = BleSensor(label, address)
    }

    private enum class Setup(val first: Accessory, val pulse: Int, val oxygen: Int?, val hrv: Int?) {
        BAND(Accessory.BAND, 60, 97, 20),
        STRAP(Accessory.STRAP, 60, null, 20),
        OXIMETER(Accessory.OXIMETER, 79, 97, null),
        CONTACT(Accessory.LOOSE, 60, 97, 20),
        PAIR(Accessory.STRAP, 60, 97, 20),
        RECONNECT(Accessory.STRAP, 60, 97, 20);

        val paired get() = this == PAIR || this == RECONNECT
    }

    @Test fun selectedSensorIsOptionalAndForgetLeavesPhoneTrackingOn() {
        val fixture = InstrumentationRegistry.getArguments().getString("virtualBle")?.let { Setup.valueOf(it.uppercase()) }
        tap("Tracking setup")
        if (fixture == null) {
            store.configure { it.copy(bleAddress = Accessory.BAND.address, bleName = Accessory.BAND.label) }
        } else {
            select(fixture.first)
            if (fixture.paired) select(Accessory.OXIMETER, oxygenOnly = true)
            assertEquals(fixture.first.address, store.state.value.prefs.bleAddress)
            checkReadings(fixture)
        }
        waitFor("Forget")
        tap("Forget")
        if (fixture?.paired == true) forgetOximeter()
        ui.waitUntil(5000) { !store.state.value.prefs.usesBluetooth }
        assertTrue(store.state.value.prefs.bleName.isEmpty())
        assertTrue(store.state.value.prefs.motion)
        ui.onNodeWithText("Forget").assertDoesNotExist()
        assertNull(store.checkpoint())
    }

    @Test fun forgettingOnlyTheOximeterKeepsTheStrapAndRevealsTheAddButtonAgain() {
        val strap = Accessory.STRAP
        val oxygen = Accessory.OXIMETER.sensor
        store.configure { it.copy(bleAddress = strap.address, bleName = strap.label, oximeter = oxygen) }
        tap("Tracking setup")
        waitFor("Forget oximeter")
        ui.onNodeWithText("Add oximeter").assertDoesNotExist()
        tap("Forget oximeter")
        waitFor("Add oximeter")
        val remaining = store.state.value.prefs
        assertEquals(strap.address, remaining.bleAddress)
        assertEquals(strap.label, remaining.bleName)
        assertNull(remaining.oximeter)
        assertTrue(remaining.usesBluetooth)
        ui.onNodeWithText(oxygen.name).assertDoesNotExist()
    }

    @Test fun showThePulseLimitationWhenThePrimarySensorIsTheOnlyActivitySource() {
        store.configure { it.copy(bleAddress = Accessory.STRAP.address) }
        tap("Tracking setup")
        waitFor("Forget")
        val warning = "Pulse alone can miss time awake. If the phone is on your mattress, turn on Phone motion too."
        ui.onNodeWithText(warning).assertDoesNotExist()
        tap("Phone motion")
        waitFor(warning)
        ui.onNodeWithText(warning).performScrollTo().assertIsDisplayed()
        tap("Forget")
        waitFor("Turn on motion, sonar or heart rate for sleep estimates. Use Timer only to log sleep by hand.")
        ui.onNodeWithText(warning).assertDoesNotExist()
    }

    private fun forgetOximeter() {
        ui.waitUntil(5000) { store.state.value.prefs.bleAddress.isEmpty() }
        val only = store.state.value.prefs
        assertTrue(only.usesBluetooth)
        assertEquals(Accessory.OXIMETER.sensor, only.oximeter)
        assertFalse(SignalMetric.HEART in only.requestedSignals())
        tap("Forget oximeter")
    }

    private fun select(device: Accessory, oxygenOnly: Boolean = false) {
        assertTrue(bluetoothPermissions().all(context::granted))
        val action = if (oxygenOnly) "Add oximeter" else "Find sensors"
        waitFor(action)
        tap(action)
        waitFor(device.label)
        tap(device.label)
        ui.waitUntil(5000) {
            val selected = store.state.value.prefs
            if (oxygenOnly) selected.oximeter == device.sensor
            else selected.bleAddress == device.address && selected.bleName == device.label
        }
        assertTrue(store.state.value.prefs.usesBluetooth)
    }

    private fun checkTrial(sensor: Setup) {
        tap("Test sensors")
        waitFor("${sensor.pulse} bpm")
        sensor.hrv?.let { waitFor("$it ms") } ?: ui.onNodeWithText("HRV · RMSSD").assertDoesNotExist()
        sensor.oxygen?.let { waitFor("$it%") } ?: ui.onNodeWithText("Oxygen").assertDoesNotExist()
        waitFor("${sensor.first.label} · Connected")
        if (sensor.paired) waitFor("${Accessory.OXIMETER.label} · Connected")
        when (sensor) {
            Setup.BAND -> waitFor("Sensor battery · 83%")
            Setup.STRAP, Setup.PAIR -> waitFor("Sensor battery · 61%")
            Setup.OXIMETER -> waitFor("Sensor battery · 12% · Low")
            else -> ui.onAllNodesWithText("Sensor battery", substring = true).assertCountEquals(0)
        }
        if (sensor.paired) waitFor("Oximeter battery · 12% · Low")
        ui.onNodeWithText("Stop test", substring = true).performClick()
        waitFor("Test results")
        assertNull(store.checkpoint())
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    private fun checkReadings(sensor: Setup) {
        if (sensor != Setup.RECONNECT) checkTrial(sensor)
        back()
        tap("Start sleep tracking")
        waitFor("Pause")
        val id = requireNotNull(store.state.value.active).id
        expectSignals(sensor)
        if (sensor == Setup.RECONNECT) checkDisconnects()
        if (sensor == Setup.CONTACT) checkLostContact()
        tap("Pause")
        waitFor("Resume")
        assertNull(values.bpm)
        assertNull(values.oxygen)
        assertNull(values.rmssd)
        tap("Resume")
        waitFor("Pause")
        expectSignals(sensor)
        tap("End sleep")
        ui.onNodeWithText("End & save").performClick()
        waitFor("Sleep report")
        val result = requireNotNull(store.session(id))
        val metrics = SensorReport(result).measured
        assertTrue(SignalMetric.HEART in metrics)
        assertEquals(sensor.hrv != null, SignalMetric.VARIABILITY in metrics)
        assertEquals(sensor.oxygen != null, SignalMetric.OXYGEN in metrics)
        assertEquals(sensor.pulse, result.night.avgBpm)
        assertEquals(sensor.oxygen, result.night.avgOxygen)
        assertEquals(sensor.hrv, result.night.avgRmssd)
        val saved = json.encodeToString(result)
        for (device in Accessory.entries) {
            assertFalse(device.address in saved)
            assertFalse(device.label in saved)
        }
        assertTrue(result.samples.mapNotNull { it.bpm }.all { it == sensor.pulse })
        assertTrue(result.samples.mapNotNull { it.oxygen }.all { it == sensor.oxygen })
        shortcut("sleep")
        waitFor("Start sleep tracking")
        tap("Tracking setup")
    }

    private fun checkLostContact() {
        ui.waitUntil("Sensor reports no contact", 16_000) { "contact" in values.btStatus }
        assertNull(values.bpm)
        assertNull(values.rmssd)
        assertEquals(97, values.oxygen)
        expectSignals(Setup.CONTACT, timeout = 12_000)
    }

    private fun checkDisconnects() {
        ui.waitUntil(15_000) { "retrying" in values.btStatus }
        assertNull(values.bpm)
        assertNull(values.rmssd)
        assertEquals(97, values.oxygen)
        assertEquals("Connected", values.oxygenStatus)
        expectSignals(Setup.RECONNECT, timeout = 45_000)
        ui.waitUntil(15_000) { "retrying" in values.oxygenStatus }
        assertNull(values.oxygen)
        assertEquals(60, values.bpm)
        assertEquals(20, values.rmssd)
        assertEquals("Connected", values.btStatus)
        expectSignals(Setup.RECONNECT, timeout = 45_000)
    }

    private fun expectSignals(sensor: Setup, timeout: Long = 20_000) {
        ui.waitUntil(timeout) {
            values.bpm == sensor.pulse && values.oxygen == sensor.oxygen && values.rmssd == sensor.hrv &&
                values.btStatus == "Connected" && (!sensor.paired || values.oxygenStatus == "Connected")
        }
        assertEquals("Connected", values.btStatus)
        assertEquals(if (sensor.paired) "Connected" else "", values.oxygenStatus)
    }
}
