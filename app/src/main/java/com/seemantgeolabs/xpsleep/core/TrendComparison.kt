package com.seemantgeolabs.xpsleep.core

import kotlin.math.roundToInt

data class PeriodMean(val count: Int, val value: Double)

/** Keep midnight in the middle of a night schedule, and avoid averaging unrelated shifts. */
internal fun TrendMetric.meanOf(values: List<Double>, minimum: Int): PeriodMean? {
    if (values.size < minimum) return null
    if (!clock) return PeriodMean(values.size, values.average())
    val times = values.map(Double::roundToInt)
    val center = Trends.clockMean(times) ?: return null
    if (times.map { Trends.distance(center, it) }.average() > 180) return null
    return PeriodMean(values.size, center.toDouble())
}

internal fun TrendMetric.difference(first: PeriodMean, second: PeriodMean): Double {
    val delta = first.value - second.value
    return if (clock) (delta + 720).mod(1440.0) - 720 else delta
}

/** The two charts keep their own gaps. Their comparison uses only dates with both readings. */
internal class TrendPair(val first: TrendSeries, val second: TrendSeries) {
    init {
        require(first.data === second.data && first.metric != second.metric)
    }

    private val dates = first.values.indices.filter { first.values[it] != null && second.values[it] != null }
    val count = dates.size
    val primary = pairedMean(first)
    val secondary = pairedMean(second)

    fun earlier(index: Int) = dates.lastOrNull { it < index }
    fun later(index: Int) = dates.firstOrNull { it > index }

    private fun pairedMean(series: TrendSeries) =
        series.metric.meanOf(dates.map { requireNotNull(series.values[it]) }, 2)
}

internal data class TagReading(val metric: TrendMetric, val withTag: PeriodMean, val withoutTag: PeriodMean) {
    val difference = metric.difference(withTag, withoutTag)
}

/** Attribute a tag to the main sleep that carried it. A tag on a nap belongs to that nap alone. */
internal fun Trends.tagReadings(tag: String): List<TagReading> {
    val (with, without) = logged.filter { it.main != null }.partition { day ->
        requireNotNull(day.main).tags.any { it.lowercase() == tag.lowercase() }
    }
    return TrendMetric.entries.mapNotNull { metric ->
        val marked = metric.nightMean(with) ?: return@mapNotNull null
        val rest = metric.nightMean(without) ?: return@mapNotNull null
        TagReading(metric, marked, rest)
    }
}

internal fun TrendMetric.nightMean(days: List<DayTotal>): PeriodMean? {
    val values = if (this == TrendMetric.SLEEP) days.map { requireNotNull(it.main).sleepSec / 60.0 }
        else days.mapNotNull(::reading)
    return meanOf(values, 2)
}
