package com.seemantgeolabs.xpsleep.ui

import com.seemantgeolabs.xpsleep.core.Night
import com.seemantgeolabs.xpsleep.core.alarmOffset
import com.seemantgeolabs.xpsleep.core.local
import java.time.ZonedDateTime

/** Two different readings can have the same wall time when the clock moves back. */
internal fun ZonedDateTime.timeText(use24: Boolean, seconds: Boolean = false): String {
    val suffix = if (seconds) ":ss" else ""
    val pattern = if (use24) "HH:mm$suffix" else "h:mm$suffix a"
    return format(stamp(pattern)) + alarmOffset()
}

/** Correction and split points can be a single second apart. */
internal fun Night.boundaryText(at: Long, use24: Boolean): String {
    val local = at.local(zoneId)
    val date = local.toLocalDate()
    val prefix = if (date == start.local(zoneId).toLocalDate()) "" else date.format(stamp("EEE "))
    return prefix + local.timeText(use24, seconds = local.second != 0)
}
