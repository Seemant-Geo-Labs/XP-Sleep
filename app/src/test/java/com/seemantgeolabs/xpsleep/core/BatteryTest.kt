package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class BatteryTest {
    private val at = 1_790_000_000_000L
    private val run = Running(at, Preferences(batteryReserve = 10))

    @Test fun invalidLevelsNeverBecomeEmptyOrFullyChargedBatteries() {
        for ((level, scale) in listOf(0 to 0, -1 to 1, 1 to -1, 101 to 100, Int.MAX_VALUE to 99)) {
            assertNull(Battery.read(level, scale, false))
        }
        assertEquals(Battery(0, false), Battery.read(0, 1, false))
        assertEquals(Battery(100, true), Battery.read(Int.MAX_VALUE, Int.MAX_VALUE, true))
        assertEquals(Battery(66, false), Battery.read(2, 3, false))
        assertEquals(Battery(10, true), Battery.read(105, 1000, true))
        for (bad in listOf(-1, 101)) assertThrows(IllegalArgumentException::class.java) { Battery(bad, false) }
        for (bad in listOf(-1, 51)) assertThrows(IllegalArgumentException::class.java) {
            Preferences(batteryReserve = bad).checked()
        }
        assertEquals(50, Preferences(batteryReserve = 50).checked().batteryReserve)
        assertEquals(0, Preferences(batteryReserve = 0).checked().batteryReserve)
    }

    @Test fun lowBatteryPausesOnceAndOnlyRecoversOnChargeOrAFivePointRise() {
        val active = run.copy(savingPower = true)
        assertTrue(run.needsSensors)
        assertFalse(active.needsSensors)
        assertFalse(run.copy(paused = true).needsSensors)
        assertFalse(run.copy(prefs = Preferences(timerOnly = true)).needsSensors)
        assertFalse(run.conserve(null))
        assertTrue(active.conserve(null))
        for (percent in 0..100) {
            val battery = Battery(percent, false)
            assertEquals(percent <= 10, run.conserve(battery))
            assertEquals(percent < 15, active.conserve(battery))
            assertFalse(run.conserve(battery.copy(charging = true)))
            assertFalse(active.conserve(battery.copy(charging = true)))
            assertFalse(battery.conserve(0, true))
            assertFalse(battery.conserve(0, false))
        }
        assertEquals(active, json.decodeFromString<Running>(json.encodeToString(active)))
        assertEquals(10, json.decodeFromString<Preferences>("{}").batteryReserve)
    }

    @Test fun powerGapsStayUnmeasuredAndFollowTheOriginalMarkersThroughEdits() {
        val events = listOf(
            Event(at, EventType.START, battery = Battery(11, false)),
            Event(at + MINUTE, EventType.POWER, battery = Battery(10, false)),
            Event(at + 2 * MINUTE, EventType.POWER, battery = Battery(10, true)),
            Event(at + 3 * MINUTE, EventType.STOP, battery = Battery(12, true)),
        )
        val samples = listOf(Sample(at, 60, Phase.QUIET), Sample(at + 2 * MINUTE, 60, Phase.STILL))
        val record = Analysis.finish(run, at + 3 * MINUTE, samples, events)
        assertEquals(60, record.night.unknownSec)
        assertEquals(120, record.night.sleepSec)
        assertEquals(record, json.decodeFromString<Session>(json.encodeToString(record)).checked())
        assertNull(SensorReport(record).indexAt(at + MINUTE))
        assertEquals(events.subList(1, 3), EventIndex(record.events).forFilter("Battery reserve"))
        val (left, right) = Timeline.split(record, 1)
        assertEquals(record, Timeline.merge(left, right))
        assertEquals(events.drop(1), Analysis.trim(record, at + MINUTE, record.night.end).events)
    }
}
