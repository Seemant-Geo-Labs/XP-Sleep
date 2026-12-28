package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import kotlin.math.abs

internal enum class RatingAxis(val label: String) {
    BED("Bedtime"), LENGTH("Sleep length"), WAKE("Wake time");

    fun minutes(night: Night): Double = when (this) {
        BED -> night.bedMinute.toDouble()
        LENGTH -> night.sleepSec / 60.0
        WAKE -> night.wakeMinute.toDouble()
    }
}

internal enum class RatingGroup(val label: String) {
    ALL("All days"), WORK("Workdays"), FREE("Free days");

    fun includes(day: LocalDate, freeDays: Int): Boolean {
        val free = freeDays and (1 shl day.dayOfWeek.ordinal) != 0
        return this == ALL || (this == FREE) == free
    }
}

internal data class RatingPoint(val id: String, val date: LocalDate, val minutes: Double, val rating: Double)

internal enum class RatingIssue { TOO_FEW, SCATTERED, LITTLE_VARIATION, UNSTEADY }

/** Fit the recorded ratings only. The UI draws this line within the observed range. */
internal class RatingLine(points: List<RatingPoint>) {
    private val x = points.map { it.minutes }.average()
    private val y = points.map { it.rating }.average()
    private val xy = points.sumOf(::product)
    private val xx = points.sumOf { (it.minutes - x) * (it.minutes - x) }
    val starsPerHour = 60 * xy / xx

    fun at(minutes: Double) = y + (minutes - x) * starsPerHour / 60

    private fun product(point: RatingPoint) = (point.minutes - x) * (point.rating - y)

    /** Removing any one night must leave the slope pointing the same way. */
    val stable = abs(xy) > 1e-8 && points.all { point ->
        val without = xy - product(point) * points.size / (points.size - 1)
        abs(without) > 1e-8 && (without > 0) == (xy > 0)
    }
}

/** Retain calendar order for stepping through nights. Put the clock seam in the longest empty interval. */
private fun List<RatingPoint>.onClock(): List<RatingPoint> {
    if (isEmpty()) return this
    val sorted = map { it.minutes }.sorted()
    var previous = sorted.last() - 1440
    var gap = -1.0
    var origin = 0.0
    for (minute in sorted) {
        if (minute - previous > gap) {
            origin = minute
            gap = minute - previous
        }
        previous = minute
    }
    return map { if (it.minutes < origin) it.copy(minutes = it.minutes + 1440) else it }
}

internal class RatingPattern(data: Trends, val axis: RatingAxis, group: RatingGroup) {
    companion object {
        const val MIN_NIGHTS = 7
    }

    val points = data.logged.mapNotNull { day ->
        val main = day.main ?: return@mapNotNull null
        val rating = main.morningRating ?: return@mapNotNull null
        if (!group.includes(day.date, data.rhythm.freeDays)) return@mapNotNull null
        RatingPoint(main.id, day.date, axis.minutes(main), rating)
    }.let { if (axis == RatingAxis.LENGTH) it else it.onClock() }

    private val times = points.map { it.minutes }.sorted()
    val left = times.firstOrNull() ?: 0.0
    val right = times.lastOrNull() ?: 0.0
    private val span = right - left

    fun fraction(point: RatingPoint) = if (span == 0.0) 0.5f else ((point.minutes - left) / span).toFloat()

    private val limitation = when {
        times.size < MIN_NIGHTS -> RatingIssue.TOO_FEW
        axis != RatingAxis.LENGTH && span >= 720 -> RatingIssue.SCATTERED
        span < 60 || times[times.lastIndex - 1] - times[1] < 30 -> RatingIssue.LITTLE_VARIATION
        else -> null
    }
    val line = if (limitation == null) RatingLine(points).takeIf { it.stable } else null
    val issue = limitation ?: RatingIssue.UNSTEADY.takeIf { line == null }
}
