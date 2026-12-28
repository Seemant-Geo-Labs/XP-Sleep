package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class BedsideTest {
    private val clock = BedsideOptions()

    @Test fun brightnessAndTimeoutAreBoundedAcrossBackups() {
        for (value in listOf(1, 4, 25)) clock.copy(brightness = value).checked()
        for (invalid in listOf(clock.copy(brightness = 0), clock.copy(brightness = 26),
            clock.copy(keepMin = -1), clock.copy(keepMin = 1), clock.copy(keepMin = 61))) {
            assertThrows(IllegalArgumentException::class.java) { Preferences(bedside = invalid).checked() }
        }
        assertEquals(clock, json.decodeFromString<Preferences>("{}").bedside)
        val custom = BedsideOptions(ClockInk.ROSE, 18, 15, analog = true, ClockAlarm.LEFT, battery = true, autoOpen = true)
        val prefs = Preferences(bedside = custom)
        assertEquals(prefs, json.decodeFromString<Preferences>(json.encodeToString(prefs)).checked())
        val choices = RestoreOptions(preferences = true)
        assertEquals(custom.copy(autoOpen = false), choices.restoredPreferences(prefs).bedside)
        assertEquals(custom, choices.copy(automation = true).restoredPreferences(prefs).bedside)
    }

    @Test fun elapsedTimeAndTheBatteryReserveLimitScreenUse() {
        for (minutes in listOf(5, 15, 30, 60)) {
            val option = clock.copy(keepMin = minutes)
            option.checked()
            assertFalse(option.stayOn(-1, false))
            assertTrue(option.stayOn(0, false))
            assertTrue(option.stayOn(minutes * MINUTE - 1, false))
            assertFalse(option.stayOn(minutes * MINUTE, false))
            assertFalse(option.stayOn(minutes * MINUTE + 1, false))
            assertFalse(option.stayOn(0, true))
        }
        assertTrue(clock.stayOn(48 * HOUR, false))
        assertFalse(clock.stayOn(0, true))
    }

    @Test fun movementIsBoundedAndCoversEveryPositionBeforeRepeating() {
        val offsets = (0..34).map { bedsideOffset(it * MINUTE) }
        assertEquals(35, offsets.toSet().size)
        assertEquals(setOf(-8, -4, 0, 4, 8), offsets.map { it.first }.toSet())
        assertEquals(setOf(-18, -12, -6, 0, 6, 12, 18), offsets.map { it.second }.toSet())
        assertEquals(offsets.first(), bedsideOffset(35 * MINUTE))
        assertEquals(offsets.first(), bedsideOffset(MINUTE - 1))
        assertEquals(offsets.last(), bedsideOffset(-MINUTE))
        assertEquals(offsets[1], bedsideOffset(-34 * MINUTE))
    }

    @Test fun timeLeftRoundsUpToTheMinuteAndNeverGoesNegative() {
        val due = Due(Alarm(), DAY)
        assertEquals(1440, due.minutesUntil(0))
        assertEquals(2, due.minutesUntil(DAY - MINUTE - 1))
        assertEquals(1, due.minutesUntil(DAY - MINUTE))
        assertEquals(1, due.minutesUntil(DAY - 1))
        assertEquals(0, due.minutesUntil(DAY))
        assertEquals(0, due.minutesUntil(DAY + HOUR))
    }
}
