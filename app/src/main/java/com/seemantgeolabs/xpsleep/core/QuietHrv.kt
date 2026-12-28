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
        val middle = midpoint(start, end)
        require(firstAt in start..middle - WINDOW_MS && lastEnd in middle + WINDOW_MS..end)
        require(firstMs in 0..5000 && lastMs in 0..5000)
    }
}

private fun midpoint(start: Long, end: Long) = start + (end - start) / 2000 * 1000

private data class Reading(val boundary: Long, val value: Int)

private fun Sample.quietReading(): Int? {
    if (seconds !in 1..60 || phase != Phase.QUIET && phase != Phase.STILL) return null
    if (SignalMetric.HEART in sparse) return null
    if (estimatedPhase != null && estimatedPhase != Phase.QUIET && estimatedPhase != Phase.STILL) return null
    return rmssd
}

/** A pause, a missing value, a movement or a timestamp gap breaks the window. */
private fun List<Sample>.window(reverse: Boolean): Reading? {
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
        if (seconds == 0) boundary = edge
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
    val middle = midpoint(start, end)
    val first = window(false) ?: return null
    if (first.boundary + WINDOW_MS > middle) return null
    val last = asReversed().window(true) ?: return null
    if (last.boundary > end || last.boundary - WINDOW_MS < middle) return null
    return QuietHrv(first.boundary, first.value, last.boundary, last.value)
}
