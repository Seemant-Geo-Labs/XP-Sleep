package com.seemantgeolabs.xpsleep.core

import com.seemantgeolabs.xpsleep.alarms.ClockState
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

/** Nuuk skips Saturday's last hour. Two different dates can now mean Sunday at 00:30. */
class SharedDeadlineTest {
    private val zone = ZoneId.of("America/Nuuk")
    private val saturday = LocalDate.of(2026, 3, 28)
    private val sunday = saturday.plusDays(1)
    private val monday = sunday.plusDays(1)
    private val at = saturday.at(1200, zone)
    private val due = saturday.at(1410, zone)
    private val later = monday.at(1410, zone)
    private val daily = Alarm(days = 127, minute = 1410, options = WakeOptions(durationMin = 30, reminderMin = 0))
    private val both = daily.changeDate(sunday, 30, at, zone)
    private val bedtime = BedSchedule(alternateDays = 64, alternateMinute = 30)

    @Test fun aBoundedSearchCanEndBetweenTheTwoScheduleDates() {
        fun search(offsets: LongRange, after: Long = at) = saturday.firstAfter(after, offsets) { date ->
            both.minuteOn(date)?.let { date.alarmAt(it, after, zone) }
        }
        assertNull(search(1L..0L))
        assertEquals(CalendarTime(saturday, due), search(0L..0L))
        assertEquals(CalendarTime(sunday, due), search(1L..1L))
        assertEquals(CalendarTime(saturday, due, sunday), search(0L..1L))
        assertNull(search(0L..1L, due))
        assertEquals(CalendarTime(monday, later), search(0L..2L, due))
    }

    @Test fun quickSkipAppliesToBothDatesAndUndoRetainsTheTimeException() {
        assertEquals(due, both.next(at, zone))
        assertFalse(both.canUndoSkip(at, zone))
        val skipped = both.skipOccurrence(due, zone).checked()
        assertEquals(saturday.toEpochDay(), skipped.skipDay)
        assertEquals(sunday.toEpochDay(), skipped.pairedSkipDay)
        assertEquals(later, skipped.next(at, zone))
        assertEquals(later - 30 * MINUTE, skipped.nextReminder(at, false, zone)?.at)
        assertEquals(listOf(saturday, sunday), skipped.upcomingChanges(saturday))
        assertEquals(both.repeat, skipped.repeat)
        assertTrue(skipped.canUndoSkip(due - 1, zone))
        assertFalse(skipped.canUndoSkip(due, zone))
        assertEquals(skipped, json.decodeFromString<Alarm>(json.encodeToString(skipped)))
        assertEquals(both, skipped.undoSkip())
        assertEquals(due, skipped.undoSkip().next(at, zone))
        assertEquals(both, skipped.restarted())
        for (alarm in listOf(Preferences(alarmDefaults = skipped).newAlarm(), requireNotNull(skipped.followUp(at, true)))) {
            assertNull(alarm.checked().skipDay)
            assertNull(alarm.pairedSkipDay)
        }
    }

    @Test fun anEditToOneDatePreservesTheSkipOnTheOtherDate() {
        val skipped = both.skipOccurrence(due, zone)
        assertEquals(skipped, skipped.withoutChange(monday).checked())
        val first = skipped.changeDate(saturday, 1411, at, zone).checked()
        assertEquals(sunday.toEpochDay(), first.skipDay)
        assertNull(first.pairedSkipDay)
        assertEquals(due + MINUTE, first.next(at, zone))
        val second = skipped.changeDate(sunday, 29, at, zone).checked()
        assertEquals(saturday.toEpochDay(), second.skipDay)
        assertNull(second.pairedSkipDay)
        assertEquals(due - MINUTE, second.next(at, zone))
        assertEquals(sunday.at(1410, zone), skipped.withoutChange(sunday).next(at, zone))
        assertEquals(due, skipped.withoutChange(saturday).next(at, zone))
    }

