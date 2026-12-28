package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.ZoneId

/** The mask refers to the day of bedtime, even when its reminder falls the previous evening. */
@Serializable
data class BedSchedule(
    val days: Int = 127,
    val alternateDays: Int = 0,
    val alternateMinute: Int = 1380,
    val skipDay: Long? = null,
    val pairedSkipDay: Long? = null,
) {
    fun checked() {
        require(days in 1..127 && alternateDays in 0..127 && alternateMinute in 0..1439)
        checkSkippedDays(skipDay, pairedSkipDay)
    }

    fun minute(day: LocalDate, usual: Int): Int? {
        val bit = 1 shl day.dayOfWeek.ordinal
        if (days and bit == 0 || day.toEpochDay() == skipDay || day.toEpochDay() == pairedSkipDay) return null
        return if (alternateDays and bit != 0) alternateMinute else usual
    }

    fun next(after: Long, usual: Int, lead: Int = 0, zone: ZoneId = ZoneId.systemDefault()): Long {
        require(lead in 0..180)
        return nextBedtime(after + lead * MINUTE, usual, zone).at - lead * MINUTE
    }

    internal fun nextBedtime(after: Long, usual: Int, zone: ZoneId): CalendarTime {
        checked()
        val today = after.local(zone).toLocalDate()
        // A weekly schedule may have one enabled day and one skipped occurrence.
        return requireNotNull(today.firstAfter(after, -1L..14L) { date ->
            minute(date, usual)?.let { date.at(it, zone) }
        })
    }

    internal fun withSkip(next: CalendarTime?) =
        copy(skipDay = next?.day?.toEpochDay(), pairedSkipDay = next?.pairedDay?.toEpochDay())

    internal fun pendingSkips(at: Long, usual: Int, zone: ZoneId): List<LocalDate> {
        if (skipDay == null) return emptyList()
        val original = withSkip(null)
        return listOfNotNull(skipDay, pairedSkipDay).map(LocalDate::ofEpochDay).filter { day ->
            original.minute(day, usual)?.let { day.at(it, zone) > at } == true
        }
    }
}

@Serializable
data class EndRule(
    val limitMin: Int = 0,
    val afterWake: Boolean = false,
) {
    fun checked() {
        require(limitMin == 0 || limitMin in 60..1440)
    }

    fun deadline(run: Running): Long? =
        if (run.napMin == 0 && limitMin > 0) run.start + limitMin * MINUTE else null

    fun expires(run: Running, at: Long) = deadline(run)?.let { at >= it } == true

    /** An unlock plus sustained activity, late in the session, avoids ending on a single movement. */
    fun awake(run: Running, at: Long, history: List<Sample>, lastUnlock: Long?): Boolean {
        if (!afterWake || run.napMin > 0 || !run.needsSensors || lastUnlock == null || !run.prefs.detectUnlock) return false
        val minimum = (run.prefs.goalMin * 3 / 4).coerceIn(60, 360) * MINUTE
        if (at - run.start < minimum || at - lastUnlock !in 3 * MINUTE..8 * MINUTE) return false
        val recent = Analysis.contiguous(history.takeLast(16), at).takeLastWhile {
            it.at >= lastUnlock && it.showsActivity(run.prefs.sensitivity)
        }
        return recent.sumOf { it.seconds } >= 180 && recent.last().phase == Phase.AWAKE
    }

    // Marking the phone as unlocked for several minutes is not sustained activity.
    private fun Sample.showsActivity(sensitivity: Int) = when {
        awakeCause?.isMarker == true -> (activity ?: 0) * movementScale(sensitivity) >= 18
        else -> phase == Phase.MOVING || phase == Phase.AWAKE
    }
}

/** Wait for two continuous minutes of rest before moving a nap's deadline earlier. */
fun Running.napAdjustment(samples: List<Sample>, alarm: Alarm, at: Long): Long? {
    if (!powerNap || powerAdjusted || napAlarmId != alarm.id || alarm.kind != AlarmKind.NAP) return null
    val rest = Analysis.quietPeriod(samples, at)
    if (rest.sumOf { it.seconds } < 120) return null
    val deadline = rest.first().at + (napMin + alarm.smartMin) * MINUTE
    return deadline.takeIf { it > at && it < requireNotNull(alarm.fixed) }
}
