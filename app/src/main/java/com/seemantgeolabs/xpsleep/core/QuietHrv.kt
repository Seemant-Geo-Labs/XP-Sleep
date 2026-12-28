package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

private const val WINDOW_SECONDS = 300
private const val WINDOW_MS = WINDOW_SECONDS * 1000L

/** Means of short RMSSD readings in two quiet five-minute windows. */
@Serializable
data class QuietHrv(val firstAt: Long, val firstMs: Int, val lastEnd: Long, val lastMs: Int) {
    val changeMs get() = lastMs - firstMs
    val lastAt get() = lastEnd - WINDOW_MS

    fun checkBounds(start: Long, end: Long) {
        val bounds = WindowBounds(start, end)
        require(firstAt in bounds.first && lastEnd in bounds.last)
        require(firstMs in 0..5000 && lastMs in 0..5000)
    }
}

private class WindowBounds(start: Long, end: Long) {
    private val middle = start + (end - start) / 2000 * 1000
    val first = start..middle - WINDOW_MS
    val last = middle + WINDOW_MS..end
}

private data class Reading(val boundary: Long, val value: Int)

private fun Sample.quietReading(): Int? {
    if (seconds !in 1..60 || !quiet) return null
    if (SignalMetric.HEART in sparse) return null
    if (estimatedPhase != null && estimatedPhase != Phase.QUIET && estimatedPhase != Phase.STILL) return null
    return rmssd
}

/** A pause, a missing value, a movement or a timestamp gap breaks the window. */
private fun List<Sample>.window(allowed: LongRange, reverse: Boolean): Reading? {
    var seconds = 0
    var total = 0L
    var boundary = 0L
    var expected = 0L
    for (s in this) {
        val value = s.quietReading()
        val end = s.at + s.seconds * 1000L
        val edge = if (reverse) end else s.at
        if (value == null || edge != expected) {
            seconds = 0
            total = 0
        }
        if (value == null) continue
        if (seconds == 0) {
            if (edge !in allowed) continue
            boundary = edge
        }
        val used = minOf(s.seconds, WINDOW_SECONDS - seconds)
        total += value.toLong() * used
        seconds += used
        if (seconds == WINDOW_SECONDS) return Reading(boundary, (total.toDouble() / seconds).roundToInt())
        expected = if (reverse) s.at else end
    }
    return null
}

fun List<Sample>.quietHrv(start: Long, end: Long): QuietHrv? {
    if (end - start < 2 * WINDOW_MS) return null
    val bounds = WindowBounds(start, end)
    val first = window(bounds.first, false) ?: return null
    val last = asReversed().window(bounds.last, true) ?: return null
    return QuietHrv(first.boundary, first.value, last.boundary, last.value)
}
