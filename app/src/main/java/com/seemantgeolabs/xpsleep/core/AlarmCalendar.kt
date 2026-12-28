package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Use the first occurrence of a repeated wall time unless it has already passed. */
internal fun LocalDate.alarmAt(minute: Int, selectedAt: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
    val time = atTime(minute.clock()).atZone(zone)
    val first = time.toInstant().toEpochMilli()
    return if (first > selectedAt) first else time.withLaterOffsetAtOverlap().toInstant().toEpochMilli()
}

/** Two local times may look identical even though their alarm deadlines differ. */
internal val ZonedDateTime.repeatedTime get() = zone.rules.getValidOffsets(toLocalDateTime()).size > 1

internal fun ZonedDateTime.alarmOffset() = if (repeatedTime) " (UTC${offset.id.removeSuffix("Z")})" else ""

/** Device-local calendar rules shared by scheduling, the seven-day view and editing. */
fun Alarm.usualMinute(day: LocalDate) = minute.takeIf { repeat.enabled(day, days) }

fun Alarm.minuteOn(day: LocalDate): Int? {
    val key = day.toEpochDay()
    if (key == skipDay || key == consumedDay || day < repeat.begin(day)) return null
    return if (key in repeat.exceptions) repeat.exceptions[key] else usualMinute(day)
}

fun Alarm.canChange(day: LocalDate) = kind == AlarmKind.REGULAR && days != 0 &&
    day.toEpochDay() != consumedDay && day == repeat.begin(day) && day.toEpochDay() in calendarDays

fun Alarm.withoutChange(day: LocalDate): Alarm {
    val key = day.toEpochDay()
    return copy(skipDay = skipDay?.takeUnless { it == key }, repeat = repeat.copy(exceptions = repeat.exceptions - key))
}

/** Setting the usual time removes the exception. A skip on an extra day removes that extra alarm. */
fun Alarm.changeDate(day: LocalDate, time: Int?, at: Long, zone: ZoneId = ZoneId.systemDefault()): Alarm {
    require(canChange(day) && day >= at.local(zone).toLocalDate()) { "Choose a date in the active schedule." }
    require(time == null || time in 0..1439 && day.alarmAt(time, at, zone) > at) { "Choose a time in the future." }
    val clean = withoutChange(day).prepared(at, zone)
    if (time == usualMinute(day)) return clean
    require(clean.repeat.exceptions.size < RepeatRule.MAX_CHANGES) { "Remove a date change before adding another." }
    val updates = clean.repeat.exceptions + (day.toEpochDay() to time)
    return clean.copy(repeat = clean.repeat.copy(exceptions = updates))
}

fun Alarm.upcomingChanges(today: LocalDate): List<LocalDate> =
    (repeat.exceptions.keys + listOfNotNull(skipDay)).asSequence().filter { it >= today.toEpochDay() }
        .sorted().map(LocalDate::ofEpochDay).toList()

data class AlarmSlot(val alarm: Alarm, val at: Long, val skipped: Boolean) {
    fun changed(day: LocalDate) = day.toEpochDay() in alarm.repeat.exceptions
}

/** Include skipped times for review, with one row per alarm even on a daylight-saving transition. */
fun List<Alarm>.weekAhead(
    after: Long, zone: ZoneId = ZoneId.systemDefault(), deadlines: Map<String, Long> = emptyMap(),
): Map<LocalDate, List<AlarmSlot>> {
    val first = after.local(zone).toLocalDate()
    val enabled = filter { it.enabled }.map { if (it.days == 0 && it.date == null) it.prepared(after, zone) else it }
    // The alarm list already shows "Due now" while the first occurrence awaits delivery.
    val dueToday = deadlines.filterValues { it <= after && it.local(zone).toLocalDate() == first }.keys
    return (0L..6L).associate { offset ->
        val day = first.plusDays(offset)
        val slots = enabled.mapNotNull {
            if (day == first && it.id in dueToday) null else it.slot(day, after, zone)
        }.sortedBy { it.at }
        day to slots
    }
}

private fun Alarm.slot(day: LocalDate, after: Long, zone: ZoneId): AlarmSlot? {
    if (fixed != null || days == 0) {
        val at = next(after, zone) ?: return null
        return AlarmSlot(this, at, false).takeIf { at.local(zone).toLocalDate() == day }
    }
    if (day < repeat.begin(day) || day.toEpochDay() == consumedDay) return null
    val active = minuteOn(day)
    val time = active ?: copy(skipDay = null).minuteOn(day) ?: usualMinute(day) ?: return null
    val instant = day.alarmAt(time, after, zone)
    return AlarmSlot(this, instant, active == null).takeIf { instant > after }
}
