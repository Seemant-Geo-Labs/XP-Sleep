package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

/** Older alarms ask immediately, with checkMin minutes to confirm and one possible re-ring. */
@Serializable
data class WakeCheck(val afterMin: Int = 0, val attempts: Int = 1) {
    fun checked() {
        require(afterMin in 0..60 && attempts in 1..3)
    }
}

internal fun Alarm.checkAfterDismissal(at: Long): Alarm? {
    val rule = options.check
    if (checkMin == 0 || checkNumber >= rule.attempts) return null
    val deadline = at + (rule.afterMin + checkMin) * MINUTE
    return timer(AlarmKind.CHECK, deadline).copy(
        count = snoozes, checkNumber = checkNumber + 1, stopSnoozeAt = null, countdownDeadline = false,
    )
}

/** Compute the prompt from the ringing deadline so a clock correction moves both together. */
internal val Alarm.checkOpensAt: Long?
    get() = fixed?.takeIf { kind == AlarmKind.CHECK && options.check.afterMin > 0 && checkMin > 0 }
        ?.minus(checkMin * MINUTE)

internal fun Alarm.canConfirm(at: Long): Boolean =
    enabled && kind == AlarmKind.CHECK && fixed != null && at < fixed && (checkOpensAt ?: Long.MIN_VALUE) <= at

internal class PendingChecks(alarms: List<Alarm>, at: Long) {
    private val ready = alarms.filter { it.canConfirm(at) }
    val count = ready.size
    val first = ready.minByOrNull { requireNotNull(it.fixed) }
    val nextPrompt = alarms.asSequence().filter { it.enabled }.mapNotNull { it.checkOpensAt }
        .filter { it > at }.minOrNull()
}
