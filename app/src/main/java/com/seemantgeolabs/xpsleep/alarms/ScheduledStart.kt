package com.seemantgeolabs.xpsleep.alarms

import com.seemantgeolabs.xpsleep.core.*
import kotlinx.serialization.Serializable
import java.time.ZoneId

/** Keep the trigger with the request while Android starts the foreground service. */
@Serializable
internal sealed interface ScheduledStart {
    @Serializable data class Bedtime(val at: Long, val plan: BedtimeStart) : ScheduledStart
    @Serializable data class Smart(val at: Long, val alarmId: String, val smartMin: Int) : ScheduledStart {
        constructor(at: Long, alarm: Alarm) : this(at, alarm.id, alarm.smartMin)
    }
    @Serializable data class ScreenOff(val plan: BedtimeStart) : ScheduledStart
}

internal fun ClockState.startPlan() = BedtimeStart(bedtime, schedule, chargeOnly, screenOffMin, bedtimeInputs.timerOnly)

/** The alarm store and journal can briefly disagree while preferences are being saved. */
internal fun ClockState.allows(
    request: ScheduledStart, prefs: Preferences, at: Long, zone: ZoneId = ZoneId.systemDefault(),
): Boolean = when (request) {
    // Moving the alarm and widening its smart window can leave the same reminder time.
    is ScheduledStart.Smart -> !prefs.timerOnly &&
        alarmForReminder(request.alarmId, request.at, at, true, zone)?.smartMin == request.smartMin
    is ScheduledStart.Bedtime -> acceptsBedtime(request.at, at, true, zone) && matches(request.plan, prefs)
    // The wait already checked the delivery window and now follows elapsed time across clock changes.
    is ScheduledStart.ScreenOff -> request.plan.screenOffMin > 0 && autoTrack && !wakeDue(at) && matches(request.plan, prefs)
}

private fun ClockState.matches(plan: BedtimeStart, prefs: Preferences) =
    prefs.stillWaitingFor(plan) && plan == startPlan()
