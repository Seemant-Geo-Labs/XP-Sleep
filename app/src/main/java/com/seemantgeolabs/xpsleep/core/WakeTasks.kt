package com.seemantgeolabs.xpsleep.core

/** Only the first step can require a saved QR code or NFC tag. */
internal const val MAX_EXTRA_TASKS = 2
internal val additionalTasks = listOf(
    Challenge.MATH, Challenge.MEMORY, Challenge.SHAKE, Challenge.ORDER, Challenge.TYPE, Challenge.RANDOM,
)

internal val Alarm.tasks: List<Challenge>
    get() = if (challenge == Challenge.NONE) emptyList() else listOf(challenge) + options.extraTasks

internal val Alarm.taskLabel: String
    get() = when {
        options.extraTasks.isNotEmpty() -> "${tasks.size} tasks · ${challenge.label} first"
        challenge == Challenge.NONE && options.hold -> "Hold to dismiss"
        else -> challenge.label
    }

internal fun Alarm.firstTask(value: Challenge): Alarm {
    if (value == challenge) return this
    val updated = if (value == Challenge.NONE) options.copy(extraTasks = emptyList(), lowerDuringTask = false) else options
    return copy(challenge = value, token = "", options = updated)
}

/** One use per ringing occurrence. Keep the last five seconds and all backup alarms at normal gain. */
internal fun Alarm.lowerDuration(age: Long): Long {
    if (!options.lowerDuringTask || challenge == Challenge.NONE || kind == AlarmKind.BACKUP) return 0
    if (tone == Tone.SILENT || age < delaySound) return 0
    return (ringDuration - age - 5000).coerceIn(0, 30_000)
}

internal data class TaskVolume(val occurrence: String, val untilElapsed: Long) {
    fun remaining(ring: Ring, elapsed: Long) =
        if (ring.occurrence == occurrence) (untilElapsed - elapsed).coerceAtLeast(0) else 0L
}

internal fun Ring.lowerForTask(current: Timebase, elapsed: Long): TaskVolume? {
    val duration = due.alarm.lowerDuration(elapsed - startElapsed(current))
    if (duration < 1000L) return null
    return TaskVolume(occurrence, elapsed + duration)
}

internal fun Alarm.taskGain(age: Long, remaining: Long): Float {
    val normal = gainAt(age)
    return if (remaining > 0 && lowerDuration(age) > 0) normal * 0.25f else normal
}
