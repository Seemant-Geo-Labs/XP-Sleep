package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ScreenOptionsTest {
    private val options = ScreenOptions()
    private val zone = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 6, 27)

    @Test fun olderBackupsKeepTheOriginalFlowAndSettingsRoundTrip() {
        assertEquals(options, json.decodeFromString<Preferences>("{}").screens)
        assertEquals(StartScreen.SLEEP, options.start)
        assertEquals(MorningScreen.REPORT, options.morning)
        assertTrue(options.reportNotification)
        assertFalse(options.rateFirst)
        assertEquals(AlarmOrder.NEXT, options.alarmOrder)
        val custom = ScreenOptions(StartScreen.ALARMS, MorningScreen.TRENDS, true, false, AlarmOrder.TIME)
        val prefs = Preferences(screens = custom)
        val read = json.decodeFromString<Preferences>(json.encodeToString(prefs)).checked()
        val restored = RestoreOptions(preferences = true).restoredPreferences(read).screens
        assertEquals(custom, restored)
        assertFalse(restored.reportNotification)
        assertTrue(restored.rateFirst)
        assertThrows(IllegalArgumentException::class.java) {
            json.decodeFromString<ScreenOptions>("""{"start":"DETAIL"}""")
        }
    }

    @Test fun anActiveRecordingTakesPriorityOverEveryStartupChoice() {
        for (page in StartScreen.entries) {
            val choice = options.copy(start = page)
            assertEquals(page, choice.firstPage(false))
            assertEquals(StartScreen.SLEEP, choice.firstPage(true))
        }
    }

    @Test fun onlyUnratedPhoneReportsAskForARating() {
        for (source in Source.entries) {
            val n = Night(0, HOUR, source = source)
            assertFalse(options.askForRating(n))
            val enabled = options.copy(rateFirst = true)
            assertEquals(source == Source.TRACKED || source == Source.TIMER, enabled.askForRating(n))
            assertFalse(enabled.askForRating(n.copy(rating = 0.25)))
        }
    }

    @Test fun alarmSortingHonorsThePhonesTimeZoneAndLeavesTheDeadlineAlone() {
        val at = today.at(720, zone)
        val morning = Alarm(minute = 430)
        val evening = Alarm(minute = 1200)
        val off = Alarm(minute = 430, enabled = false)
        val nap = Alarm(kind = AlarmKind.NAP, fixed = at + HOUR)
        val list = listOf(evening, off, nap, morning)
        val deadline = list.upcoming(at, zone).first()
        assertEquals(listOf(nap, evening, morning, off), list.ordered(AlarmOrder.NEXT, at, zone))
        val late = list.ordered(AlarmOrder.NEXT, at, zone, mapOf(morning.id to at - MINUTE))
        assertEquals(listOf(morning, nap, evening, off), late)
        val sorted = list.ordered(AlarmOrder.TIME, at, zone)
        assertEquals(listOf(morning, off, nap, evening), sorted)
        assertEquals(deadline, sorted.upcoming(at, zone).first())
        assertEquals(listOf(nap, morning, off, evening), list.ordered(AlarmOrder.TIME, at, ZoneId.of("America/Los_Angeles")))
        assertEquals(listOf(evening, off, nap, morning), list)
    }
}
