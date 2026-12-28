package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.*

internal fun movementScale(sensitivity: Int) = 0.55 + sensitivity * 0.009

/**
 * Conservative activity estimates. A quiet run needs corroboration from adjacent
 * epochs. A missed measurement cannot extend that run or trigger an early alarm.
 */
object Analysis {
    fun classify(
        raw: Sample, history: List<Sample>, prefs: Preferences, marker: AwakeCause? = null,
    ): Sample {
        if (marker != null) return raw.copy(phase = Phase.AWAKE, awakeCause = marker)
        if (raw.activity == null && raw.activityPulse == null) return raw.copy(phase = Phase.UNKNOWN)
        val previous = contiguous(history.takeLast(12), raw.at)
        val scale = movementScale(prefs.sensitivity)
        val evidence = AwakeDetection(prefs.awake, raw, previous, scale)
        val cause = evidence.cause()
        val phase = when {
            cause != null -> Phase.AWAKE
            evidence.restless -> Phase.MOVING
            (raw.activity ?: 100) * scale < 6 && still(previous) -> Phase.STILL
            else -> Phase.QUIET
        }
        return raw.copy(phase = phase, awakeCause = cause)
    }

    private fun still(previous: List<Sample>) =
        previous.takeLastWhile { it.quiet && (it.activity ?: 100) < 10 }.sumOf { it.seconds } >= 180

    fun smartWake(due: Due, at: Long, history: List<Sample>, goalMin: Int = 480): Boolean {
        if (due.alarm.smartMin == 0 || at !in (due.at - due.alarm.smartMin * MINUTE) until due.at) return false
        val options = due.alarm.options
        if (options.goalFirst && estimatedSeconds(history) < (options.durationMin.takeIf { it > 0 } ?: goalMin) * 60) {
            return false
        }
        return renewedActivity(contiguous(history.takeLast(16), at))
    }

    /** One awake interval or a full minute of repeated movement must follow two continuous quiet minutes. */
    private fun renewedActivity(recent: List<Sample>): Boolean {
        val last = recent.lastOrNull() ?: return false
        if (last.quiet) return false
        if (last.phase == Phase.MOVING) {
            val movement = recent.takeLastWhile { it.phase == Phase.MOVING }
            if (movement.size < 2 || movement.sumOf { it.seconds } < 60) return false
        }
        val before = recent.dropLastWhile { !it.quiet }
        return before.takeLastWhile { it.quiet }.sumOf { it.seconds } >= 120
    }

    internal fun contiguous(samples: List<Sample>, at: Long): List<Sample> {
        var edge = at
        return samples.takeLastWhile { sample ->
            val gap = edge - (sample.at + sample.seconds * 1000L)
            val usable = sample.measured && sample.at >= at - 8 * MINUTE && gap in 0..5000
            edge = sample.at
            usable
        }
    }

    internal fun quietPeriod(samples: List<Sample>, at: Long) = contiguous(samples.takeLast(16), at)
        .takeLastWhile { it.quiet }

    fun estimatedSeconds(samples: List<Sample>) = NightReview(samples).sleepSec

    fun finish(run: Running, end: Long, input: List<Sample>, markers: List<Event>): Session {
        val stop = end.coerceIn(run.start + 1000, run.start + MAX_NIGHT)
        val events = run.finishedMarkers(stop, markers)
        if (run.prefs.timerOnly) return run.timerResult(stop, events)
        val samples = input.filterTo(mutableListOf()) { it.at >= run.start && it.at + it.seconds * 1000 <= stop + 999 }
        samples += run.pendingPause(stop, samples, markers)
        val total = ((stop - run.start) / 1000).toInt()
        val known = samples.filter { it.phase != Phase.UNKNOWN }.sumOf { it.seconds }.coerceAtMost(total)
        val review = NightReview(samples)
        val latency = review.onset?.let { ((it - run.start) / 1000).toInt() }
        val night = Night(
            id = run.id, start = run.start, end = stop, zone = run.zone, source = Source.TRACKED,
            nap = run.napMin > 0, goalMin = if (run.napMin > 0) run.napMin else run.prefs.goalMin,
            sleepSec = review.sleepSec.coerceAtMost(known), unknownSec = total - known, latencySec = latency,
            awakeCount = review.awakenings.takeIf { samples.any { sample -> sample.measured } },
            snoreSec = samples.sumOf { it.snoreSec }.coerceAtMost(total).takeIf { samples.any { it.snoreMeasured } },
            noiseDb = samples.mapNotNull { it.db }.mean(),
            avgBpm = samples.mapNotNull { it.bpm }.mean(), avgOxygen = samples.mapNotNull { it.oxygen }.mean(),
            avgBreaths = samples.mapNotNull { it.breaths }.mean(), clipCount = events.count { it.clip != null },
            avgRmssd = samples.mapNotNull { it.rmssd }.mean(), avgLux = samples.mapNotNull { it.lux }.mean(),
            starredCount = events.count { it.starred },
            wakeHistory = events.wakeHistory(),
            quietHrv = samples.quietHrv(run.start, stop),
            tags = run.finalTags(samples, events),
        )
        return Session(night, samples, events, run.prefs.requestedSignals()).checked()
    }

