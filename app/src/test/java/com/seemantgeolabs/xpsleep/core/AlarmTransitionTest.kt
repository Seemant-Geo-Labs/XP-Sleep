package com.seemantgeolabs.xpsleep.core

import com.seemantgeolabs.xpsleep.alarms.ClockState
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class AlarmTransitionTest {
    private val zone = ZoneId.of("America/New_York")
    private val day = LocalDate.of(2026, 11, 1)
    private val first = Instant.parse("2026-11-01T05:30:00Z").toEpochMilli()
    private val second = first + HOUR
    private val tomorrow = second + DAY
    private val once = Alarm(minute = 90)
    private val pinned = once.copy(date = day.toEpochDay())
    private val daily = Alarm(minute = 90, days = 127)

    @Test fun theLocalCalendarUsesTheSameTimeAsTheSelectedAlarm() {
        val before = day.minusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals(pinned.next(before), day.alarmAt(pinned.minute, before))
        assertEquals(day.at(90, ZoneId.systemDefault()), day.alarmAt(pinned.minute, before))
    }

    @Test fun aNewOneTimeAlarmCanStillRingInTheRemainingLocalHour() {
        assertEquals(first, pinned.next(first - 1, zone))
        for (at in listOf(first, first + MINUTE, second - 30 * MINUTE, second - 1)) {
            assertEquals(pinned, once.prepared(at, zone))
            assertEquals(pinned, pinned.prepared(at, zone))
            assertEquals(second, once.next(at, zone))
            assertEquals(second, pinned.next(at, zone))
            assertEquals(listOf(AlarmSlot(pinned, second, false)), listOf(once).weekAhead(at, zone)[day])
        }
        assertNull(pinned.next(second, zone))
        assertEquals(tomorrow, once.next(second, zone))
        assertEquals(day.plusDays(1).toEpochDay(), pinned.prepared(second, zone).date)
        assertTrue(listOf(pinned).weekAhead(second, zone).getValue(day).isEmpty())
    }

    @Test fun aConsumedAlarmCannotRingTwiceEvenIfItWasSmartOrDelayed() {
        val previous = listOf(daily, pinned)
        for (at in listOf(first - 1, first, first + 20 * MINUTE, second - 1)) {
            for (alarm in previous) {
                val consumed = requireNotNull(alarm.consumed(first, zone))
                assertTrue(listOf(consumed).weekAhead(at, zone).getValue(day).isEmpty())
                assertEquals(if (alarm.days == 0) null else tomorrow, consumed.next(at, zone))
            }
        }
        val armed = previous.plan(emptyList(), null, first - 1, zone)
        val delayed = previous.plan(previous, first, first + DELIVERY_GRACE, zone, armed.deadlines)
        assertEquals(armed, delayed)
        assertEquals(previous.map { Due(it, first) },
            previous.arrivals(requireNotNull(delayed.next), first + DELIVERY_GRACE, false, zone, delayed.deadlines))
    }

    @Test fun aDelayedFirstRingDoesNotAdvertiseASecondRingInTheCalendar() {
        val alarms = listOf(daily, pinned)
        val firstPlan = alarms.plan(emptyList(), null, first - MINUTE, zone)
        val after = first + MINUTE
        val delayed = alarms.plan(alarms, first, after, zone, firstPlan.deadlines)
        assertEquals(first, delayed.next?.at)
        assertTrue(alarms.weekAhead(first, zone, firstPlan.deadlines).getValue(day).isEmpty())
        val week = delayed.alarms.weekAhead(after, zone, delayed.deadlines)
        assertTrue(week.getValue(day).isEmpty())
        assertEquals(listOf(AlarmSlot(daily, tomorrow, false)), week.getValue(day.plusDays(1)))
        val later = alarms.plan(emptyList(), null, after, zone)
        assertEquals(listOf(second, second), later.alarms.weekAhead(after, zone, later.deadlines)
            .getValue(day).map { it.at })
        val missedYesterday = mapOf(daily.id to first - DAY)
        assertEquals(second, listOf(daily).weekAhead(after, zone, missedYesterday).getValue(day).single().at)
    }

    @Test fun theUtcOffsetOnlyAppearsWhenTheClockTimeIsAmbiguous() {
        assertEquals(" (UTC-04:00)", first.local(zone).alarmOffset())
        assertEquals(" (UTC-05:00)", second.local(zone).alarmOffset())
        assertEquals("", tomorrow.local(zone).alarmOffset())
        val london = ZoneId.of("Europe/London")
        val summer = LocalDate.of(2026, 10, 25).at(90, london)
        assertEquals(" (UTC+01:00)", summer.local(london).alarmOffset())
        assertEquals(" (UTC)", (summer + HOUR).local(london).alarmOffset())
        assertEquals("", (summer + HOUR).local(ZoneId.of("UTC")).alarmOffset())
    }

    @Test fun anExceptionAndItsSkipUseTheSameOccurrenceAsTheCalendarAndReceiver() {
        val at = second - 20 * MINUTE
        val changed = Alarm(days = 127, minute = 420).changeDate(day, 90, at, zone)
        assertEquals(second, changed.next(at, zone))
        assertEquals(AlarmSlot(changed, second, false), listOf(changed).weekAhead(at, zone).getValue(day).single())
        val skipped = changed.copy(skipDay = day.toEpochDay())
        assertEquals(AlarmSlot(skipped, second, true), listOf(skipped).weekAhead(at, zone).getValue(day).single())
        assertEquals(day.plusDays(1).at(420, zone), skipped.next(at, zone))
        assertEquals(second, skipped.copy(skipDay = null).next(at, zone))
        val alarms = listOf(changed, daily)
        val plan = alarms.plan(emptyList(), null, at, zone)
        assertEquals(alarms.associate { it.id to second }, plan.deadlines)
        assertEquals(alarms.map { Due(it, second) },
            alarms.arrivals(requireNotNull(plan.next), second, false, zone, plan.deadlines))
        assertThrows(IllegalArgumentException::class.java) { changed.changeDate(day, 90, second, zone) }
    }

    @Test fun remindersUseTheChosenWakeTimeAndDoNotDoubleUpBeforeTheFirstRing() {
        val settings = WakeOptions(durationMin = 10, reminderMin = 0, smartStart = true)
        val alarm = daily.copy(options = settings, smartMin = 20)
        val shortLead = 10 * MINUTE
        val longLead = 65 * MINUTE
        for ((tracking, lead) in listOf(false to shortLead, true to longLead)) {
            val original = first - lead
            assertEquals(original, alarm.nextReminder(original - 1, tracking, zone)?.at)
            assertTrue(alarm.acceptsReminder(original, original, tracking, zone))
            assertEquals(tomorrow - lead, alarm.nextReminder(original, tracking, zone)?.at)
            assertEquals(tomorrow - lead, alarm.nextReminder(first - 1, tracking, zone)?.at)
        }
        assertFalse(alarm.acceptsReminder(second - longLead, second - longLead, true, zone))
        assertEquals(second - shortLead, alarm.nextReminder(first + 1, false, zone)?.at)
        assertTrue(alarm.acceptsReminder(second - shortLead, second - shortLead, false, zone))
        assertEquals(tomorrow - longLead, alarm.nextReminder(first + 1, true, zone)?.at)
        assertEquals(tomorrow - shortLead, alarm.nextReminder(second - shortLead, false, zone)?.at)
    }

    @Test fun aPendingFirstAlarmCannotRequestAnotherBedtimeOrStartInTheSameHour() {
        val settings = WakeOptions(durationMin = 10, reminderMin = 0, smartStart = true)
        val alarm = daily.copy(options = settings, smartMin = 5)
        val single = alarm.copy(days = 0, date = day.toEpochDay())
        fun book(a: Alarm, due: Long) = ClockState(listOf(a), Due(a, due), deadlines = mapOf(a.id to due))
        for ((tracking, lead) in listOf(false to 10 * MINUTE, true to 50 * MINUTE)) {
            val earlier = book(alarm, first)
            assertEquals(Due(alarm, first - lead), earlier.nextAlarmReminder(first - lead - 1, tracking, zone))
            val later = single.copy(id = newId())
            val pair = earlier.copy(alarms = listOf(alarm, later), deadlines = mapOf(later.id to second))
            assertEquals(Due(later, second - lead), pair.nextAlarmReminder(first, tracking, zone))
            assertEquals(Due(alarm, tomorrow - lead), earlier.copy(deadlines = emptyMap())
                .nextAlarmReminder(first, tracking, zone))
            for (at in listOf(first, first + 1, first + 5 * MINUTE)) {
                assertEquals(Due(alarm, tomorrow - lead), earlier.nextAlarmReminder(at, tracking, zone))
                assertNull(book(single, first).nextAlarmReminder(at, tracking, zone))
                assertEquals(Due(single, second - lead), book(single, second).nextAlarmReminder(at, tracking, zone))
            }
        }
        // A 60-minute lead would require an alarm created after the first 1:30 to prompt in the past.
        val hour = alarm.copy(smartMin = 15)
        assertFalse(hour.acceptsReminder(first, first + 1, true, zone))
    }

    @Test fun aHalfHourTransitionUsesTheActualZoneOffsets() {
        val island = ZoneId.of("Australia/Lord_Howe")
        val date = LocalDate.of(2026, 4, 5)
        val earlier = Instant.parse("2026-04-04T14:45:00Z").toEpochMilli()
        val later = earlier + 30 * MINUTE
        val alarm = Alarm(minute = 105, date = date.toEpochDay())
        assertEquals(earlier, alarm.next(earlier - 1, island))
        assertEquals(later, alarm.next(earlier, island))
        assertEquals(later, alarm.next(later - 1, island))
        assertEquals(later, listOf(alarm).weekAhead(later - MINUTE, island).getValue(date).single().at)
        assertEquals(" (UTC+10:30)", later.local(island).alarmOffset())
        assertNull(alarm.next(later, island))
    }

    @Test fun aDelayedBroadcastCannotStartTrackingForAnUnscheduledSecondOccurrence() {
        val alarm = daily.copy(smartMin = 5, options = WakeOptions(smartStart = true, durationMin = 10, reminderMin = 0))
        val alarms = listOf(alarm)
        fun book(at: Long): ClockState {
            val plan = alarms.plan(emptyList(), null, at, zone)
            return ClockState(plan.alarms, plan.next, deadlines = plan.deadlines)
        }
        val early = book(first - HOUR)
        val late = book(first + 1)
        assertEquals(first, early.deadline(alarm))
        assertEquals(second, late.deadline(alarm))
        for ((tracking, lead) in listOf(true to 50 * MINUTE, false to 10 * MINUTE)) {
            val prompt = second - lead
            val at = prompt + 1
            assertFalse(early.wakeDue(at))
            assertEquals(tomorrow - lead, early.nextAlarmReminder(prompt - 1, tracking, zone)?.at)
            assertNull(early.alarmForReminder(alarm.id, prompt, at, tracking, zone))
            assertNull(early.copy(deadlines = emptyMap()).alarmForReminder(alarm.id, prompt, at, tracking, zone))
            assertEquals(prompt, late.nextAlarmReminder(prompt - 1, tracking, zone)?.at)
            assertEquals(alarm, late.alarmForReminder(alarm.id, prompt, at, tracking, zone))
            assertNull(late.alarmForReminder(alarm.id, first - lead, first - lead, tracking, zone))
            assertNull(late.alarmForReminder(null, prompt, at, tracking, zone))
            assertNull(late.alarmForReminder("removed", prompt, at, tracking, zone))
            val other = late.copy(planned = Due(once, at))
            assertNull(other.alarmForReminder(alarm.id, prompt, at, tracking, zone))
        }
    }

    @Test fun aReminderCanPrecedeThePreviousDaysWakeOnAnIrregularSchedule() {
        val today = day.at(22 * 60, zone)
        val next = day.plusDays(1).at(6 * 60, zone)
        val alarm = daily.copy(minute = 360, options = WakeOptions(durationMin = 480, reminderMin = 15),
            repeat = RepeatRule(exceptions = mapOf(day.toEpochDay() to 22 * 60)))
        val prompt = today - 15 * MINUTE
        val state = ClockState(listOf(alarm), Due(alarm, today))
        assertEquals(next, alarm.next(today, zone))
        assertEquals(Due(alarm, prompt), state.nextAlarmReminder(prompt - 1, false, zone))
        assertEquals(alarm, state.alarmForReminder(alarm.id, prompt, prompt + MINUTE, false, zone))
    }

    @Test fun aSpringGapMovesTheAlarmForwardWithoutOfferingAnotherOccurrence() {
        val date = LocalDate.of(2026, 3, 8)
        val shifted = Instant.parse("2026-03-08T07:30:00Z").toEpochMilli()
        val alarm = Alarm(minute = 150, date = date.toEpochDay())
        assertEquals(shifted, alarm.next(shifted - 1, zone))
        assertEquals(shifted, listOf(alarm).weekAhead(shifted - HOUR, zone).getValue(date).single().at)
        assertNull(alarm.next(shifted, zone))
    }

    @Test fun changingAnotherAlarmDuringTheRepeatCannotMergeTheTwoWakeTimes() {
        val original = listOf(daily)
        val initial = original.plan(emptyList(), null, first - MINUTE, zone)
        val added = once.prepared(first + 1, zone)
        val both = original.withAlarm(added, first, first + 1, zone)
        val pending = both.plan(original, first, first + 1, zone, initial.deadlines)
        assertEquals(Due(daily, first), pending.next)
        assertEquals(mapOf(daily.id to first, added.id to second), pending.deadlines)
        val updated = both.withAlarm(added.copy(title = "Late shift"), first, first + MINUTE, zone)
        val next = updated.plan(both, first, first + MINUTE, zone, pending.deadlines)
        assertEquals(pending.deadlines, next.deadlines)
        val due = requireNotNull(next.next)
        assertEquals(listOf(due), updated.arrivals(due, first + MINUTE, false, zone, next.deadlines))
        assertEquals(listOf(AlarmSlot(updated.last(), second, false)),
            updated.weekAhead(first + MINUTE, zone, next.deadlines).getValue(day))
        val after = listOf(requireNotNull(daily.consumed(first, zone)), updated.last())
        val restored = after.plan(emptyList(), null, first + MINUTE, zone)
        assertEquals(Due(updated.last(), second), restored.next)
        assertEquals(mapOf(daily.id to tomorrow, added.id to second), restored.deadlines)
    }
}
