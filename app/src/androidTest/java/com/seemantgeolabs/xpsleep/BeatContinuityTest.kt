package com.seemantgeolabs.xpsleep

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.SensorWindow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BeatContinuityTest {
    private fun packet(vararg rr: Int): HeartReading {
        val raw = byteArrayOf(0x16, 60) + rr.flatMap { listOf(it.toByte(), (it shr 8).toByte()) }.toByteArray()
        return requireNotNull(BioSignals.heart(raw))
    }

    @Test fun anInvalidBeatSeparatesTheUsableRunsWithinOnePacket() {
        val window = SensorWindow()
        window.pulse(packet(1024, 1024, 0, 512, 512))
        assertEquals(60, window.signals().bpm)
        assertNull(window.signals().rmssd)
        val first = window.sample(now(), 1)
        assertEquals(60, first.bpm)
        assertNull(first.rmssd)
        window.pulse(packet(1024, 1024, 1024, 65535, 512, 512, 512))
        assertEquals(0, window.signals().rmssd)
        assertEquals(0, window.sample(now(), 1).rmssd)
    }

    @Test fun anInvalidBeatAtAPacketBoundaryCannotJoinNonconsecutiveBeats() {
        for ((left, right) in listOf(
            packet(1024, 1024, 0) to packet(512, 512),
            packet(1024, 1024) to packet(65535, 512, 512),
        )) {
            val window = SensorWindow()
            window.pulse(left)
            window.pulse(right)
            assertNull(window.signals().rmssd)
            assertNull(window.sample(now(), 30).rmssd)
        }
    }

    @Test fun reconnectingRetainsEarlierValidDifferencesAndStartsANewLiveRun() {
        val window = SensorWindow()
        window.pulse(packet(1024, 1004, 1024))
        assertEquals(20, window.signals().rmssd)
        window.lost(BleRole.PULSE)
        window.pulse(packet(512))
        assertNull(window.signals().rmssd)
        assertEquals(20, window.sample(now(), 1).rmssd)
        assertNull(window.sample(now(), 1).rmssd)
    }

    @Test fun theJournalCombinesRealDifferencesWithoutIncludingTheJumpAcrossAGap() {
        val window = SensorWindow()
        window.pulse(packet(1024, 1004, 1024))
        window.lost(BleRole.COMBINED)
        window.pulse(packet(512, 512, 512))
        assertEquals(0, window.signals().rmssd)
        // Two 20 ms differences and two 0 ms differences, with no pair across the interruption.
        assertEquals(14, window.sample(now(), 30).rmssd)
        assertNull(window.signals().rmssd)
    }

    @Test fun intermittentContactDoesNotFlashAWarningOrJoinSeparateBeats() {
        val window = SensorWindow()
        window.btStatus = "Connected"
        window.pulse(packet(1024, 1004, 1024))
        window.noContact()
        val live = window.signals()
        assertEquals(60, live.bpm)
        assertEquals(20, live.rmssd)
        assertEquals("Connected", live.btStatus)
        window.pulse(packet(512, 512))
        assertNull(window.signals().rmssd)
        window.noContact()
        assertEquals("Connected", window.signals().btStatus)
        window.invalidBeats()
        window.pulse(packet(512))
        assertNull(window.signals().rmssd)
        assertEquals(20, window.sample(now(), 1).rmssd)
    }

    @Test fun repeatedContactLossClearsPulseWithoutAffectingOxygenOrEitherBattery() {
        val window = SensorWindow()
        window.btStatus = "Connected"
        window.battery(BleRole.PULSE, 75)
        window.battery(BleRole.OXYGEN, 10)
        window.pulse(packet(1024, 1004, 1024))
        repeat(3) {
            window.noContact()
            window.pulse(HeartReading(null, oxygen = 99))
        }
        val live = window.signals()
        assertTrue("contact" in live.btStatus)
        assertNull(live.bpm)
        assertNull(live.rmssd)
        assertEquals(99, live.oxygen)
        assertEquals(75, live.sensorBattery)
        assertEquals(10, live.oximeterBattery)
        window.pulse(packet(512))
        assertEquals("Connected", window.signals().btStatus)
        assertEquals(60, window.signals().bpm)
        assertNull(window.signals().rmssd)
        assertEquals(20, window.sample(now(), 1).rmssd)
        window.lost(BleRole.OXYGEN)
        assertNull(window.signals().oximeterBattery)
        assertEquals(75, window.signals().sensorBattery)
        window.lost(BleRole.PULSE)
        assertNull(window.signals().sensorBattery)
        window.battery(BleRole.COMBINED, 0)
        assertEquals(0, window.signals().sensorBattery)
        window.lost(BleRole.COMBINED)
        assertNull(window.signals().sensorBattery)
    }
}
