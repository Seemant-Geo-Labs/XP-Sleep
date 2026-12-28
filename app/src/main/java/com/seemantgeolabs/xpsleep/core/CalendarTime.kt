package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import java.time.ZoneId

/** A skipped local time can land on a different date. Keep the date that owns the schedule. */
internal data class CalendarTime(val day: LocalDate, val at: Long, val pairedDay: LocalDate? = null)

/** Adjacent dates can arrive out of order when a clock change crosses midnight. */
internal fun LocalDate.firstAfter(after: Long, offsets: LongRange, resolve: (LocalDate) -> Long?): CalendarTime? {
    var first: CalendarTime? = null
    for (offset in offsets) {
        val day = plusDays(offset)
        val time = resolve(day)
        if (first != null && time == first.at) return first.copy(pairedDay = day)
        if (time != null && time > after && (first == null || time < first.at)) first = CalendarTime(day, time)
        else if (first != null) break
    }
    return first
}

/** Existing rules can spill into today. A new alarm can only use yesterday if the clock returns there. */
internal fun firstScheduleDate(at: Long, zone: ZoneId, includeShifted: Boolean = true): LocalDate {
    val today = at.local(zone).toLocalDate()
    val yesterday = today.minusDays(1)
    val last = yesterday.alarmAt(1439, at, zone)
    if (last <= at) return today
    return if (includeShifted) yesterday else last.local(zone).toLocalDate()
}

internal fun Alarm.nextOneTime(at: Long, zone: ZoneId): CalendarTime {
    val first = firstScheduleDate(at, zone, includeShifted = false)
    return requireNotNull(first.firstAfter(at, 0L..2L) { it.alarmAt(minute, at, zone) })
}

private fun Alarm.matches(day: LocalDate, due: Long, zone: ZoneId): Boolean =
    minuteOn(day)?.let { day.alarmAt(it, due - 1, zone) == due } == true

internal fun Alarm.scheduledDay(due: Long, zone: ZoneId) = scheduledOccurrence(due, zone).day

/** A single delivery can belong to yesterday's shifted time and today's regular time. */
private fun Alarm.scheduledOccurrence(due: Long, zone: ZoneId): CalendarTime {
    val actual = due.local(zone).toLocalDate()
    if (days == 0) return CalendarTime(date?.let(LocalDate::ofEpochDay) ?: actual, due)
    val previous = actual.minusDays(1)
    if (!matches(previous, due, zone)) return CalendarTime(actual, due)
    return CalendarTime(previous, due, actual.takeIf { matches(it, due, zone) })
}

/** An early ring can consume two coincident dates, or follow another early ring minutes apart. */
internal fun Alarm.consumeRepeat(due: Long, zone: ZoneId): Alarm {
    val occurrence = scheduledOccurrence(due, zone)
    val key = occurrence.day.toEpochDay()
    val other = occurrence.pairedDay?.toEpochDay() ?: consumedDay?.takeIf { kotlin.math.abs(it - key) == 1L }
    return copy(consumedDay = key, adjacentConsumedDay = other)
}

internal fun Alarm.used(day: LocalDate) = day.toEpochDay() == consumedDay || day.toEpochDay() == adjacentConsumedDay

internal fun Alarm.restarted() =
    copy(enabled = true, skipDay = null, pairedSkipDay = null, consumedDay = null, adjacentConsumedDay = null)

internal fun checkSkippedDays(day: Long?, paired: Long?) {
    day.checkDay()
    paired.checkDay()
    require(paired == null || day != null && paired == day + 1)
}

/** The list's Skip button targets the ringing time. Date exceptions still edit each date separately. */
internal fun Alarm.skipOccurrence(due: Long, zone: ZoneId): Alarm {
    val occurrence = scheduledOccurrence(due, zone)
    return copy(skipDay = occurrence.day.toEpochDay(), pairedSkipDay = occurrence.pairedDay?.toEpochDay())
}

internal fun Alarm.undoSkip() = copy(skipDay = null, pairedSkipDay = null)

internal fun Alarm.canUndoSkip(at: Long, zone: ZoneId): Boolean {
    if (skipDay == null) return false
    val usual = undoSkip()
    return listOfNotNull(skipDay, pairedSkipDay).any { key ->
        val day = LocalDate.ofEpochDay(key)
        usual.minuteOn(day)?.let { day.alarmAt(it, at, zone) > at } == true
    }
}