    /** Clip a recorded interval without shifting observations to a different time. */
    fun trim(session: Session, start: Long, end: Long): Session {
        val n = session.night
        require(start >= n.start && end <= n.end && end - start >= 1000)
        if (start == n.start && end == n.end) return session
        val clipped = session.samples.mapNotNull { sample ->
            val left = max(start, sample.at)
            val right = min(end, sample.at + sample.seconds * 1000)
            val length = ((right - left) / 1000).toInt()
            if (length < 1) null else sample.copy(
                at = left, seconds = length,
                snoreSec = (sample.snoreSec * length.toDouble() / sample.seconds).roundToInt(),
            )
        }
        val events = session.events.filter { it.at in start..end }
        return Timeline.recalculate(session.copy(night = n.copy(start = start, end = end), samples = clipped, events = events))
    }
}

data class DayTotal(
    val date: LocalDate, val minutes: Int, val naps: Int, val nights: List<Night>, val durationWeight: Int,
    val timing: TimingComparison? = null,
) {
    val main = nights.filterNot { it.nap }.maxByOrNull { it.sleepSec }
}

class Trends(index: JournalDays, val goal: Int, val days: Int, val until: LocalDate,
             options: ReportOptions, val tag: String? = null) {
    constructor(input: List<Night>, goal: Int, days: Int, until: LocalDate? = null,
                options: ReportOptions = ReportOptions()) :
        this(JournalDays(input, options.sleepDay), goal, days, until ?: options.sleepDay.dateAt(now()), options)
    init {
        require(days in 1..366 && goal in 1..1440)
        options.checked()
        require(index.sleepDay == options.sleepDay)
    }
    val start: LocalDate = until.minusDays(days - 1L)
    val sleepDay = index.sleepDay
    private val dates = List(days) { start.plusDays(it.toLong()) }
    val overlapDates = dates.filterTo(mutableSetOf()) { index.hasOverlap(it) && index.matches(it, tag) }
    val calendar = dates.map { index.day(it, options.durationWeight, tag) }.withTiming()
    val logged = calendar.filter { it.nights.isNotEmpty() }
    /** Use the same main recording as the daily chart, weekly review and printable diary. */
    val nights = logged.mapNotNull { it.main }
    val average = logged.map { it.minutes }.mean()
    val debt = logged.sumOf { (goal - it.minutes).coerceAtLeast(0) }
    val surplus = logged.sumOf { (it.minutes - goal).coerceAtLeast(0) }
    val met = logged.count { it.minutes >= goal }
    val score = nights.mapNotNull { it.score(options.durationWeight) }.mean()
    val efficiency = nights.mapNotNull { it.efficiency }.mean()
    val snoreSec = nights.mapNotNull { it.snoreSec }.mean()
    val pulse = nights.mapNotNull { it.avgBpm }.mean()
    val rating = nights.mapNotNull { it.morningRating }.takeIf { it.isNotEmpty() }?.average()
    private val starts = nights.map { it.bedMinute }
    val bedtime = clockMean(starts)
    val wake = clockMean(nights.map { it.wakeMinute })
    val variationMin = clockVariation(starts, bedtime)
    val midpoint = clockMean(nights.map { it.midMinute })
    val rhythm = Rhythm(nights, options.freeDays, options.sleepDay)
    val jetLag = rhythm.midpointDistance
    val tags by lazy { compareTags(nights) }
    val weekdays by lazy { groupWeekdays(logged) }

    companion object {
        fun distance(a: Int, b: Int) = min(abs(a - b), 1440 - abs(a - b))

        private fun clockVariation(times: List<Int>, center: Int?): Int? {
            if (times.size < 2 || center == null) return null
            val sum = times.sumOf { distance(it, center).toDouble().pow(2) }
            return sqrt(sum / times.size).roundToInt()
        }

        /** Omit a typical time when the mean clock distance from it exceeds three hours. */
        fun clockMean(times: List<Int>): Int? {
            if (times.isEmpty()) return null
            val x = times.sumOf { cos(it * PI / 720) }
            val y = times.sumOf { sin(it * PI / 720) }
            if (hypot(x, y) < 1e-6) return null
            val center = (atan2(y, x) * 720 / PI).roundToInt().mod(1440)
            return center.takeIf { times.sumOf { time -> distance(time, center).toLong() } <= 180L * times.size }
        }

        fun travelShift(destination: ZoneId, at: Long, local: ZoneId = ZoneId.systemDefault()): Int {
            val diff = at.local(destination).offset.totalSeconds - at.local(local).offset.totalSeconds
            return (diff / 60 + 720).mod(1440) - 720
        }
    }
}
