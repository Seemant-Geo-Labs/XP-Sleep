package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import kotlin.math.abs

data class WeeklyChange(val metric: TrendMetric, val recent: PeriodMean, val previous: PeriodMean) {
    val difference = metric.difference(recent, previous)
}

enum class WeeklyFocus {
    GAPS, SHORTER, LONGER, LATER_BEDTIME, EARLIER_MORNING, SETTLING, SNOOZES, RATING, ROUTINE
}

/**
 * Compare disjoint calendar periods ending on the selected sleep day. A nap by itself
 * is too little evidence for a change in daily sleep. A nap alongside a main sleep counts.
 */
class WeeklyReview(index: JournalDays, val until: LocalDate, options: ReportOptions, tag: String? = null) {
    companion object {
        const val RECENT_MIN = 3
        const val PREVIOUS_MIN = 7
    }
    val start = until.minusDays(6)
    val earlierStart = start.minusDays(60)
    val earlierEnd = start.minusDays(1)

    private val recent: List<DayTotal>
    private val previous: List<DayTotal>
    val recentDays get() = recent.size
    val previousDays get() = previous.size
    val changes: Map<TrendMetric, WeeklyChange>
    val focus: WeeklyFocus?

    init {
        require(index.sleepDay == options.sleepDay)
        options.checked()
        fun period(first: LocalDate, count: Int) = List(count) {
            index.day(first.plusDays(it.toLong()), options.durationWeight, tag)
        }.withTiming().filter { it.main != null }
        recent = period(start, 7)
        previous = period(earlierStart, 60)
        changes = TrendMetric.entries.mapNotNull(::compare).associateBy { it.metric }
        focus = changes[TrendMetric.SLEEP]?.let { chooseFocus(it.difference) }
    }

    private fun compare(metric: TrendMetric): WeeklyChange? {
        val now = metric.meanOf(recent.mapNotNull(metric::reading), RECENT_MIN) ?: return null
        val then = metric.meanOf(previous.mapNotNull(metric::reading), PREVIOUS_MIN) ?: return null
        return WeeklyChange(metric, now, then)
    }

    private fun List<DayTotal>.missingMinutes() =
        map { day -> day.nights.sumOf { it.unknownSec } }.average() / 60

    /** Thresholds only choose an observation to highlight. All supported averages remain available. */
    private fun chooseFocus(minutes: Double): WeeklyFocus {
        fun change(metric: TrendMetric) = changes[metric]?.difference ?: 0.0
        return when {
            maxOf(recent.missingMinutes(), previous.missingMinutes()) >= 15 -> WeeklyFocus.GAPS
            minutes <= -30 && change(TrendMetric.BED) >= 30 -> WeeklyFocus.LATER_BEDTIME
            minutes <= -30 && change(TrendMetric.WAKE) <= -30 -> WeeklyFocus.EARLIER_MORNING
            change(TrendMetric.SETTLE) >= 15 * 60 -> WeeklyFocus.SETTLING
            change(TrendMetric.REQUESTED) >= 5 * 60 -> WeeklyFocus.SNOOZES
            minutes <= -30 -> WeeklyFocus.SHORTER
            minutes >= 30 -> WeeklyFocus.LONGER
            abs(change(TrendMetric.RATING)) >= 0.5 -> WeeklyFocus.RATING
            else -> WeeklyFocus.ROUTINE
        }
    }
}
