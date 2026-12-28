package com.seemantgeolabs.xpsleep.alarms

import com.seemantgeolabs.xpsleep.core.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ScheduledStartTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val day = LocalDate.of(2026, 12, 28)
    private val at = day.at(1410, zone)
    private val prefs = Preferences(bedtime = 1410, autoTrack = true, chargeOnly = false, screenOffMin = 15)
    private val book = ClockState().withBedtime(prefs)
    private val bedtime = ScheduledStart.Bedtime(at, prefs.bedtimeStart())
    private val afterWait = ScheduledStart.ScreenOff(prefs.bedtimeStart())
    private val alarm = Alarm(days = 127, minute = 30, smartMin = 15, options = WakeOptions(smartStart = true))
    private val due = Due(alarm, at + HOUR)
    private val beforeWake = ScheduledStart.Smart(at, alarm)
    private val morning = ClockState(listOf(alarm), due)

    @Test fun queuedRequestsKeepTheModeAndOriginalOccurrenceThroughSerialization() {
        assertEquals(prefs.bedtimeStart(), book.startPlan())
        assertEquals(Preferences().bedtimeStart(), json.decodeFromString<ClockState>("{}").startPlan())
        for (request in listOf<ScheduledStart>(bedtime, afterWait, beforeWake)) {
            assertEquals(request, json.decodeFromString<ScheduledStart>(json.encodeToString(request)))
        }
        val enabled = prefs.copy(timerOnly = true)
        val timer = book.copy(bedtimeInputs = enabled.bedtimeInputs())
        assertFalse(timer.allows(bedtime, enabled, at, zone))
        assertTrue(timer.allows(ScheduledStart.Bedtime(at, timer.startPlan()), enabled, at, zone))
    }

    @Test fun loadingAnEarlierSchedulePreservesTheAlarmAndRecoversTheSavedStartConditions() {
        val saved = json.parseToJsonElement(json.encodeToString(morning.withBedtime(prefs))).jsonObject
        val older = JsonObject(saved - setOf("chargeOnly", "screenOffMin"))
        val loaded = json.decodeFromString<ClockState>(older.toString())
        assertFalse(loaded.allows(bedtime, prefs, at, zone))
        val refreshed = loaded.withBedtime(prefs)
        assertTrue(refreshed.allows(bedtime, prefs, at, zone))
        assertTrue(refreshed.allows(afterWait, prefs, at + MINUTE, zone))
        assertEquals(due, refreshed.armed)
        assertEquals(morning.alarms, refreshed.alarms)
        assertEquals(refreshed, json.decodeFromString<ClockState>(json.encodeToString(refreshed)))
    }

    @Test fun eitherStoreCanInvalidateAutomaticTrackingWhileOtherSettingsStayIndependent() {
        val edited = listOf(prefs.copy(autoTrack = false), prefs.copy(bedtime = 1409),
            prefs.copy(schedule = BedSchedule(skipDay = day.toEpochDay())), prefs.copy(screenOffMin = 5),
            prefs.copy(chargeOnly = true), prefs.copy(timerOnly = true))
        val other = prefs.copy(goalMin = 435, theme = ThemeMode.BLACK, noise = true, delayMin = 10)
        for (request in listOf(bedtime, afterWait)) {
            assertTrue(book.allows(request, other, at, zone))
            assertTrue(book.copy(bedtimeInputs = other.bedtimeInputs()).allows(request, prefs, at, zone))
            for (changed in edited) {
                val updated = book.withBedtime(changed)
                assertFalse(book.allows(request, changed, at, zone))
                assertFalse(updated.allows(request, prefs, at, zone))
                assertFalse(updated.allows(request, changed, at, zone))
            }
        }
    }

    @Test fun onlyAnEstablishedScreenOffWaitCanOutlastTheDeliveryWindow() {
        for ((clock, start) in listOf(book to bedtime, morning to beforeWake)) {
            for (delta in listOf(-2000L, 0, DELIVERY_GRACE)) assertTrue(clock.allows(start, prefs, at + delta, zone))
            for (delta in listOf(-2001L, DELIVERY_GRACE + 1)) assertFalse(clock.allows(start, prefs, at + delta, zone))
            assertFalse(clock.allows(start, prefs, at, ZoneId.of("UTC")))
        }
        val later = at + 45 * MINUTE
        assertTrue(book.allows(afterWait, prefs, later, ZoneId.of("UTC")))
        val immediate = prefs.copy(screenOffMin = 0)
        val noWait = book.withBedtime(immediate)
        assertFalse(noWait.allows(ScheduledStart.ScreenOff(immediate.bedtimeStart()), immediate, later, zone))
        for (request in listOf(bedtime, afterWait, beforeWake)) {
            val conflict = book.copy(alarms = listOf(alarm), planned = Due(alarm, at + 2000))
            assertFalse(conflict.allows(request, prefs, at, zone))
            val ringing = morning.withBedtime(prefs).copy(ringing = listOf(Ring(due, at)))
            assertFalse(ringing.allows(request, prefs, at, zone))
        }
    }

    @Test fun smartTrackingNeedsTheOriginalAlarmEvenIfAnotherOneRingsAtTheSameTime() {
        val ordinary = Preferences(autoTrack = false, chargeOnly = true, screenOffMin = 60)
        assertTrue(morning.allows(beforeWake, ordinary, at, zone))
        assertFalse(morning.allows(beforeWake, ordinary.copy(timerOnly = true), at, zone))
        assertFalse(morning.copy(bedtimeInputs = BedtimeInputs(timerOnly = true)).allows(beforeWake, ordinary, at, zone))
        assertFalse(ClockState().allows(beforeWake, prefs, at, zone))
        for (edited in listOf(alarm.copy(id = newId()), alarm.copy(minute = 40), alarm.copy(enabled = false),
            alarm.copy(smartMin = 10), alarm.copy(options = WakeOptions()), alarm.copy(skipDay = day.plusDays(1).toEpochDay()))) {
            val current = morning.copy(alarms = listOf(edited), planned = Due(edited, due.at))
            assertFalse(current.allows(beforeWake, ordinary, at, zone))
        }
        val renamed = alarm.copy(title = "Monday", tone = Tone.BIRDS)
        val current = morning.copy(alarms = listOf(renamed), planned = Due(renamed, due.at))
        assertTrue(current.allows(beforeWake, ordinary, at, zone))
    }

    @Test fun movingBothTheWakeTimeAndTheWindowCanLeaveTheSameTrackingStart() {
        val changed = alarm.copy(minute = 45, smartMin = 30)
        val next = Due(changed, due.at + 15 * MINUTE)
        val edited = morning.copy(alarms = listOf(changed), planned = next)
        assertEquals(at, edited.nextAlarmReminder(at - 1, true, zone)?.at)
        assertFalse(edited.allows(beforeWake, prefs, at, zone))
        assertTrue(edited.allows(ScheduledStart.Smart(at, changed), prefs, at, zone))
        assertEquals(next, edited.armed)
    }
}
