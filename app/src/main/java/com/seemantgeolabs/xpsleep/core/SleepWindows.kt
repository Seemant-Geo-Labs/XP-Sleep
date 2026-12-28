package com.seemantgeolabs.xpsleep.core

import java.time.Instant
import kotlin.math.roundToInt

/** A half-open interval on a local 24-hour clock, in milliseconds from the chart's origin. */
data class ClockSpan(val from: Long, val until: Long) {
    val length get() = until - from

    fun common(other: ClockSpan) = (minOf(until, other.until) - maxOf(from, other.from)).coerceAtLeast(0)
}

/** Split at offset changes. Spring gaps stay empty and a repeated autumn hour counts just once. */
fun Night.clockSpans(origin: Int = 720): List<ClockSpan> {
    require(origin in 0..1439)
    val rules = zoneId.rules
    var at = start
    val intervals = mutableListOf<ClockSpan>()
    while (at < end) {
        val here = Instant.ofEpochMilli(at)
        val change = rules.nextTransition(here)?.instant?.toEpochMilli()
        val stop = minOf(end, change ?: end)
        val offset = rules.getOffset(here).totalSeconds * 1000L
        val from = (at + offset - origin * MINUTE).mod(DAY)
        val to = from + (stop - at)
        intervals += ClockSpan(from, minOf(to, DAY))
        if (to > DAY) intervals += ClockSpan(0, minOf(to - DAY, DAY))
        at = stop
    }
    return intervals.merged()
}

private fun List<ClockSpan>.merged(): List<ClockSpan> {
    val result = mutableListOf<ClockSpan>()
    for (span in sortedBy { it.from }) {
        val previous = result.lastOrNull()
        if (previous == null || span.from > previous.until) result += span
        else result[result.lastIndex] = previous.copy(until = maxOf(previous.until, span.until))
    }
    return result
}

/** Compare recorded time in bed only. No wake state is inferred outside a recording. */
class TimingComparison(previous: Night, current: Night) {
    private val first = previous.clockSpans()
    private val last = current.clockSpans()
    private val common = first.sumOf { a -> last.sumOf { b -> a.common(b) } }
    private val union = first.sumOf { it.length } + last.sumOf { it.length } - common
    val overlap = (100.0 * common / union).roundToInt()
    val bedtime = Trends.distance(previous.bedMinute, current.bedMinute)
    val wake = Trends.distance(previous.wakeMinute, current.wakeMinute)
    val shiftSeconds = (bedtime + wake) * 30
}

/** Filtering, overlaps, naps alone and missing wake dates all break a run of consecutive nights. */
internal fun List<DayTotal>.withTiming(): List<DayTotal> = mapIndexed { index, day ->
    val left = getOrNull(index - 1)
    val before = left?.main
    val current = day.main
    if (before == null || current == null || left.date.plusDays(1) != day.date) day
    else day.copy(timing = TimingComparison(before, current))
}
