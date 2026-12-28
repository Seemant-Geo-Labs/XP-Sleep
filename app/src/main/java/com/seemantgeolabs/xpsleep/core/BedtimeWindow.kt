package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

enum class BedtimeDecision { WAIT, START, SKIP }

/** All times are Android elapsed realtime within a single boot. No history is queried. */
data class BedtimeWindow(
    val opened: Long,
    val minutes: Int,
    val offSince: Long? = null,
    val id: String = newId(),
) {
    companion object {
        val delays = listOf(0, 1, 5, 10, 15, 20, 30, 45, 60)
        private const val LIMIT = 2 * HOUR
    }

    init {
        require(minutes > 0 && minutes in delays)
        require(offSince == null || offSince >= opened)
    }

    val closesAt get() = opened + LIMIT
    val nextCheck get() = minOf(closesAt, offSince?.let { it + minutes * MINUTE } ?: closesAt)

    /** Duplicate screen-off broadcasts preserve the start. Even a brief screen-on resets it. */
    fun screen(at: Long, interactive: Boolean): BedtimeWindow = when {
        interactive -> copy(offSince = null)
        offSince == null -> copy(offSince = maxOf(at, opened))
        else -> this
    }

    fun decide(at: Long): BedtimeDecision = when {
        at < opened || at >= closesAt -> BedtimeDecision.SKIP
        at >= nextCheck -> BedtimeDecision.START
        else -> BedtimeDecision.WAIT
    }
}

/** Only changes to the start conditions invalidate a pending confirmation or screen-off wait. */
@Serializable
internal data class BedtimeStart(
    val minute: Int, val schedule: BedSchedule, val chargeOnly: Boolean, val screenOffMin: Int, val timerOnly: Boolean,
)

internal fun Preferences.bedtimeStart() = BedtimeStart(bedtime, schedule, chargeOnly, screenOffMin, timerOnly)

internal fun Preferences.enableAutoStart(reviewed: BedtimeStart): Preferences {
    require(bedtimeStart() == reviewed) { "Your bedtime settings changed. Check them before enabling automatic tracking." }
    return copy(autoTrack = true)
}

fun Preferences.stillWaitingFor(planned: Preferences) = autoTrack && bedtimeStart() == planned.bedtimeStart()
