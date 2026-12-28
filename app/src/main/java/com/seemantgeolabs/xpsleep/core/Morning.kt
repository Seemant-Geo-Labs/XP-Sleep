package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

@Serializable
data class ReportOptions(val durationWeight: Int = 70, val freeDays: Int = 96, val sleepDay: SleepDay = SleepDay()) {
    fun checked() {
        require(durationWeight in 0..100 && freeDays in 0..127)
        sleepDay.checked()
    }
}

/** Changes relative to one main sleep on each of the previous 28 sleep days. */
data class MorningComparison(
    val count: Int,
    val durationMin: Int,
    val bedShiftMin: Int?,
    val wakeShiftMin: Int?,
    val latencyChangeSec: Int?,
    val wakeCountChange: Int?,
    val pulseChange: Int?,
    val signals: List<RelativeReading>,
) {
    companion object {
        private const val MIN_DAYS = 3

        fun of(night: Night, history: List<Night>, sleepDay: SleepDay = SleepDay()): MorningComparison? {
            if (!eligible(night)) return null
            val date = sleepDay.date(night)
            val dates = date.minusDays(28)..date.minusDays(1)
            val baseline = history.filter { sleepDay.date(it) in dates && it.end <= night.start && eligible(it) }
                .groupBy(sleepDay::date).values.map { list -> list.maxBy { it.sleepSec } }
            if (baseline.size < MIN_DAYS) return null
            val difference = night.sleepSec - baseline.map { it.sleepSec }.average()
            return MorningComparison(
                baseline.size, (difference / 60).roundToInt(),
                shift(night.bedMinute, baseline.map { it.bedMinute }),
                shift(night.wakeMinute, baseline.map { it.wakeMinute }),
                compare(night.latencySec, baseline.mapNotNull { it.latencySec }),
                compare(night.awakeCount, baseline.mapNotNull { it.awakeCount }),
                compare(night.avgBpm, baseline.mapNotNull { it.avgBpm }),
                MorningMetric.entries.mapNotNull { metric ->
                    val values = baseline.mapNotNull(metric.read)
                    compare(metric.read(night), values)?.let { RelativeReading(metric, values.size, it) }
                },
            )
        }

        private fun eligible(n: Night) = n.eligible && !n.nap

        private fun shift(current: Int, usual: List<Int>) =
            Trends.clockMean(usual)?.let { (current - it + 720).mod(1440) - 720 }

        private fun compare(current: Int?, values: List<Int>): Int? {
            if (current == null || values.size < MIN_DAYS) return null
            return current - values.average().roundToInt()
        }
    }
}
