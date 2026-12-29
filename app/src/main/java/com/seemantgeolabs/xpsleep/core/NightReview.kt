package com.seemantgeolabs.xpsleep.core

import kotlin.math.roundToInt

/** Older trackers treated a pause as enough evidence to report zero awakenings. */
internal val Night.needsEvidenceCheck get() =
    source == Source.TRACKED && sleepSec == 0 && awakeCount == 0

/** Summary-only imports have no timeline to contradict the saved estimate. */
internal fun Session.withRestEvidence(): Session {
    if (!night.needsEvidenceCheck || samples.isEmpty() || samples.any { it.measured }) return this
    return copy(night = night.copy(awakeCount = null))
}

/** Round the total once. Assign rounding to the second contribution so the displayed points add up. */
data class ScoreBreakdown(val durationWeight: Int, val durationPoints: Int, val total: Int) {
    val efficiencyWeight get() = 100 - durationWeight
    val efficiencyPoints get() = total - durationPoints
}

fun Night.breakdown(weight: Int): ScoreBreakdown? {
    require(weight in 0..100)
    if (nap || !enoughData) return null
    val duration = (sleepSec / (60.0 * goalMin)).coerceIn(0.0, 1.0) * weight
    val efficient = requireNotNull(efficiency) * (100 - weight) / 100.0
    return ScoreBreakdown(weight, duration.roundToInt(), (duration + efficient).roundToInt())
}

/** A stretch starts with the first estimated sleep, and cannot cross a pause or missing interval. */
data class RestStretch(val start: Long, val end: Long, val seconds: Int)

/** Restless movement may continue a stretch, but only quiet can start one. */
private fun List<Sample>.restRanges(): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    var start = -1
    for (i in indices) {
        val sample = this[i]
        val resting = sample.quiet || sample.phase == Phase.MOVING
        if (start >= 0 && (!resting || !sample.follows(this[i - 1]))) {
            ranges += start until i
            start = -1
        }
        if (start < 0 && sample.quiet) start = i
    }
    if (start >= 0) ranges += start..lastIndex
    return ranges
}

internal val Sample.onlyPulseSignal get() = activityPulse != null && activity == null

/** Count only the automatic estimate. Corrections can start or interrupt a stretch of rest. */
internal fun Session.pulseOnlyRestSeconds(): Int {
    if (night.source != Source.TRACKED || night.sleepSec == 0) return 0
    val seconds = samples.restRanges().sumOf { range ->
        range.sumOf { i ->
            val sample = samples[i]
            if (sample.estimatedPhase == null && sample.onlyPulseSignal) sample.seconds else 0
        }
    }
    return minOf(night.sleepSec, seconds)
}

class NightReview(samples: List<Sample>) {
    private val ranges = samples.restRanges()
    private val stretches = ranges.map { range ->
        val last = samples[range.last]
        RestStretch(samples[range.first].at, last.at + last.seconds * 1000L, range.sumOf { samples[it].seconds })
    }
    val sleepSec = stretches.sumOf { it.seconds }
    val onset = stretches.firstOrNull()?.start
    val lastRest = stretches.lastOrNull()?.end
    val longest = stretches.maxByOrNull { it.seconds }
    val paused = samples.sumOf { if (it.phase == Phase.PAUSED) it.seconds else 0 }
    val awakeBetween = ranges.firstOrNull()?.let { first ->
        samples.subList(first.first, ranges.last().last + 1).sumOf { if (it.phase == Phase.AWAKE) it.seconds else 0 }
    }
    val awakenings = ranges.count { range ->
        val next = samples.getOrNull(range.last + 1)
        next?.phase == Phase.AWAKE && next.follows(samples[range.last])
    }
}

/** Changes use each channel's own baseline, preserving missing observations. */
enum class MorningMetric(val title: String, val read: (Night) -> Int?) {
    SNORE("Likely snoring", Night::snoreSec),
    SOUND("Sound level", Night::noiseDb),
    LIGHT("Room light", Night::avgLux),
    HRV("HRV · RMSSD", Night::avgRmssd),
    OXYGEN("Oxygen", Night::avgOxygen),
    BREATH("Breath estimate", Night::avgBreaths),
}

data class RelativeReading(val metric: MorningMetric, val count: Int, val delta: Int)

/** Count one main night per eligible sleep day. Conflicting dates need review first. */
fun JournalDays.morning(night: Night): MorningComparison? {
    val date = sleepDay.date(night)
    if (hasOverlap(date)) return null
    val baseline = (1L..28L).mapNotNull { offset -> day(date.minusDays(offset)).main }
    return MorningComparison.of(night, baseline, sleepDay)
}

enum class ReviewNote {
    INCOMPLETE, SETTLING, INTERRUPTIONS, LATER_BED, EARLIER_WAKE, SHORT_WINDOW, LONGER_REST
}

/** A single observation points to the most relevant part of this report, without inferring a cause. */
fun Night.reviewNote(usual: MorningComparison?): ReviewNote? {
    if (!eligible || nap) return null
    if (unknownSec >= 600 && unknownSec * 10 >= totalSec) return ReviewNote.INCOMPLETE
    usual?.changeInSleep(goalMin * 60 - sleepSec >= 1800)?.let { return it }
    return when {
        goalMin * 60 - totalSec >= 1800 -> ReviewNote.SHORT_WINDOW
        (usual?.durationMin ?: 0) >= 30 -> ReviewNote.LONGER_REST
        else -> null
    }
}

private fun MorningComparison.changeInSleep(shorter: Boolean): ReviewNote? = when {
    (latencyChangeSec ?: 0) >= 900 -> ReviewNote.SETTLING
    (wakeCountChange ?: 0) >= 2 -> ReviewNote.INTERRUPTIONS
    shorter && (bedShiftMin ?: 0) >= 30 -> ReviewNote.LATER_BED
    shorter && (wakeShiftMin ?: 0) <= -30 -> ReviewNote.EARLIER_WAKE
    else -> null
}
