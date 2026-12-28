package com.seemantgeolabs.xpsleep.alarms

import com.seemantgeolabs.xpsleep.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.time.ZoneId

@Serializable
data class ClockState(
    val alarms: List<Alarm> = emptyList(),
    val planned: Due? = null,
    val ringing: List<Ring> = emptyList(),
    val bedtime: Int = 1380,
    val remindMin: Int = -1,
    val autoTrack: Boolean = false,
    val schedule: BedSchedule = BedSchedule(),
    val use24h: Boolean? = null,
    val privacyScreen: Boolean = false,
    val timebase: Timebase? = null,
    val deadlines: Map<String, Long> = emptyMap(),
    val bedtimeInputs: BedtimeInputs = BedtimeInputs(),
    val chargeOnly: Boolean = true,
    val screenOffMin: Int = 0,
    @Transient val problem: ScheduleProblem? = null,
    @Transient val snoozeFailed: Boolean = false,
) {
    val armed get() = planned?.takeUnless { problem == ScheduleProblem.DELIVERY }
    val waking get() = ringing.any { it.due.alarm.kind != AlarmKind.TEST }
    /** Wake-up and bedtime broadcasts for the same minute can arrive in either order. */
    fun wakeDue(at: Long) = waking || planned?.at?.let { it in at - DELIVERY_GRACE..at + 2000 } == true
    // At bedtime, the automatic start already posts a notice or explains why it was skipped.
    val bedtimePrompt get() = remindMin > 0 || remindMin == 0 && !autoTrack

    internal fun withBedtime(prefs: Preferences) =
        copy(bedtime = prefs.bedtime, remindMin = prefs.remindMin, autoTrack = prefs.autoTrack,
            schedule = prefs.schedule, use24h = prefs.use24h, privacyScreen = prefs.privacyScreen,
            bedtimeInputs = prefs.bedtimeInputs(), chargeOnly = prefs.chargeOnly, screenOffMin = prefs.screenOffMin)

    internal fun deadline(alarm: Alarm) = deadlines[alarm.id] ?: planned?.takeIf { it.alarm.id == alarm.id }?.at

    internal fun nextAlarmReminder(at: Long, tracking: Boolean, zone: ZoneId = ZoneId.systemDefault()) =
        alarms.mapNotNull { it.nextReminder(at, tracking, zone, bedtimeInputs, deadline(it)) }.minByOrNull { it.at }

    internal fun alarmForReminder(
        id: String?, scheduled: Long, at: Long, tracking: Boolean, zone: ZoneId = ZoneId.systemDefault(),
    ): Alarm? {
        if (wakeDue(at)) return null
        val alarm = alarms.firstOrNull { it.id == id } ?: return null
        return alarm.takeIf { it.acceptsReminder(scheduled, at, tracking, zone, bedtimeInputs, deadline(it)) }
    }

    /** An old broadcast must not start a session after the owner moved or skipped bedtime. */
    fun acceptsBedtime(deadline: Long, at: Long, automatic: Boolean, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (wakeDue(at) || deadline !in at - DELIVERY_GRACE..at + 2000) return false
        val enabled = if (automatic) autoTrack else bedtimePrompt
        if (!enabled) return false
        return schedule.next(deadline - 1, bedtime, if (automatic) 0 else remindMin, zone) == deadline
    }
}

enum class ScheduleProblem(val message: String) {
    STORAGE("XP-Sleep couldn’t save the alarm schedule. Free up space and try again."),
    DELIVERY("Android couldn’t schedule the next alarm. Try again and keep a separate alarm."),
    REMINDERS("Android couldn’t schedule a reminder or automatic start. Check alarm access and try again."),
    RECOVERY("Android couldn’t set up alarm recovery. Keep a separate alarm."),
}

internal class ScheduleRejected(problem: ScheduleProblem) : IllegalArgumentException(problem.message)

internal data class ClockUpdate(val state: ClockState, val rejected: ScheduleProblem? = null)

/**
 * Save before registering with Android. A rejected edit must restore both the stored
 * schedule and the PendingIntent extras, which Android can update even if arming fails.
 * Delivery is different: never abandon a ringing alarm because the next one failed.
 */
internal class AlarmCommit(
    private val persist: (ClockState) -> Boolean,
    private val register: (Due?, Long) -> Unit,
) {
    fun change(previous: ClockState, next: ClockState, at: Long, reversible: Boolean): ClockUpdate {
        val target = next.copy(problem = null, snoozeFailed = false)
        val failure = install(target, at, reversible)
        if (failure == null || !reversible) return ClockUpdate(target.copy(problem = failure))
        val restored = install(previous, at, false)
        return ClockUpdate(previous.copy(problem = restored), rejected = failure)
    }

    private fun install(state: ClockState, at: Long, mustSave: Boolean): ScheduleProblem? {
        val saved = try { persist(state) } catch (_: RuntimeException) { false }
        if (!saved && mustSave) return ScheduleProblem.STORAGE
        try {
            register(state.planned, at)
        } catch (_: RuntimeException) {
            return ScheduleProblem.DELIVERY
        }
        return if (saved) null else ScheduleProblem.STORAGE
    }
}
