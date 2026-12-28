package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class BluetoothSensorsTest {
    private val strap = BleSensor("Chest strap", "CC:20:01:02:03:04")
    private val probe = BleSensor("Oxygen ring", "DD:30:01:02:03:04")
    private val phone = Preferences(motion = false, light = false)
    private val single = phone.copy(bleName = strap.name, bleAddress = strap.address)
    private val pair = single.copy(oximeter = probe)
    private val hr = HeartReading(61, listOf(990, 970, 990))
    private val plx = HeartReading(80, oxygen = 97)
    private val oxygen = HeartReading(null, oxygen = 97)

    @Test fun oneSensorReadsBothServicesAndUsesOnePulseSource() {
        assertFalse(phone.usesBluetooth)
        assertTrue(phone.bleInputs().isEmpty())
        assertEquals(listOf(BleInput(strap.address, BleRole.COMBINED)), single.bleInputs())
        val role = single.bleInputs().single().role
        assertTrue(role.acceptsHeart())
        assertTrue(role.acceptsOximeter(false))
        assertTrue(role.acceptsOximeter(true))
        assertEquals(hr, role.reading(hr, true, true))
        assertEquals(plx, role.reading(plx, false, false))
        assertEquals(oxygen, role.reading(plx, false, true))
        assertNull(role.reading(HeartReading(80), false, true))
        assertEquals(HeartReading(80), role.reading(HeartReading(80), false, false))
    }

    @Test fun twoAccessoriesCannotSupplyEachOthersReadings() {
        assertEquals(listOf(BleInput(strap.address, BleRole.PULSE), BleInput(probe.address, BleRole.OXYGEN)), pair.bleInputs())
        val (primary, secondary) = pair.bleInputs().map { it.role }
        assertTrue(primary.acceptsHeart())
        assertFalse(secondary.acceptsHeart())
        assertTrue(primary.acceptsOximeter(false))
        assertFalse(primary.acceptsOximeter(true))
        for (subscribed in listOf(true, false)) {
            assertTrue(secondary.acceptsOximeter(subscribed))
            assertEquals(hr, primary.reading(hr, true, subscribed))
            assertNull(primary.reading(oxygen, false, subscribed))
            assertNull(secondary.reading(hr, true, subscribed))
            assertNull(secondary.reading(HeartReading(80), false, subscribed))
            assertEquals(oxygen, secondary.reading(plx, false, subscribed))
        }
        assertNull(primary.reading(plx, false, true))
        assertEquals(HeartReading(80), primary.reading(plx, false, false))
    }

    @Test fun oxygenAloneCannotSupplyPulseOrActivityAndDoesNotRequestHeartReadings() {
        val only = phone.copy(oximeter = probe).checked()
        assertTrue(only.usesBluetooth)
        assertEquals(listOf(BleInput(probe.address, BleRole.OXYGEN)), only.bleInputs())
        assertEquals(setOf(SignalMetric.OXYGEN), only.requestedSignals())
        assertEquals(setOf(SignalMetric.OXYGEN, SignalMetric.HEART, SignalMetric.VARIABILITY), pair.requestedSignals())
        val raw = Sample(1000, 30, Phase.UNKNOWN, oxygen = 97)
        assertFalse(SensorTestResult(only, listOf(raw)).hasActivity)
        assertEquals(Phase.UNKNOWN, Analysis.classify(raw, emptyList(), only).phase)
        val session = Analysis.finish(Running(1000, only), 31_000, listOf(raw), emptyList())
        assertEquals(97, session.night.avgOxygen)
        assertNull(session.night.avgBpm)
        assertEquals(30, session.night.unknownSec)
        assertTrue(SensorReport(session).absent.isEmpty())
        val text = json.encodeToString(session)
        assertFalse(probe.name in text || probe.address in text)
    }

    @Test fun noSecondaryConnectionWithoutConsentOrDuringAnAutomaticStartOrTimer() {
        val timer = pair.copy(timerOnly = true)
        assertTrue(timer.bluetoothSelected)
        assertFalse(timer.usesBluetooth)
        assertTrue(timer.bleInputs().isEmpty())
        assertTrue(timer.requestedSignals().isEmpty())
        val restore = RestoreOptions(preferences = true)
        for (safe in listOf(timer.forSession(false, false, false), pair.forSession(true, true, true),
                pair.forSession(false, true, false), restore.restoredPreferences(pair))) {
            assertNull(safe.oximeter)
            assertTrue(safe.bleInputs().isEmpty())
            assertEquals("", safe.bleAddress)
            assertEquals("", safe.bleName)
        }
        assertEquals(pair, restore.copy(sensors = true).restoredPreferences(pair))
        assertEquals(pair, pair.forSession(true, false, false))
        assertEquals(pair, json.decodeFromString<Preferences>(json.encodeToString(pair)).checked())
        assertEquals(single, json.decodeFromString<Preferences>(json.encodeToString(single)).checked())
        assertFalse(json.encodeToString(single).contains("oximeter"))
    }

    @Test fun aBackupCannotConnectTwiceToOneDeviceOrUseAnInvalidAddress() {
        for (invalid in listOf(strap, probe.copy(name = "x".repeat(129)), probe.copy(address = ""),
                probe.copy(address = "00:00:00:00:00:0Z"), probe.copy(address = "${probe.address}:FF"))) {
            assertThrows(IllegalArgumentException::class.java) { single.copy(oximeter = invalid).checked() }
        }
        assertThrows(IllegalArgumentException::class.java) { phone.copy(bleName = "x".repeat(129)).checked() }
        assertThrows(IllegalArgumentException::class.java) { single.copy(bleAddress = " ").checked() }
        pair.copy(oximeter = probe.copy(name = "x".repeat(128))).checked()
        single.copy(bleName = "x".repeat(128)).checked()
        val withoutAddress = phone.copy(bleName = "x".repeat(128)).checked()
        assertTrue(withoutAddress.bleInputs().isEmpty())
    }
}
