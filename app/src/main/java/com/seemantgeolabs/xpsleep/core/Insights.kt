package com.seemantgeolabs.xpsleep.core

import java.time.DayOfWeek
import kotlin.math.abs
import kotlin.math.roundToInt

data class TagComparison(
    val tag: String,
    val count: Int,
    val differenceMin: Int,
    val differenceRating: Double?,
)

private class TagTotals(private val tag: String) {
    private var count = 0
    private var total = 0L
    private var ratings = 0
    private var points = 0.0

    fun add(n: Night) {
        count++
        total += n.sleepSec
        n.morningRating?.let { rating ->
            ratings++
            points += rating
        }
    }

    fun compare(all: TagTotals): TagComparison? {
        val others = all.count - count
        if (count < 2 || others < 2) return null
        val delta = total.toDouble() / count - (all.total - total).toDouble() / others
        val rest = all.ratings - ratings
        val rating = if (ratings < 2 || rest < 2) null else points / ratings - (all.points - points) / rest
        return TagComparison(tag, count, (delta / 60).roundToInt(), rating)
    }
}

/** One pass over the journal, including on an import with many distinct tags. */
internal fun compareTags(nights: List<Night>): List<TagComparison> {
    val groups = linkedMapOf<String, TagTotals>()
    val all = TagTotals("")
    nights.forEach { n ->
        all.add(n)
        for (tag in n.tags.distinctBy(String::lowercase)) {
            groups.getOrPut(tag.lowercase()) { TagTotals(tag) }.add(n)
        }
    }
    return groups.values.mapNotNull { it.compare(all) }.sortedByDescending { abs(it.differenceMin) }
}

data class WeekdayTotal(val day: DayOfWeek, val count: Int, val minutes: Int)

internal fun groupWeekdays(logged: List<DayTotal>): List<WeekdayTotal> =
    logged.groupBy { it.date.dayOfWeek }.toSortedMap().map { (day, totals) ->
        WeekdayTotal(day, totals.size, totals.map { it.minutes }.average().roundToInt())
    }

/** Describes the observed schedule. Missing dates never count as inconsistent days. */
class Rhythm(mains: List<Night>, val freeDays: Int = 96, sleepDay: SleepDay = SleepDay()) {
    private val adjacent = mains.zipWithNext().filter { (left, right) -> sleepDay.date(left).plusDays(1) == sleepDay.date(right) }
    val pairs = adjacent.size
    val consistent = adjacent.count { (a, b) -> a.similarTiming(b) }
    private val groups = mains.partition { freeDays and (1 shl sleepDay.date(it).dayOfWeek.ordinal) != 0 }
    private val free = groups.first
    private val work = groups.second
    val freeMidpoint = middle(free)
    val workMidpoint = middle(work)
    val midpointDistance get() = if (freeMidpoint != null && workMidpoint != null)
        Trends.distance(freeMidpoint, workMidpoint) else null
    // Weight catch-up sleep by the number of scheduled workdays each week.
    val correctedMidpoint: Int? = when {
        work.size < 3 || free.size < 2 || freeMidpoint == null || workMidpoint == null -> null
        else -> {
            val extra = (free.map { it.sleepSec }.average() - work.map { it.sleepSec }.average()).coerceAtLeast(0.0)
            val workdays = 7 - freeDays.countOneBits()
            (freeMidpoint - (extra * workdays / 7 / 120).roundToInt()).mod(1440)
        }
    }

    private fun middle(entries: List<Night>) = Trends.clockMean(entries.map { it.midMinute })
}

val Night.bedMinute get() = start.local(zoneId).toLocalTime().minutes()
val Night.wakeMinute get() = end.local(zoneId).toLocalTime().minutes()
val Night.midMinute get() = ((start + end) / 2).local(zoneId).toLocalTime().minutes()

internal fun Night.similarTiming(other: Night) =
    Trends.distance(bedMinute, other.bedMinute) <= 30 && Trends.distance(wakeMinute, other.wakeMinute) <= 30

