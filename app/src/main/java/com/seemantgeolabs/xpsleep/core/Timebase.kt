package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * The wall clock can jump while Android's elapsed clock keeps advancing, including
 * in deep sleep. Only compare elapsed times from the same boot.
 */
@Serializable
data class Timebase(val boot: Int, val origin: Long) {
    fun at(elapsed: Long): Long = origin + elapsed

    fun changeSince(before: Timebase?): Long {
        if (boot < 0 || before == null || boot != before.boot) return 0
        return (origin - before.origin).takeIf { abs(it) >= CLOCK_TOLERANCE } ?: 0
    }

    fun resume(previous: Timebase?, elapsed: Long, lastReading: Long): Timebase {
        val base = if (boot >= 0 && previous?.boot == boot) previous else this
        return if (base.at(elapsed) >= lastReading) base else copy(origin = lastReading - elapsed)
    }
}

private const val CLOCK_TOLERANCE = 5000L

/** The journal retains the clock and time zone from the start of the recording. */
fun Running.clockChange(at: Long, wall: Long): Long? {
    val shift = wall - at
    // Let a corrected clock return to zero without toggling on small timing jitter.
    if (clockShift != 0L && abs(shift) < 1000) return 0L
    if (abs(shift - clockShift) < CLOCK_TOLERANCE) return null
    return if (abs(shift) < CLOCK_TOLERANCE) 0L else shift
}

fun Running.stopAt(requested: Long, lastReading: Long): Long {
    val limit = prefs.endRule.deadline(this) ?: start + MAX_NIGHT
    return maxOf(requested, lastReading).coerceIn(start + 1000, limit)
}

/** Only countdowns move with a change to the system clock. Calendar alarms keep local time. */
fun Alarm.shiftTimer(delta: Long): Alarm {
    if (fixed == null || delta == 0L) return this
    fun shift(at: Long) = (at + delta).coerceIn(1, LAST_START)
    val cutoff = if (countdownDeadline) stopSnoozeAt?.let(::shift) else stopSnoozeAt
    return copy(fixed = shift(fixed), stopSnoozeAt = cutoff)
}

/** Keep the unique occurrence and original deadline when rebasing a playing alarm. */
@Serializable
data class Ring(
    val due: Due,
    val started: Long,
    val smart: Boolean = false,
    val clock: Timebase? = null,
    val occurrence: String = newId(),
) {
    fun startElapsed(current: Timebase): Long {
        val base = if (current.boot >= 0 && current.boot == clock?.boot) clock else current
        return started - base.origin
    }

    fun deadlineAt(current: Timebase): Due {
        val alarm = due.alarm.shiftTimer(current.changeSince(clock))
        return if (alarm === due.alarm) due else Due(alarm, requireNotNull(alarm.fixed))
    }
}

/** An alarm queued behind another one gets its full ringing period when it reaches the front. */
fun List<Ring>.nextRing(at: Long, current: Timebase) = drop(1).mapIndexed { index, ring ->
    if (index == 0) ring.copy(due = ring.deadlineAt(current), started = at, clock = current) else ring
}

/** A real alarm takes the place of a test, including a test already playing. */
fun List<Ring>.enqueue(arrivals: List<Ring>): List<Ring> {
    val combined = this + arrivals
    val real = combined.filterNot { it.due.alarm.kind == AlarmKind.TEST }
    return real.ifEmpty { combined }
}
