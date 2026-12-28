package com.seemantgeolabs.xpsleep.alarms

import com.seemantgeolabs.xpsleep.core.*
import java.time.ZoneId

internal enum class Replan { UPDATE, CLOCK_CHANGE, RESET }

/** Keep pending instants distinct, even when several countdowns have elapsed during a clock change. */
internal fun ClockState.replan(
    next: List<Alarm>, at: Long, shift: Long, mode: Replan, zone: ZoneId = ZoneId.systemDefault(),
): AlarmPlan {
    val previous = when {
        mode == Replan.RESET -> alarms.filter { it.fixed != null }
        mode == Replan.UPDATE && shift == 0L -> alarms
        else -> alarms.filter { it.fixed != null || stillDue(it, at, zone) }
    }
    if (shift == 0L) return next.plan(previous, planned?.at, at, zone, deadlines)
    val existing = previous.toSet()
    val moved = previous.map { it.shiftTimer(shift) }
    // A timer created after the clock changed already uses the new wall time.
    val timers = next.map { if (it.fixed != null && it in existing) it.shiftTimer(shift) else it }
    val shifted = moved.mapNotNull { alarm -> alarm.fixed?.let { alarm.id to it } }.toMap()
    val first = planned?.at?.let { minOf(it, shifted.values.minOrNull() ?: it) }
    return timers.plan(moved, first, at, zone, deadlines + shifted)
}

/** A small automatic correction must not skip an alarm that Android is about to deliver. */
private fun ClockState.stillDue(alarm: Alarm, at: Long, zone: ZoneId): Boolean {
    val due = deadlines[alarm.id] ?: planned?.takeIf { it.alarm.id == alarm.id }?.at ?: return false
    return due in at - DELIVERY_GRACE..at && alarm.next(due - 1, zone) == due
}
