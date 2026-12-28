package com.seemantgeolabs.xpsleep.core

/** Access when the session starts. A later signal loss leaves the armed deadline in place. */
internal data class SensorAccess(
    val motion: Boolean, val microphone: Boolean, val speaker: Boolean, val bluetooth: Boolean,
) {
    fun supportsActivity(prefs: Preferences, battery: Battery? = null, checkSonar: () -> Boolean = { true }): Boolean {
        if (battery?.conserve(prefs.batteryReserve, false) == true) return false
        if (prefs.motion && motion || prefs.bleAddress.isNotEmpty() && bluetooth) return true
        return prefs.sonar && microphone && speaker && checkSonar()
    }

    companion object {
        val all = SensorAccess(motion = true, microphone = true, speaker = true, bluetooth = true)
    }
}

internal class SessionCountdown(
    val alarm: Alarm,
    val waitForRest: Boolean = false,
    val fixedWithoutSensor: Boolean = false,
)

/** Validate the reviewed alarm first, even if Android just denied sensor access. */
internal fun Preferences.sessionCountdown(
    start: Long, nap: NapSettings?, goal: GoalAlarm?, access: SensorAccess, battery: Battery? = null,
    checkSonar: () -> Boolean = { true },
): SessionCountdown? {
    require(nap == null || goal == null)
    fun resolve(alarm: Alarm, fixed: Long, wait: Boolean = false): SessionCountdown {
        if ((!wait && alarm.smartMin == 0) || access.supportsActivity(this, battery, checkSonar)) {
            return SessionCountdown(alarm, wait)
        }
        return SessionCountdown(alarm.countdown(alarm.kind, fixed, 0), fixedWithoutSensor = true)
    }
    if (goal != null) return resolve(goal.toAlarm(start, this), goal.earliest(start))
    val plan = nap?.forSession(this) ?: return null
    return resolve(plan.toAlarm(start, this), plan.durationEnd(start), plan.waitForRest)
}
