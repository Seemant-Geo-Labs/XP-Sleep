package com.seemantgeolabs.xpsleep.alarms

import com.seemantgeolabs.xpsleep.core.*
import java.time.ZoneId

/**
 * An early wake-up is tentative until Android accepts foreground playback. Keep the
 * proposal in memory: if the process dies the scheduled alarm still belongs to Android.
 * AlarmClock serializes these calls with edits, delivery and dismissal.
 */
internal class EarlyWake {
    private var pending: Ring? = null

    fun request(book: ClockState, at: Long, base: Timebase, start: (String) -> Boolean): Boolean {
        val due = book.planned ?: return false
        if (book.waking || at !in due.at - due.alarm.smartMin * MINUTE until due.at) return false
        if (pending?.fresh(at, base) == true) return false
        val proposed = Ring(due, at, smart = true, clock = base)
        pending = proposed
        if (start(proposed.occurrence)) return true
        pending = null
        return false
    }

    fun scheduleChanged(next: Due?) {
        if (pending?.due != next) cancel()
    }

    fun cancel() { pending = null }

    /** A delayed service intent cannot ring after an edit, removal, clock change or normal delivery. */
    fun take(
        occurrence: String, book: ClockState, at: Long, base: Timebase, zone: ZoneId = ZoneId.systemDefault(),
    ): Ring? {
        val proposed = pending?.takeIf { it.occurrence == occurrence } ?: return null
        pending = null
        val due = proposed.due
        if (book.waking || due != book.planned || !proposed.fresh(at, base)) return null
        if (due.alarm.next(at, zone) != due.at) return null
        return proposed.copy(started = at, clock = base)
    }

    private fun Ring.fresh(at: Long, base: Timebase) =
        at - base.origin - startElapsed(base) in 0..5000 && base.changeSince(clock) == 0L
}