    @Test fun theCalendarCountsRingsAndKeepsBothDatesEditable() {
        val other = both.copy(id = newId())
        val slots = listOf(both, other).weekAhead(at, zone).getValue(sunday)
        assertEquals(listOf(saturday, null, saturday, null), slots.map { it.shiftedFrom })
        assertEquals(2, slots.ringCount())
        val skipped = both.skipOccurrence(due, zone)
        val rows = listOf(skipped).weekAhead(at, zone).getValue(sunday)
        assertEquals(listOf(due, due), rows.map { it.at })
        assertTrue(rows.all { it.skipped })
        assertEquals(0, rows.ringCount())
        val justSaturday = both.changeDate(saturday, null, at, zone)
        val single = listOf(justSaturday).weekAhead(at, zone).getValue(sunday)
        assertEquals(listOf(true, false), single.map { it.skipped })
        assertEquals(1, single.ringCount())
        assertEquals(sunday.toEpochDay(), justSaturday.skipOccurrence(due, zone).skipDay)
    }

    @Test fun separateDeadlinesOnTheSameDateCanStillBeSkippedIndividually() {
        for (offset in listOf(-1, 1)) {
            val revised = daily.changeDate(sunday, 30 + offset, at, zone)
            val first = requireNotNull(revised.next(at, zone))
            val skipped = revised.skipOccurrence(first, zone)
            assertNull(skipped.pairedSkipDay)
            assertTrue(skipped.canUndoSkip(at, zone))
            assertEquals(first + MINUTE, skipped.next(at, zone))
            assertEquals(revised, skipped.undoSkip())
            assertEquals(2, listOf(revised).weekAhead(at, zone).getValue(sunday).ringCount())
        }
        val ordinary = daily.skipOccurrence(due, zone)
        assertFalse(ordinary.copy(days = 64).canUndoSkip(at, zone))
    }

    @Test fun skippingACoincidentBedtimeStopsBothTheReminderAndTheAutomaticStart() {
        val next = bedtime.nextBedtime(at, 1410, zone)
        assertEquals(CalendarTime(saturday, due, sunday), next)
        assertTrue(bedtime.pendingSkips(at, 1410, zone).isEmpty())
        val skipped = bedtime.withSkip(next)
        skipped.checked()
        assertEquals(listOf(saturday, sunday), skipped.pendingSkips(due - 1, 1410, zone))
        assertEquals(listOf(sunday), skipped.copy(days = 64).pendingSkips(at, 1410, zone))
        assertTrue(skipped.pendingSkips(due, 1410, zone).isEmpty())
        assertEquals(later, skipped.next(at, 1410, zone = zone))
        assertEquals(later - 10 * MINUTE, skipped.next(at, 1410, 10, zone))
        val book = ClockState(bedtime = 1410, remindMin = 10, autoTrack = true, schedule = skipped)
        assertFalse(book.acceptsBedtime(due, due, true, zone))
        assertFalse(book.acceptsBedtime(due - 10 * MINUTE, due - 10 * MINUTE, false, zone))
        val saved = json.decodeFromString<ClockState>(json.encodeToString(book))
        assertEquals(book, saved)
        assertEquals(bedtime, saved.schedule.withSkip(null))
        assertEquals(next, saved.schedule.withSkip(null).nextBedtime(at, 1410, zone))
        assertNull(bedtime.copy(alternateMinute = 31).nextBedtime(at, 1410, zone).pairedDay)
    }

    @Test fun pairedSkipsOnlyAcceptTheFollowingCalendarDay() {
        for ((first, second) in listOf(null to 1L, 0L to 0L, 1L to 0L, 1L to 3L, 47_500L to 47_501L)) {
            assertThrows(IllegalArgumentException::class.java) {
                daily.copy(skipDay = first, pairedSkipDay = second).checked()
            }
            assertThrows(IllegalArgumentException::class.java) {
                bedtime.copy(skipDay = first, pairedSkipDay = second).checked()
            }
        }
        daily.copy(skipDay = 0, pairedSkipDay = 1).checked()
        bedtime.copy(skipDay = 47_499, pairedSkipDay = 47_500).checked()
    }
}
