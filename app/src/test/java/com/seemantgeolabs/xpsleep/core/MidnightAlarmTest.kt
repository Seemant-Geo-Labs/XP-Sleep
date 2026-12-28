package com.seemantgeolabs.xpsleep.core

import com.seemantgeolabs.xpsleep.alarms.ClockState
import com.seemantgeolabs.xpsleep.alarms.Replan
import com.seemantgeolabs.xpsleep.alarms.replan
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class MidnightAlarmTest {
    private val zone = ZoneId.of("America/Nuuk")
    private val saturday = LocalDate.of(2026, 3, 28)
    private val sunday = saturday.plusDays(1)
    private val at = saturday.at(20 * 60, zone)
    private val due = Instant.parse("2026-03-29T01:30:00Z").toEpochMilli()
    private val once = Alarm(minute = 23 * 60 + 30)
    private val weekly = once.copy(days = 1 shl saturday.dayOfWeek.ordinal)
    private val daily = once.copy(days = 127)

    // At 02:00 on Friday the local clock went back to 23:00 on Thursday.
    private val casey = ZoneId.of("Antarctica/Casey")
    private val thursday = LocalDate.of(2010, 3, 4)
    private val beforeRollback = Instant.parse("2010-03-04T14:30:00Z").toEpochMilli()
    private val repeatedEvening = Instant.parse("2010-03-04T15:30:00Z").toEpochMilli()

    @Test fun aRepeatedEveningIsStillInTheCalendarEvenWhenItsDateIsYesterday() {
        assertEquals(thursday.plusDays(1), beforeRollback.local(casey).toLocalDate())
        assertEquals(thursday, repeatedEvening.local(casey).toLocalDate())
        assertEquals(repeatedEvening, daily.next(beforeRollback, casey))
        val countdown = Alarm(kind = AlarmKind.NAP, fixed = repeatedEvening - 10_000)
        val pinned = once.copy(date = thursday.toEpochDay())
        val week = listOf(daily, pinned, countdown).weekAhead(beforeRollback, casey)
        assertEquals((0L..6).map(thursday::plusDays), week.keys.toList())
        assertEquals(listOf(AlarmSlot(countdown, repeatedEvening - 10_000, false),
            AlarmSlot(daily, repeatedEvening, false), AlarmSlot(pinned, repeatedEvening, false)), week[thursday])
        val next = thursday.plusDays(1).at(daily.minute, casey)
        assertEquals(listOf(next), week.getValue(thursday.plusDays(1)).map { it.at })
        val done = requireNotNull(daily.consumed(repeatedEvening, casey))
        assertEquals(next, done.next(beforeRollback, casey))
        assertTrue(listOf(done).weekAhead(beforeRollback, casey)[thursday].isNullOrEmpty())
        assertFalse(thursday in listOf(daily).weekAhead(next - MINUTE, casey))
    }

    @Test fun skippingOrMovingTheReturningEveningUsesThursdaysCalendarRule() {
        val skipped = daily.changeDate(thursday, null, beforeRollback, casey)
        val next = thursday.plusDays(1).at(daily.minute, casey)
        assertEquals(next, skipped.next(beforeRollback, casey))
        val week = listOf(skipped).weekAhead(beforeRollback, casey)
        assertEquals(listOf(AlarmSlot(skipped, repeatedEvening, true)), week[thursday])
        val moved = skipped.changeDate(thursday, daily.minute + 2, beforeRollback, casey)
        val at = repeatedEvening + 2 * MINUTE
        assertEquals(at, moved.next(beforeRollback, casey))
        assertEquals(listOf(AlarmSlot(moved, at, false)), listOf(moved).weekAhead(beforeRollback, casey)[thursday])
        assertEquals(repeatedEvening, skipped.withoutChange(thursday).next(beforeRollback, casey))
    }

    @Test fun aNewOneTimeAlarmChoosesTheNextRealClockReadingWhenYesterdayReturns() {
        val selected = once.prepared(beforeRollback, casey)
        assertEquals(thursday.toEpochDay(), selected.date)
        assertEquals(repeatedEvening, once.next(beforeRollback, casey))
        assertEquals(repeatedEvening, selected.next(beforeRollback, casey))
        assertEquals(AlarmSlot(selected, repeatedEvening, false),
            listOf(once).weekAhead(beforeRollback, casey).getValue(thursday).single())
        val friday = thursday.plusDays(1)
        val first = once.copy(minute = 105)
        assertEquals(friday.toEpochDay(), first.prepared(beforeRollback, casey).date)
        assertEquals(beforeRollback + 15 * MINUTE, first.next(beforeRollback, casey))
        val alreadyPast = once.copy(minute = 22 * 60)
        assertEquals(friday.at(22 * 60, casey), alreadyPast.next(beforeRollback, casey))
        assertEquals(friday.at(once.minute, casey), once.next(repeatedEvening, casey))
    }

    @Test fun aOneTimeReminderBelongsToTheOccurrenceInThePreview() {
        val draft = once.copy(options = WakeOptions(durationMin = 10, reminderMin = 0))
        val prompt = repeatedEvening - 10 * MINUTE
        for (alarm in listOf(draft, draft.prepared(beforeRollback, casey))) {
            assertEquals(prompt, alarm.nextReminder(beforeRollback, false, casey)?.at)
            assertTrue(alarm.acceptsReminder(prompt, prompt + 1, false, casey))
            assertNull(alarm.nextReminder(prompt, false, casey))
        }
        val shifted = due - 10 * MINUTE
        assertEquals(shifted, draft.nextReminder(at, false, zone)?.at)
        assertEquals(shifted, draft.prepared(at, zone).nextReminder(shifted - 1, false, zone)?.at)
    }

    @Test fun aOneTimeAlarmKeepsTheRequestedDateWhenTheClockSkipsToTomorrow() {
        assertEquals(due, saturday.at(once.minute, zone))
        assertEquals(sunday, due.local(zone).toLocalDate())
        assertEquals(30, due.local(zone).toLocalTime().minutes())
        assertEquals(due, once.next(at, zone))
        val selected = once.prepared(at, zone)
        assertEquals(saturday.toEpochDay(), selected.date)
        assertEquals(due, selected.next(at, zone))
        assertEquals(due, selected.next(due - 1, zone))
        assertEquals(selected, selected.prepared(due - 1, zone))
        assertNull(selected.next(due, zone))
        // Choosing a new 23:30 on Sunday morning means Sunday evening.
        assertEquals(sunday.toEpochDay(), once.prepared(due - 1, zone).date)
        assertEquals(sunday.at(once.minute, zone), once.next(due - 1, zone))
        assertEquals(sunday.toEpochDay(), selected.prepared(due, zone).date)
    }

    @Test fun aSaturdayAlarmShiftedIntoSundayStillPassesTheReceiversDeadlineCheck() {
        assertEquals(due, weekly.next(at, zone))
        assertEquals(due, weekly.next(due - 1, zone))
        val plan = listOf(weekly).plan(listOf(weekly), due, due + 1000, zone, mapOf(weekly.id to due))
        assertEquals(Due(weekly, due), plan.next)
        val book = ClockState(plan.alarms, plan.next, deadlines = plan.deadlines)
        assertEquals(plan, book.replan(plan.alarms, due + 1, 0, Replan.CLOCK_CHANGE, zone))
        val timer = Alarm(kind = AlarmKind.NAP, fixed = due - 1000)
        val arrival = Due(timer, due - 1000)
        assertEquals(listOf(arrival, plan.next), listOf(timer, weekly).arrivals(arrival, due, false, zone))
        assertEquals(saturday.plusWeeks(1).at(once.minute, zone), weekly.next(due, zone))
    }

    @Test fun consumingSaturdaysShiftedAlarmLeavesTheRegularSundayEveningInPlace() {
        assertEquals(due, daily.next(at, zone))
        val consumed = requireNotNull(daily.consumed(due, zone))
        val next = sunday.at(daily.minute, zone)
        assertEquals(saturday.toEpochDay(), consumed.consumedDay)
        assertEquals(next, consumed.next(due, zone))
        assertEquals(next, consumed.next(due - MINUTE, zone))
        assertTrue(consumed.canChange(sunday))
        assertFalse(consumed.canChange(saturday))
        val delayed = listOf(daily).weekAhead(due, zone, mapOf(daily.id to due))
        assertEquals(listOf(next), delayed.getValue(sunday).map { it.at })
    }

    @Test fun theCalendarShowsTheRealDeliveryDateOfAMovedAlarm() {
        val week = listOf(weekly).weekAhead(at, zone)
        assertTrue(week.getValue(saturday).isEmpty())
        val slot = week.getValue(sunday).single()
        assertEquals(weekly, slot.alarm)
        assertFalse(slot.skipped)
        assertEquals(due, slot.at)
        assertEquals(saturday, slot.shiftedFrom)
        assertEquals(slot, listOf(weekly).weekAhead(due - 1, zone).getValue(sunday).single())
        val both = listOf(daily).weekAhead(at, zone).getValue(sunday)
        assertEquals(listOf(due, sunday.at(daily.minute, zone)), both.map { it.at })
        assertEquals(listOf(saturday, null), both.map { it.shiftedFrom })
        assertEquals(listOf(due), listOf(once).weekAhead(at, zone).getValue(sunday).map { it.at })
        val earlier = listOf(weekly).weekAhead(at - 6 * DAY, zone)
        assertTrue(earlier.values.all { it.isEmpty() })
    }

    @Test fun aDateExceptionRemainsEditableWhileItsDeliveryIsStillAhead() {
        val regular = daily.copy(minute = 7 * 60)
        val changed = regular.changeDate(saturday, daily.minute, at, zone)
        val before = due - 1
        assertEquals(changed, changed.prepared(before, zone))
        assertEquals(due, changed.next(before, zone))
        assertEquals(saturday, changed.scheduledDay(due, zone))
        val skipped = changed.copy(skipDay = changed.scheduledDay(due, zone).toEpochDay())
        assertEquals(sunday.at(regular.minute, zone), skipped.next(before, zone))
        val slot = listOf(skipped).weekAhead(before, zone).getValue(sunday).first()
        assertTrue(slot.skipped)
        assertTrue(slot.changed(sunday))
        assertEquals(saturday, slot.shiftedFrom)
        assertEquals(due + MINUTE, changed.changeDate(saturday, daily.minute + 1, before, zone).next(before, zone))
        assertEquals(sunday.at(regular.minute, zone), changed.changeDate(saturday, null, before, zone).next(before, zone))
        assertEquals(regular, changed.prepared(due + HOUR, zone))
        assertThrows(IllegalArgumentException::class.java) { changed.changeDate(saturday, null, due + HOUR, zone) }
    }

    @Test fun aSkippedExceptionCannotTurnBackOnAfterMidnight() {
        val skipped = daily.changeDate(saturday, null, at, zone)
        assertEquals(skipped, skipped.prepared(due - 1, zone))
        val next = sunday.at(daily.minute, zone)
        assertEquals(next, skipped.next(due - 1, zone))
        val slots = listOf(skipped).weekAhead(due - 1, zone).getValue(sunday)
        assertEquals(listOf(due, next), slots.map { it.at })
        assertEquals(listOf(true, false), slots.map { it.skipped })
        assertEquals(due, skipped.withoutChange(saturday).next(due - 1, zone))
        val breakUntilSunday = daily.copy(repeat = RepeatRule(resumeDay = sunday.toEpochDay()))
        assertEquals(next, breakUntilSunday.next(at, zone))
        assertEquals(listOf(next), listOf(breakUntilSunday).weekAhead(at, zone).getValue(sunday).map { it.at })
    }

    @Test fun aSundayExceptionCanRingBeforeTheDisplacedSaturdayTime() {
        val changed = daily.changeDate(sunday, 10, at, zone)
        val first = sunday.at(10, zone)
        assertTrue(first < due)
        assertEquals(first, changed.next(at, zone))
        assertEquals(sunday, changed.scheduledDay(first, zone))
        assertEquals(listOf(first, due), listOf(changed).weekAhead(at, zone).getValue(sunday).map { it.at })
        val firstUsed = requireNotNull(changed.consumed(first, zone))
        assertEquals(due, firstUsed.next(first - MINUTE, zone))
        val bothUsed = requireNotNull(firstUsed.consumed(due, zone)).checked()
        assertEquals(sunday.plusDays(1).at(daily.minute, zone), bothUsed.next(first - MINUTE, zone))
        assertTrue(listOf(bothUsed).weekAhead(first - MINUTE, zone).getValue(sunday).isEmpty())
    }

    @Test fun identicalDeadlinesStayConsumedEvenWhenSmartWakeUpRingsBeforeBoth() {
        val changed = daily.changeDate(sunday, 30, at, zone)
        assertEquals(due, changed.next(at, zone))
        val consumed = requireNotNull(changed.consumed(due, zone)).checked()
        assertEquals(sunday.plusDays(1).at(daily.minute, zone), consumed.next(due - MINUTE, zone))
        assertFalse(consumed.canChange(saturday))
        assertFalse(consumed.canChange(sunday))
        assertEquals(consumed, json.decodeFromString<Alarm>(json.encodeToString(consumed)))
        assertTrue(listOf(consumed).weekAhead(due - MINUTE, zone).getValue(sunday).isEmpty())
    }

    @Test fun aLateBroadcastKeepsDistinctShiftedAlarmsAndCoalescesTheSameInstant() {
        val other = Alarm(kind = AlarmKind.GOAL, fixed = due - 4 * MINUTE)
        val initial = Due(other, requireNotNull(other.fixed))
        for (offset in -1..1) {
            val revised = daily.changeDate(sunday, 30 + offset, at, zone)
            val alarms = listOf(other, revised)
            val plan = alarms.plan(emptyList(), null, at, zone)
            val arrived = alarms.arrivals(initial, due + MINUTE, false, zone, plan.deadlines)
            val times = listOf(initial.at, due, due + offset * MINUTE).distinct().sorted()
            assertEquals(times, arrived.map { it.at })
            assertEquals(listOf(other.id) + List(times.size - 1) { revised.id }, arrived.map { it.alarm.id })
            val after = alarms.afterDelivery(arrived, zone).single().checked()
            assertEquals(sunday.plusDays(1).at(daily.minute, zone), after.next(initial.at, zone))
            assertFalse(after.canChange(saturday))
            assertFalse(after.canChange(sunday))
        }
    }

    @Test fun adjacentDaysAreBoundedAndCopiedAlarmsAndSnoozesStartFresh() {
        val day = sunday.toEpochDay()
        val both = daily.copy(consumedDay = day, adjacentConsumedDay = day - 1).checked()
        assertEquals(daily, both.copy(enabled = false, skipDay = day + 1).restarted())
        for (new in listOf(Preferences(alarmDefaults = both).newAlarm(), requireNotNull(both.followUp(due, true)))) {
            assertNull(new.consumedDay)
            assertNull(new.adjacentConsumedDay)
            new.checked()
        }
        for (bad in listOf(both.copy(consumedDay = null), both.copy(adjacentConsumedDay = day),
            both.copy(adjacentConsumedDay = day - 2), both.copy(adjacentConsumedDay = day + 2),
            daily.copy(consumedDay = 0, adjacentConsumedDay = -1),
            daily.copy(consumedDay = 47_500, adjacentConsumedDay = 47_501))) {
            assertThrows(IllegalArgumentException::class.java) { bad.checked() }
        }
        daily.copy(consumedDay = 0, adjacentConsumedDay = 1).checked()
        daily.copy(consumedDay = 47_500, adjacentConsumedDay = 47_499).checked()
        val later = requireNotNull(both.consumed(sunday.plusWeeks(1).at(daily.minute, zone), zone))
        assertNull(later.adjacentConsumedDay)
        assertTrue(later.canChange(sunday.plusDays(1)))
    }

    @Test fun skippedDatesAndWholeDayJumpsRetainTheRequestedWeekday() {
        val apia = ZoneId.of("Pacific/Apia")
        val friday = LocalDate.of(2011, 12, 30)
        val thursday = friday.minusDays(1)
        val before = thursday.at(23 * 60, apia)
        val fire = friday.plusDays(1).at(420, apia)
        val alarm = Alarm(minute = 420, days = 16)
        assertEquals(fire, alarm.next(before, apia))
        assertEquals(fire, alarm.next(fire - 1, apia))
        assertEquals(friday, alarm.scheduledDay(fire, apia))
        val one = Alarm(minute = 420).prepared(before, apia)
        assertEquals(friday.toEpochDay(), one.date)
        assertEquals(fire, one.next(fire - 1, apia))
        assertEquals(friday, listOf(alarm).weekAhead(before, apia).getValue(friday.plusDays(1)).single().shiftedFrom)
        assertEquals(friday.plusWeeks(1).at(420, apia), requireNotNull(alarm.consumed(fire, apia)).next(fire - 1, apia))
    }

    @Test fun aReminderAndSmartStartStillReachTheCorrectWakeUpAfterMidnight() {
        val settings = WakeOptions(durationMin = 10, reminderMin = 0, smartStart = true)
        val wake = weekly.copy(options = settings)
        for ((tracking, lead) in listOf(false to 10, true to 65)) {
            val prompt = due - lead * MINUTE
            assertEquals(Due(wake, prompt), wake.nextReminder(at, tracking, zone))
            assertTrue(wake.acceptsReminder(prompt, prompt + 1, tracking, zone))
            assertEquals(saturday.plusWeeks(1).at(wake.minute, zone) - lead * MINUTE,
                wake.nextReminder(prompt, tracking, zone)?.at)
        }
    }

    @Test fun automaticBedtimeKeepsItsOwnWeekdayAcrossTheClockJump() {
        val schedule = BedSchedule(days = weekly.days)
        val minute = daily.minute
        val book = ClockState(bedtime = minute, remindMin = 10, autoTrack = true, schedule = schedule)
        val prompt = due - 10 * MINUTE
        assertEquals(due, schedule.next(at, minute, zone = zone))
        assertEquals(due, schedule.next(due - 1, minute, zone = zone))
        assertEquals(prompt, schedule.next(prompt - 1, minute, 10, zone))
        assertTrue(book.acceptsBedtime(due, due, true, zone))
        assertTrue(book.acceptsBedtime(prompt, prompt, false, zone))
        val next = schedule.nextBedtime(due - 1, minute, zone)
        assertEquals(saturday, next.day)
        assertEquals(due, next.at)
        val skipped = schedule.copy(skipDay = next.day.toEpochDay())
        assertFalse(book.copy(schedule = skipped).acceptsBedtime(due, due, true, zone))
        assertEquals(saturday.plusWeeks(1).at(minute, zone), skipped.next(due - 1, minute, zone = zone))
        val earlier = BedSchedule(alternateDays = 64, alternateMinute = 10)
        val exception = sunday.at(10, zone)
        assertEquals(exception, earlier.next(at, minute, zone = zone))
        assertEquals(due, earlier.next(exception, minute, zone = zone))
    }
}
