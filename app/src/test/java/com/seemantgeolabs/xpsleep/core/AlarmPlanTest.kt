package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AlarmPlanTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val date = LocalDate.of(2026, 12, 29)
    private val at = date.at(420, zone)
    private val regular = Alarm(date = date.toEpochDay(), title = "Work")
    private val second = regular.copy(id = newId(), title = "Other")
    private val nap = Alarm(kind = AlarmKind.NAP, fixed = at)
    private val weekly = Alarm(days = 127)
    private val snooze = requireNotNull(regular.followUp(at, true))

    @Test fun editingANameWhileTheReceiverIsWaitingKeepsTheTimeAndOrder() {
        val both = listOf(regular, second, nap)
        val draft = regular.copy(title = "Changed")
        for (late in listOf(0, 1L, MINUTE, DELIVERY_GRACE)) {
            val edited = both.withAlarm(draft, at, at + late, zone)
            assertEquals(listOf(draft, second, nap), edited)
            val plan = edited.plan(both, at, at + late, zone)
            assertEquals(Due(draft, at), plan.next)
            assertEquals(edited, plan.alarms)
            assertEquals(Due(second, at), edited.drop(1).plan(both, at, at + late, zone).next)
            assertEquals(Due(nap, at), edited.drop(2).plan(both, at, at + late, zone).next)
        }
        val next = both.withAlarm(draft, at, at + DELIVERY_GRACE + 1, zone)
        assertEquals(draft.copy(date = date.plusDays(1).toEpochDay()), next.first())
        val unarmed = both.withAlarm(draft, null, at, zone)
        assertEquals(next, unarmed)
        assertEquals(at + DAY, unarmed.first().next(at, zone))
    }

    @Test fun recoveredQueueIncludesOnlyPreviouslyScheduledRecentDeadlines() {
        val earlier = nap.copy(id = newId(), fixed = at - 15 * MINUTE)
        val later = nap.copy(id = newId(), fixed = at + 2 * MINUTE)
        val newAlarm = Alarm(days = 127, minute = 418)
        val pending = listOf(earlier, later, weekly, nap)
        val kept = listOf(later, newAlarm, weekly, nap)
        val plan = (pending + newAlarm).plan(pending, earlier.fixed, at + 3 * MINUTE, zone)
        assertEquals(Due(weekly, at), plan.next)
        assertEquals(kept.toSet(), plan.alarms.toSet())
        val resumed = listOf(weekly, later).plan(pending, at, at + 11 * MINUTE, zone)
        assertEquals(Due(later, requireNotNull(later.fixed)), resumed.next)
        assertEquals(Due(weekly, at + DAY), listOf(weekly).plan(pending, at, at + 11 * MINUTE, zone).next)
    }

    @Test fun disabledChangedConsumedAndFreshlyRestoredAlarmsNeverCatchUp() {
        val all = listOf(regular, nap, weekly)
        val off = regular.copy(enabled = false)
        val tomorrow = requireNotNull(weekly.consumed(at, zone))
        val deferred = nap.copy(fixed = at + MINUTE)
        val changed = listOf(off, tomorrow, deferred)
        assertEquals(AlarmPlan(changed, Due(deferred, at + MINUTE), mapOf(weekly.id to at + DAY, nap.id to at + MINUTE)),
            changed.plan(all, at, at + 1, zone))
        assertEquals(AlarmPlan(listOf(off, weekly), Due(weekly, at + DAY), mapOf(weekly.id to at + DAY)),
            all.plan(all, null, at + 1, zone))
        assertEquals(AlarmPlan(listOf(off), null), listOf(regular).plan(listOf(off), at, at, zone))
        assertEquals(AlarmPlan(listOf(off), null), listOf(regular).plan(all, at + 1, at, zone))
        assertEquals(AlarmPlan(emptyList(), null), emptyList<Alarm>().plan(all, at, at, zone))
        assertEquals(AlarmPlan(all, Due(regular, at), all.associate { it.id to at }), all.plan(all, at, at - 1, zone))
    }

    @Test fun newAndRetimedWeeklyAlarmsDoNotRingRetroactivelyDuringADelayedBroadcast() {
        val old = weekly.copy(minute = 480)
        val valid = weekly.copy(id = newId(), minute = 421)
        val original = listOf(regular, old, valid)
        val added = Alarm(days = 127, minute = 423)
        val moved = old.copy(minute = 422)
        val later = Alarm(days = 127, minute = 426)
        val changed = listOf(regular, moved, valid, added, later)
        val initial = original.plan(emptyList(), null, at - 1, zone)
        val updated = changed.plan(original, at, at + 4 * MINUTE, zone, initial.deadlines)
        assertEquals(at + DAY + 2 * MINUTE, updated.deadlines[moved.id])
        assertEquals(at + DAY + 3 * MINUTE, updated.deadlines[added.id])
        val retry = changed.plan(changed, at, at + 5 * MINUTE, zone, updated.deadlines)
        assertEquals(updated, retry)
        val late = requireNotNull(retry.next)
        val expected = listOf(Due(regular, at), Due(valid, at + MINUTE), Due(later, at + 6 * MINUTE))
        assertEquals(expected, changed.arrivals(late, at + 6 * MINUTE, false, zone, retry.deadlines))
        assertEquals(expected.drop(1).first(), changed.drop(1).plan(changed, at, at + 6 * MINUTE, zone, retry.deadlines).next)
        assertEquals(expected.take(1), changed.arrivals(late, at + 6 * MINUTE, true, zone, retry.deadlines))
        assertEquals(Due(moved, at + DAY + 2 * MINUTE), listOf(moved, added).plan(changed, at, at + 6 * MINUTE, zone, retry.deadlines).next)
    }

    @Test fun olderRecurringDeadlinesStillAllowTheMostRecentMissedOccurrenceAfterRestart() {
        val alarms = listOf(weekly, nap)
        val overdue = alarms.plan(alarms, at - DAY, at + MINUTE, zone, mapOf(weekly.id to at - DAY, nap.id to at))
        assertEquals(Due(weekly, at), overdue.next)
        assertEquals(mapOf(weekly.id to at, nap.id to at), overdue.deadlines)
        val changedZone = alarms.plan(listOf(nap), at, at + MINUTE, zone, overdue.deadlines)
        assertEquals(Due(nap, at), changedZone.next)
        assertEquals(mapOf(weekly.id to at + DAY, nap.id to at), changedZone.deadlines)
    }

    @Test fun staleTimesCannotJoinAnUnrelatedBroadcastOrRetainAnUnarmedAlarm() {
        val due = Due(regular, at)
        val alarms = listOf(regular, second, nap)
        for (stale in listOf(at - 1, at + 1, at + MINUTE + 1)) {
            val deadlines = mapOf(second.id to stale, nap.id to stale)
            assertEquals(listOf(due), alarms.arrivals(due, at + MINUTE, false, zone, deadlines))
        }
        val renamed = regular.copy(title = "Tomorrow")
        val pending = alarms.withAlarm(renamed, null, at, zone)
        assertEquals(date.plusDays(1).toEpochDay(), pending.first().date)
        assertEquals(renamed, alarms.withAlarm(renamed, at, at, zone).first())
    }

    @Test fun metadataChangesToDisabledParentsPreserveTheirActiveSnoozes() {
        val off = regular.copy(enabled = false)
        val enabled = listOf(regular, snooze, nap)
        val disabled = listOf(off, snooze, nap)
        val renamed = off.copy(title = "Changed")
        assertEquals(listOf(off, nap), enabled.withAlarm(off, at, at - 1, zone))
        assertEquals(listOf(renamed, snooze, nap), disabled.withAlarm(renamed, null, at - 1, zone))
        val reenabled = disabled.withAlarm(regular, snooze.fixed, at + 1, zone)
        assertEquals(at + DAY, reenabled.first().next(at + 1, zone))
        assertEquals(snooze, reenabled[1])
        val future = enabled.withAlarm(second, null, at, zone)
        assertEquals(second.copy(date = date.plusDays(1).toEpochDay()), future.last())
        assertEquals(at + MINUTE, enabled.withAlarm(regular.copy(minute = 421), at, at, zone).first().next(at, zone))
    }

    @Test fun invalidAndExcessAlarmsFailWithoutChangingTheSchedule() {
        val full = List(300) { Alarm() }
        assertEquals(300, full.withAlarm(full.last().copy(title = "Last"), null, at, zone).size)
        assertThrows(IllegalArgumentException::class.java) { full.withAlarm(regular, null, at, zone) }
        assertThrows(IllegalArgumentException::class.java) { emptyList<Alarm>().withAlarm(nap.copy(fixed = 0), null, at, zone) }
        assertEquals("", full.last().title)
    }

    @Test fun delayedDeliveryUsesDeadlineOrderWithStableTiesAndLeavesFutureAlarmsPending() {
        val later = nap.copy(id = newId(), fixed = at + MINUTE)
        val pending = nap.copy(id = newId(), fixed = at + MINUTE + 1)
        val past = nap.copy(id = newId(), fixed = at - 1)
        val alarms = listOf(later, pending, regular, past, nap, second.copy(enabled = false))
        val due = Due(regular, at)
        assertEquals(listOf(due, Due(nap, at), Due(later, at + MINUTE)), alarms.arrivals(due, at + MINUTE, false, zone))
        assertEquals(listOf(due, Due(nap, at)), alarms.arrivals(due, at, false, zone))
        assertEquals(listOf(due, Due(nap, at)), alarms.arrivals(due, at - 1, false, zone))
        assertEquals(listOf(due), alarms.arrivals(due, at - 1, true, zone))
    }

    @Test fun aLateBroadcastCoversBothDatesOfTheSameAlarmAcrossMidnight() {
        val before = date.at(23 * 60 + 55, zone)
        val tomorrow = date.plusDays(1)
        val first = weekly.copy(minute = 1435).changeDate(tomorrow, 5, before - HOUR, zone)
        val second = before + DELIVERY_GRACE
        val timer = nap.copy(fixed = second)
        val alarms = listOf(first, timer)
        val due = Due(first, before)
        val pending = alarms.plan(emptyList(), null, before - 1, zone)
        assertEquals(due, pending.next)
        val earlier = alarms.arrivals(due, second - 1, false, zone, pending.deadlines)
        assertEquals(listOf(due), earlier)
        val delivered = alarms.arrivals(due, second, false, zone, pending.deadlines)
        assertEquals(listOf(before, second, second), delivered.map { it.at })
        assertEquals(listOf(first.id, first.id, timer.id), delivered.map { it.alarm.id })
        val afterFirst = alarms.afterDelivery(earlier, zone)
        assertEquals(listOf(first.copy(consumedDay = date.toEpochDay()), timer), afterFirst)
        assertEquals(second, afterFirst.first().next(before - 1, zone))
        val remaining = alarms.afterDelivery(delivered, zone).single().checked()
        assertEquals(tomorrow.toEpochDay(), remaining.consumedDay)
        assertEquals(date.toEpochDay(), remaining.adjacentConsumedDay)
        assertEquals(before + 2 * DAY, remaining.next(before - 1, zone))
        assertEquals(listOf(due), alarms.arrivals(due, before - 1, true, zone, pending.deadlines))
    }

    @Test fun anExpiredBroadcastCannotSweepInTheNextDaysUnrelatedAlarms() {
        val late = nap.copy(fixed = at + DELIVERY_GRACE + 1)
        val alarms = listOf(regular, weekly, late)
        val due = Due(regular, at)
        val arrivals = alarms.arrivals(due, at + DAY, false, zone)
        assertEquals(listOf(due, Due(weekly, at)), arrivals)
        val after = alarms.afterDelivery(arrivals, zone)
        assertEquals(listOf(regular.copy(enabled = false), weekly.copy(consumedDay = date.toEpochDay()), late), after)
        assertEquals(alarms, alarms.afterDelivery(emptyList(), zone))
    }
}
