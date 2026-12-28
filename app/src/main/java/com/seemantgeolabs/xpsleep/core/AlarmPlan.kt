package com.seemantgeolabs.xpsleep.core

import java.time.ZoneId

const val DELIVERY_GRACE = 10 * MINUTE

data class AlarmPlan(val alarms: List<Alarm>, val next: Due?, val deadlines: Map<String, Long> = emptyMap())

/** A delayed broadcast can cover several deadlines. Ties keep the user's original order. */
fun List<Alarm>.arrivals(
    due: Due, at: Long, smart: Boolean, zone: ZoneId = ZoneId.systemDefault(),
    deadlines: Map<String, Long> = emptyMap(),
): List<Due> {
    if (smart) return listOf(due)
    val through = at.coerceIn(due.at, due.at + DELIVERY_GRACE)
    return mapNotNull { alarm ->
        if (alarm.id == due.alarm.id) due
        else {
            val deadline = deadlines[alarm.id] ?: alarm.next(due.at - 1, zone)
            deadline?.takeIf { it in due.at..through && alarm.next(it - 1, zone) == it }?.let { Due(alarm, it) }
        }
    }.flatMap { it.through(through, zone) }.sortedBy { it.at }
}

/** A date exception can put two occurrences of one repeating alarm a few minutes apart. */
private fun Due.through(last: Long, zone: ZoneId) = generateSequence(this) { current ->
    if (current.at >= last || current.alarm.days == 0) return@generateSequence null
    val remaining = current.alarm.consumeRepeat(current.at, zone)
    val next = remaining.next(current.at, zone) ?: return@generateSequence null
    if (next <= last) Due(remaining, next) else null
}

/** Later arrivals already carry the dates consumed by earlier ones. */
internal fun List<Alarm>.afterDelivery(arrivals: List<Due>, zone: ZoneId = ZoneId.systemDefault()): List<Alarm> {
    val last = arrivals.associateBy { it.alarm.id }
    return mapNotNull { alarm ->
        val due = last[alarm.id] ?: return@mapNotNull alarm
        due.alarm.consumed(due.at, zone)
    }
}

/** Preserve every due occurrence, including a second alarm when the first one was just removed. */
fun List<Alarm>.plan(
    previous: List<Alarm>, armedAt: Long?, at: Long, zone: ZoneId = ZoneId.systemDefault(),
    deadlines: Map<String, Long> = emptyMap(),
): AlarmPlan {
    val since = armedAt?.takeIf { it <= at }?.let { maxOf(it, at - DELIVERY_GRACE) }
    val late = if (since == null) emptyList() else {
        val prior = previous.associateBy { it.id }
        mapNotNull { alarm ->
            val old = prior[alarm.id] ?: return@mapNotNull null
            val first = maxOf(since, deadlines[alarm.id] ?: since)
            if (first > at) return@mapNotNull null
            alarm.retainedTime(old, first, at, zone)?.let { Due(alarm, it) }
        }
    }
    val future = upcoming(at, zone)
    // An edit while Android is late can add a repeat whose time has already passed today.
    // Keep its actual first deadline so subsequent edits and delivery cannot backdate it.
    val pending = (future + late).associate { it.alarm.id to it.at }
    val ready = mapNotNull { alarm ->
        when {
            !alarm.enabled || alarm.id in pending -> alarm
            alarm.kind == AlarmKind.REGULAR -> alarm.copy(enabled = false)
            else -> null
        }
    }
    return AlarmPlan(ready, late.minByOrNull { it.at } ?: future.firstOrNull(), pending)
}

private fun Alarm.retainedTime(previous: Alarm, since: Long, at: Long, zone: ZoneId): Long? {
    val candidate = previous.next(since - 1, zone) ?: return null
    return candidate.takeIf { it <= at && next(since - 1, zone) == it }
}

private fun List<Alarm>.validateEdit(draft: Alarm): Alarm? {
    draft.checked()
    val previous = firstOrNull { it.id == draft.id }
    require(draft.kind != AlarmKind.GOAL || none { it.kind == AlarmKind.GOAL && it.id != draft.id }) {
        "A sleep goal alarm is already set. Check Alarms before starting another."
    }
    require(size < 300 || previous != null) { "Remove an alarm to add another." }
    return previous
}

/** A metadata edit cannot cancel a snooze on an already consumed one-time alarm. */
fun List<Alarm>.withAlarm(
    draft: Alarm, armedAt: Long?, at: Long, zone: ZoneId = ZoneId.systemDefault(),
): List<Alarm> {
    val previous = validateEdit(draft)
    val since = maxOf(armedAt ?: at + 1, at - DELIVERY_GRACE)
    val imminent = previous != null && since <= at && draft.retainedTime(previous, since, at, zone) != null
    val updated = if (imminent) draft else draft.prepared(at, zone)
    val turningOff = previous?.enabled == true && !updated.enabled
    val keep = filterNot { turningOff && it.parent == draft.id }
    return if (previous == null) keep + updated else keep.map { if (it.id == draft.id) updated else it }
}

data class RingRecovery(val ringing: List<Ring>, val timer: Alarm? = null)

/** Only the front alarm's playback time counts. Recover later attempts at their original spacing. */
fun List<Ring>.resumeRings(elapsed: Long, current: Timebase, exact: Boolean = true): RingRecovery {
    val head = firstOrNull() ?: return RingRecovery(emptyList())
    val age = elapsed - head.startElapsed(current)
    val duration = head.due.alarm.ringDuration
    if (age in 0 until duration) return RingRecovery(this)
    val at = current.at(elapsed)
    val waiting = if (age in duration..duration + DELIVERY_GRACE) nextRing(at, current)
        else freshArrivals(elapsed, current)
    if (age < duration) return RingRecovery(waiting)
    val expiry = at - (age - duration)
    val backup = head.due.alarm.backup(expiry) ?: return RingRecovery(waiting)
    val due = requireNotNull(backup.fixed)
    if (due < at - DELIVERY_GRACE) return RingRecovery(waiting)
    if (due > at && exact) return RingRecovery(waiting, backup)
    val start = minOf(due, at)
    return RingRecovery(waiting + Ring(Due(backup.copy(fixed = start), start), at, clock = current))
}

private fun List<Ring>.freshArrivals(elapsed: Long, current: Timebase): List<Ring> {
    val fresh = drop(1).filter { elapsed - it.startElapsed(current) in 0 until it.due.alarm.ringDuration }
    return (take(1) + fresh).nextRing(current.at(elapsed), current)
}
