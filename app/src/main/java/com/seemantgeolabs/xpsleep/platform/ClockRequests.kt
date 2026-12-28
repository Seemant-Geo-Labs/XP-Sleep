package com.seemantgeolabs.xpsleep.platform

import android.content.Intent
import android.provider.AlarmClock
import com.seemantgeolabs.xpsleep.core.AlarmRequest

internal const val CLOCK_ALIAS = "com.seemantgeolabs.xpsleep.ClockRequest"

/** Read only the fields displayed for review. Caller-supplied sound files and skip-UI flags are ignored. */
internal fun Intent.alarmRequest(): AlarmRequest? {
    if (action != AlarmClock.ACTION_SET_ALARM) return null
    fun number(key: String) = if (hasExtra(key)) getIntExtra(key, -1) else null
    return try {
        val days = if (hasExtra(AlarmClock.EXTRA_DAYS)) {
            requireNotNull(getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS))
        } else emptyList()
        AlarmRequest.from(number(AlarmClock.EXTRA_HOUR), number(AlarmClock.EXTRA_MINUTES),
            getStringExtra(AlarmClock.EXTRA_MESSAGE).orEmpty(), days)
    } catch (_: RuntimeException) {
        null
    }
}
