package com.seemantgeolabs.xpsleep.alarms

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReminderTest {
    private val date = LocalDate.of(2026, 12, 21)
    private val zone = ZoneId.of("Asia/Kolkata")
    private val bedtime = date.at(15, zone)
    private val early = bedtime - 30 * MINUTE
    private val active = ClockState(bedtime = 15, autoTrack = true, remindMin = 30)
    private val alarm = Alarm(days = 127, minute = 15, smartMin = 15, options =
        WakeOptions(durationMin = 10, reminderMin = 0, smartStart = true))

    @Test fun bedtimeAndRemindersAllowAShortSystemDelayAcrossMidnight() {
        for ((automatic, time) in listOf(true to bedtime, false to early)) {
            assertTrue(active.acceptsBedtime(time, time, automatic, zone))
            assertTrue(active.acceptsBedtime(time, time - 2000, automatic, zone))
            assertTrue(active.acceptsBedtime(time, time + DELIVERY_GRACE, automatic, zone))
            assertFalse(active.acceptsBedtime(time, time - 2001, automatic, zone))
            assertFalse(active.acceptsBedtime(time, time + DELIVERY_GRACE + 1, automatic, zone))
            assertFalse(active.acceptsBedtime(time, time, !automatic, zone))
            assertFalse(active.copy(bedtime = 14).acceptsBedtime(time, time, automatic, zone))
            assertFalse(active.copy(schedule = BedSchedule(skipDay = date.toEpochDay())).acceptsBedtime(time, time, automatic, zone))
            assertFalse(active.copy(autoTrack = false, remindMin = -1).acceptsBedtime(time, time, automatic, zone))
            assertFalse(active.acceptsBedtime(time, time, automatic, ZoneId.of("UTC")))
        }
    }

    @Test fun aRealWakeUpOverridesAnAutomaticStartButATestDoesNot() {
        fun during(a: Alarm) = active.copy(ringing = listOf(Ring(Due(a, bedtime), bedtime)))
        assertFalse(during(alarm).acceptsBedtime(bedtime, bedtime, true, zone))
        assertFalse(during(alarm).acceptsBedtime(early, early, false, zone))
        assertTrue(during(alarm.copy(kind = AlarmKind.TEST, fixed = bedtime)).acceptsBedtime(bedtime, bedtime, true, zone))
    }

    @Test fun simultaneousBedtimeReminderAndAutomaticStartUseOnlyOneBroadcast() {
        val both = active.copy(remindMin = 0)
        assertTrue(both.acceptsBedtime(bedtime, bedtime, true, zone))
        assertFalse(both.acceptsBedtime(bedtime, bedtime, false, zone))
        assertTrue(both.copy(autoTrack = false).acceptsBedtime(bedtime, bedtime, false, zone))
        assertFalse(both.copy(autoTrack = false).acceptsBedtime(bedtime, bedtime, true, zone))
        assertFalse(active.copy(remindMin = -1).bedtimePrompt)
    }

    @Test fun aWakeDeadlineTakesPrecedenceBeforeTheRingingServiceStarts() {
        fun due(offset: Long) = active.copy(planned = Due(alarm, bedtime + offset))
        for (offset in listOf(-DELIVERY_GRACE, -1, 0, 2000)) {
            assertTrue(due(offset).wakeDue(bedtime))
            assertFalse(due(offset).acceptsBedtime(bedtime, bedtime, true, zone))
        }
        for (offset in listOf(-DELIVERY_GRACE - 1, 2001L)) {
            assertFalse(due(offset).wakeDue(bedtime))
            assertTrue(due(offset).acceptsBedtime(bedtime, bedtime, true, zone))
        }
        assertFalse(active.wakeDue(bedtime))
    }

    @Test fun aNewOccurrenceCannotValidateAnOldReminder() {
        val reminder = bedtime - 10 * MINUTE
        val start = bedtime - HOUR
        assertEquals(Due(alarm, start), alarm.nextReminder(start - 1, true, zone))
        assertEquals(Due(alarm, reminder), alarm.nextReminder(reminder - 1, false, zone))
        assertTrue(alarm.acceptsReminder(reminder, bedtime - 1, false, zone))
        assertFalse(alarm.acceptsReminder(reminder, bedtime, false, zone))
        assertTrue(alarm.acceptsReminder(start, start - 2000, true, zone))
        assertTrue(alarm.acceptsReminder(start, start + DELIVERY_GRACE, true, zone))
        assertFalse(alarm.acceptsReminder(start, start - 2001, true, zone))
        assertFalse(alarm.acceptsReminder(start, start + DELIVERY_GRACE + 1, true, zone))
        assertFalse(alarm.acceptsReminder(start, start, false, zone))
        assertFalse(alarm.copy(enabled = false).acceptsReminder(start, start, true, zone))
        assertFalse(alarm.copy(smartMin = 0).acceptsReminder(start, start, true, zone))
        assertFalse(alarm.copy(options = WakeOptions()).acceptsReminder(reminder, reminder, false, zone))
        assertFalse(alarm.copy(skipDay = date.toEpochDay()).acceptsReminder(reminder, reminder, false, zone))
        assertFalse(alarm.copy(minute = 16).acceptsReminder(start, start, true, zone))
    }
}
