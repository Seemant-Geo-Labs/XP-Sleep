package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import java.util.Calendar

/** The Android clock contract supplies a draft. The owner reviews it before any alarm is scheduled. */
@Serializable
@ConsistentCopyVisibility
data class AlarmRequest private constructor(val minute: Int?, val title: String, val days: Int) {
    companion object {
        private val controls = Regex("[\\p{Cc}\\p{Zl}\\p{Zp}\\u202a-\\u202e\\u2066-\\u2069]+")

        fun from(hour: Int?, minutes: Int?, message: String, weekdays: List<Int>): AlarmRequest {
            require(hour == null || hour in 0..23)
            require(minutes == null || hour != null && minutes in 0..59)
            require(weekdays.size <= 7)
            val mask = weekdays.fold(0) { days, day ->
                require(day in Calendar.SUNDAY..Calendar.SATURDAY)
                days or (1 shl (day - Calendar.MONDAY).mod(7))
            }
            val title = controls.replace(message.limitedTo(80), " ").trim()
            return AlarmRequest(hour?.let { it * 60 + (minutes ?: 0) }, title, mask)
        }
    }

    /** A requested time is exact unless the owner turns on an early wake window in the editor. */
    fun draft(prefs: Preferences): Alarm {
        val defaults = prefs.newAlarm()
        return defaults.copy(
            minute = minute ?: defaults.minute, title = title, days = days, smartMin = 0,
            options = defaults.options.copy(smartStart = false),
        )
    }
}
