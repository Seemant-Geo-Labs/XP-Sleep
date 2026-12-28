package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

/** Snapshot the reviewed timing and wake-up settings across a permission prompt. */
@Serializable
data class GoalAlarm(
    val inputs: BedtimeInputs,
    val defaults: Alarm,
    val extraMin: Int,
    val smart: Boolean,
) {
    init { require(extraMin in 0..45) }

    val settling get() = if (inputs.timerOnly) 0 else inputs.delayMin
    val window get() = if (smart && !inputs.timerOnly) defaults.smartMin else 0

    /** Use elapsed minutes, including when the local clock skips or repeats an hour. */
    fun earliest(start: Long) = start + (inputs.goalMin + settling + extraMin) * MINUTE
    fun deadline(start: Long) = earliest(start) + window * MINUTE

    fun toAlarm(start: Long, prefs: Preferences): Alarm {
        require(this == prefs.goalAlarm(extraMin, smart)) {
            "Your sleep goal or alarm settings changed. Review the alarm again."
        }
        return prefs.newAlarm().copy(title = "Sleep goal").countdown(AlarmKind.GOAL, deadline(start), window)
    }
}

internal val Preferences.hasActivitySensor get() = SensorAccess.all.supportsActivity(this)
internal val Preferences.canMeasureRest get() = !timerOnly && hasActivitySensor

fun Preferences.goalAlarm(extraMin: Int = 0, smart: Boolean = true) =
    GoalAlarm(bedtimeInputs(), alarmDefaults, extraMin, smart && hasActivitySensor)

/** A countdown can outlive its journal entry. Only its own session may wake it early. */
internal fun Running.canEvaluate(alarm: Alarm) = when (alarm.kind) {
    AlarmKind.REGULAR -> true
    AlarmKind.GOAL -> goalAlarmId == alarm.id
    AlarmKind.NAP -> napAlarmId == alarm.id
    else -> false
}

/** Keep the calendar and upcoming alarms consistent after a countdown's session ends. */
internal fun Alarm.hasSmartWindow(prefs: Preferences, active: Running?) = smartMin > 0 && when (kind) {
    AlarmKind.GOAL, AlarmKind.NAP -> active?.canEvaluate(this) == true
    AlarmKind.REGULAR -> active?.prefs?.canMeasureRest == true ||
        !prefs.timerOnly && (prefs.hasActivitySensor || prefs.autoTrack || options.smartStart)
    else -> false
}
