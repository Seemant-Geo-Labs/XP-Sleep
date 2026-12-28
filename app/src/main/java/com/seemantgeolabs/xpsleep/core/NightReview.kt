package com.seemantgeolabs.xpsleep.core

import kotlin.math.roundToInt

/** Round the total once. Assign rounding to the second contribution so the displayed points add up. */
data class ScoreBreakdown(val durationWeight: Int, val durationPoints: Int, val total: Int) {
    val efficiencyWeight get() = 100 - durationWeight
    val efficiencyPoints get() = total - durationPoints
}

fun Night.breakdown(weight: Int): ScoreBreakdown? {
    require(weight in 0..100)
    if (nap || totalSec < 60 || unknownSec > totalSec / 2) return null
    val duration = (sleepSec / (60.0 * goalMin)).coerceIn(0.0, 1.0) * weight
    val efficient = requireNotNull(efficiency) * (100 - weight) / 100.0
    return ScoreBreakdown(weight, duration.roundToInt(), (duration + efficient).roundToInt())
}

/** A stretch starts with the first estimated sleep, and cannot cross a pause or missing interval. */
data class RestStretch(val start: Long, val end: Long, val seconds: Int)

class NightReview(samples: List<Sample>) {
    private val first = samples.indexOfFirst { it.phase == Phase.QUIET || it.phase == Phase.STILL }
    private val last = samples.indexOfLast { it.asleep }
    val onset = samples.getOrNull(first)?.at
    val lastRest = if (first < 0) null else samples[last].let { it.at + it.seconds * 1000L }
    val paused = samples.filter { it.phase == Phase.PAUSED }.sumOf { it.seconds }
    val awakeBetween = if (first < 0) null else samples.subList(first, last + 1)
        .filter { it.phase == Phase.AWAKE }.sumOf { it.seconds }
    val longest = if (first < 0) null else longestStretch(samples, first..last)

    private fun longestStretch(samples: List<Sample>, range: IntRange): RestStretch? {
        var best: RestStretch? = null
        var start = 0L
        var seconds = 0
        for (i in range) {
            val s = samples[i]
            if (!s.asleep) {
                seconds = 0
                continue
            }
            if (seconds == 0 || !s.follows(samples[i - 1])) {
                start = s.at
                seconds = 0
            }
            seconds += s.seconds
            if (seconds > (best?.seconds ?: 0)) best = RestStretch(start, s.at + s.seconds * 1000L, seconds)
        }
        return best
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
    val baseline = (1L..28L).mapNotNull { offset ->
        day(date.minusDays(offset), ReportOptions().durationWeight).main
    }
    return MorningComparison.of(night, baseline, sleepDay)
}

enum class ReviewNote {
    INCOMPLETE, SETTLING, INTERRUPTIONS, LATER_BED, EARLIER_WAKE, SHORT_WINDOW, LONGER_REST
}

/** A single observation points to the most relevant part of this report, without inferring a cause. */
fun Night.reviewNote(usual: MorningComparison?): ReviewNote? {
    if (!eligible || nap) return null
    val shorter = goalMin * 60 - sleepSec >= 1800
    return when {
        unknownSec >= 600 && unknownSec * 10 >= totalSec -> ReviewNote.INCOMPLETE
        (usual?.latencyChangeSec ?: 0) >= 900 -> ReviewNote.SETTLING
        (usual?.wakeCountChange ?: 0) >= 2 -> ReviewNote.INTERRUPTIONS
        shorter && (usual?.bedShiftMin ?: 0) >= 30 -> ReviewNote.LATER_BED
        shorter && (usual?.wakeShiftMin ?: 0) <= -30 -> ReviewNote.EARLIER_WAKE
        goalMin * 60 - totalSec >= 1800 -> ReviewNote.SHORT_WINDOW
        (usual?.durationMin ?: 0) >= 30 -> ReviewNote.LONGER_REST
        else -> null
    }
}
