package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.ZoneId

/**
 * A reporting day is the interval between two local cutoffs. Label it by
 * its first or last calendar date. The journal keeps the actual timestamps.
 */
@Serializable
data class SleepDay(val cutoff: Int = 0, val endDate: Boolean = false) {
    fun checked() {
        require(cutoff in 0..1439)
        require(cutoff != 0 || !endDate)
    }

    fun date(night: Night) = dateAt(night.end, night.zoneId)

    fun dateAt(instant: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate {
        val date = instant.local(zone).toLocalDate()
        if (cutoff == 0) return date
        val first = when {
            instant < date.start(zone) -> date.minusDays(1)
            // A rollback across midnight can repeat yesterday after today's cutoff.
            instant >= date.plusDays(1).start(zone) -> date.plusDays(1)
            else -> date
        }
        return if (endDate) first.plusDays(1) else first
    }

    private fun LocalDate.start(zone: ZoneId): Long {
        val time = atTime(cutoff.clock())
        val transition = zone.rules.getTransition(time)
        // Use the first valid minute after a gap and the first occurrence during a repeat.
        val start = if (transition?.isGap == true) transition.instant else time.atZone(zone).toInstant()
        return start.toEpochMilli()
    }
}
