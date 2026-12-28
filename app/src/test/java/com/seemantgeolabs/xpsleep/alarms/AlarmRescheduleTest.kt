package com.seemantgeolabs.xpsleep.alarms

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AlarmRescheduleTest {
    private val london = ZoneId.of("Europe/London")
    private val day = LocalDate.of(2026, 12, 28)
    private val at = day.at(420, london)
    private val morning = Alarm(days = 127)
    private val once = Alarm(date = day.toEpochDay(), minute = 421)
    private val timer = Alarm(kind = AlarmKind.NAP, fixed = at)
    private val later = timer.copy(id = newId(), fixed = at + 30_000)

    private fun book(vararg alarms: Alarm): ClockState {
        val plan = alarms.toList().plan(emptyList(), null, at - MINUTE, london)
        return ClockState(plan.alarms, plan.next, deadlines = plan.deadlines)
    }

    @Test fun anAutomaticTimeCorrectionDoesNotLoseAnImminentLocalAlarm() {
        val pending = book(morning, once)
        for (delta in listOf(0, 10_000L, DELIVERY_GRACE)) {
            val plan = pending.replan(pending.alarms, at + delta, delta, Replan.CLOCK_CHANGE, london)
            assertEquals(Due(morning, at), plan.next)
            assertEquals(pending.deadlines, plan.deadlines)
            assertEquals(pending.alarms, plan.alarms)
        }
        val late = pending.replan(pending.alarms, at + DELIVERY_GRACE + 1, 0, Replan.CLOCK_CHANGE, london)
        assertEquals(Due(once, at + MINUTE), late.next)
        assertEquals(at + DAY, late.deadlines[morning.id])
        val before = pending.replan(pending.alarms, at - 1, -5_000, Replan.UPDATE, london)
        assertEquals(Due(morning, at), before.next)
        val reset = pending.replan(pending.alarms, at, 0, Replan.RESET, london)
        assertEquals(Due(once, at + MINUTE), reset.next)
        assertEquals(at + DAY, reset.deadlines[morning.id])
    }

    @Test fun countdownsKeepTheirOrderAndElapsedTimeWhenTheWallClockMoves() {
        for (shift in listOf(-3 * HOUR, 5 * HOUR)) {
            val current = at + shift + MINUTE
            val pending = book(later, timer)
            val fresh = timer.copy(id = newId(), fixed = current + MINUTE)
            val next = pending.replan(pending.alarms + fresh, current, shift, Replan.CLOCK_CHANGE, london)
            val a = Due(timer.shiftTimer(shift), at + shift)
            val b = Due(later.shiftTimer(shift), at + shift + 30_000)
            assertEquals(a, next.next)
            assertEquals(mapOf(timer.id to a.at, later.id to b.at, fresh.id to fresh.fixed), next.deadlines)
            assertEquals(listOf(a, b), next.alarms.arrivals(a, current, false, london, next.deadlines))
            assertEquals(fresh, next.alarms.last())
            val expired = pending.replan(pending.alarms, current + DELIVERY_GRACE, shift, Replan.UPDATE, london)
            assertTrue(expired.alarms.isEmpty())
            assertNull(expired.next)
            val future = pending.replan(pending.alarms, at + shift - 1, shift, Replan.UPDATE, london)
            assertEquals(a, future.next)
        }
    }

    @Test fun travelMovesWallAlarmsAndKeepsPendingCountdowns() {
        val pending = book(timer, morning, once)
        val newYork = ZoneId.of("America/New_York")
        val paris = ZoneId.of("Europe/Paris")
        val current = at + 2 * MINUTE
        val same = pending.replan(pending.alarms, current, 0, Replan.CLOCK_CHANGE, ZoneId.of("UTC"))
        assertEquals(pending.deadlines, same.deadlines)
        val west = pending.replan(pending.alarms, current, 0, Replan.CLOCK_CHANGE, newYork)
        assertEquals(Due(timer, at), west.next)
        assertEquals(at + 5 * HOUR, west.deadlines[morning.id])
        assertEquals(at + 5 * HOUR + MINUTE, west.deadlines[once.id])
        val east = pending.replan(pending.alarms, current, 0, Replan.CLOCK_CHANGE, paris)
        assertEquals(Due(timer, at), east.next)
        assertEquals(at + DAY - HOUR, east.deadlines[morning.id])
        assertEquals(once.copy(enabled = false), east.alarms.last())
        val due = requireNotNull(pending.planned)
        assertEquals(listOf(due), pending.alarms.arrivals(due, current, false, paris, pending.deadlines))
        assertEquals(3, pending.alarms.arrivals(due, current, false, london, pending.deadlines).size)
    }

    @Test fun missingDeadlineDataNeverBackdatesARegularAlarmAfterTravel() {
        val legacy = book(morning, once).copy(deadlines = emptyMap())
        val current = at + 2 * MINUTE
        val plan = legacy.replan(legacy.alarms, current, 0, Replan.CLOCK_CHANGE, london)
        assertEquals(legacy.planned, plan.next)
        assertFalse(plan.alarms.last().enabled)
        val none = legacy.copy(planned = null).replan(legacy.alarms, current, HOUR, Replan.CLOCK_CHANGE, london)
        assertEquals(Due(morning, at + DAY), none.next)
        assertFalse(none.alarms.last().enabled)
        val new = ClockState().replan(listOf(later), at, HOUR, Replan.UPDATE, london)
        assertEquals(Due(later, at + 30_000), new.next)
    }

    @Test fun aRestartCanRecoverTodaysAlarmButAClockJumpCannotCreateALateOccurrence() {
        val yesterday = at - DAY
        val stale = ClockState(listOf(morning), Due(morning, yesterday), deadlines = mapOf(morning.id to yesterday))
        val current = at + MINUTE
        val restarted = stale.replan(stale.alarms, current, 0, Replan.UPDATE, london)
        assertEquals(Due(morning, at), restarted.next)
        assertEquals(mapOf(morning.id to at), restarted.deadlines)
        for (mode in listOf(Replan.UPDATE, Replan.CLOCK_CHANGE)) {
            val changed = stale.replan(stale.alarms, current, DAY, mode, london)
            assertEquals(Due(morning, at + DAY), changed.next)
            assertEquals(mapOf(morning.id to at + DAY), changed.deadlines)
        }
        val travel = stale.replan(stale.alarms, current, 0, Replan.CLOCK_CHANGE, london)
        assertEquals(at + DAY, travel.next?.at)
    }
}