/** A daily duration includes naps. Other series use the longest night on each sleep day. */
enum class TrendMetric(
    val label: String,
    val unit: String = "",
    val clock: Boolean = false,
    val seconds: Boolean = false,
    private val read: (DayTotal) -> Number?,
) {
    SLEEP("Sleep duration", read = { day -> day.minutes.takeIf { day.nights.isNotEmpty() } }),
    BED("Bedtime", clock = true, read = { it.main?.bedMinute }),
    WAKE("Wake time", clock = true, read = { it.main?.wakeMinute }),
    SCORE("Sleep score", " / 100", read = { it.main?.score(it.durationWeight) }),
    RATING("Morning rating", " / 5", read = { it.main?.morningRating }),
    EFFICIENCY("Efficiency", "%", read = { it.main?.efficiency }),
    SETTLE("Time to settle", seconds = true, read = { it.main?.latencySec }),
    AWAKENINGS("Awakenings", read = { it.main?.awakeCount }),
    SNORING("Likely snoring", seconds = true, read = { it.main?.snoreSec }),
    PULSE("Heart rate", " bpm", read = { it.main?.avgBpm }),
    OXYGEN("Oxygen", "%", read = { it.main?.avgOxygen }),
    BREATHS("Breath estimate", " / min", read = { it.main?.avgBreaths }),
    SOUND("Sound level", " dBFS", read = { it.main?.noiseDb }),
    HRV("Heart rate variability", " ms", read = { it.main?.avgRmssd }),
    LIGHT("Room light", " lx", read = { it.main?.avgLux }),
    EARLY("Smart wake-up lead", seconds = true, read = { it.main?.wakeHistory?.firstEarlySec }),
    SNOOZES("Snoozes", read = { it.main?.wakeHistory?.snoozes }),
    REQUESTED("Snooze time requested", seconds = true, read = { it.main?.wakeHistory?.requestedMin?.times(60) }),
    HRV_CHANGE("Quiet HRV change", " ms", read = { it.main?.quietHrv?.changeMs }),
    HRV_LAST("Late quiet HRV", " ms", read = { it.main?.quietHrv?.lastMs }),
    MIDPOINT("Midpoint of rest", clock = true, read = { it.main?.midMinute }),
    ONSET("Estimated sleep onset", clock = true, read = { it.main?.onsetMinute }),
    IN_BED("Time in bed", seconds = true, read = { it.main?.totalSec }),
    AWAKE("Awake and settling", seconds = true, read = { it.main?.run { totalSec - sleepSec - unknownSec } }),
    OVERLAP("In-bed overlap", "%", read = { it.timing?.overlap }),
    SHIFT("Timing change", seconds = true, read = { it.timing?.shiftSeconds });

    fun reading(day: DayTotal) = read(day)?.toDouble()
}

private val Night.onsetMinute get() = latencySec?.let { (start + it * 1000L).local(zoneId).toLocalTime().minutes() }

class TrendSeries(val data: Trends, val metric: TrendMetric) {
    val values = data.calendar.map(metric::reading)
    private val available = values.filterNotNull()
    val average = metric.meanOf(available, 1)?.value
    val latest = values.indexOfLast { it != null }.coerceAtLeast(0)
    private val center = average ?: available.firstOrNull() ?: 0.0
    private fun position(value: Double) =
        if (metric.clock) (value - center + 720.0).mod(1440.0) - 720.0 else value
    private val positions = available.map(::position)
    private val minimum = positions.minOrNull() ?: 0.0
    private val maximum = positions.maxOrNull() ?: 0.0
    private val margin = ((maximum - minimum) * 0.1).coerceAtLeast(1.0)
    private val lower = if (metric == TrendMetric.SLEEP) 0.0 else minimum - margin
    private val upper = if (metric == TrendMetric.SLEEP) maxOf(data.goal + 60.0, maximum) else maximum + margin
    val reference = if (metric == TrendMetric.SLEEP) data.goal.toDouble() else average

    fun scale(value: Double) = ((position(value) - lower) / (upper - lower)).coerceIn(0.0, 1.0).toFloat()

    /** Leave a break where the vertical clock axis wraps. */
    internal fun connected(left: Double, right: Double) = !metric.clock || abs(position(left) - position(right)) < 720
}

/** A trailing calendar window never reaches outside the selected dates or fills a missing day. */
internal class MovingAverage(series: TrendSeries, val days: Int) {
    init {
        require((days == 7 || days == 30) && days <= series.values.size)
    }

    val minimum = (days + 1) / 2
    val points = series.values.mapIndexed { index, value ->
        val start = index + 1 - days
        if (value == null || start < 0) null
        else series.metric.meanOf(series.values.subList(start, index + 1).filterNotNull(), minimum)
    }
}

/** Consecutive recorded days meeting the sleep goal, within the selected period. */
fun List<DayTotal>.longestRun(goal: Int) = bestStreak({ it.minutes >= goal })?.length ?: 0
