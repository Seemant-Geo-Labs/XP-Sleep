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
    if (key == skipDay || key == pairedSkipDay || used(day) || day < repeat.begin(day)) return null
    return if (key in repeat.exceptions) repeat.exceptions[key] else usualMinute(day)
}

fun Alarm.canChange(day: LocalDate) = kind == AlarmKind.REGULAR && days != 0 &&
    !used(day) && day == repeat.begin(day) && day.toEpochDay() in calendarDays

fun Alarm.withoutChange(day: LocalDate): Alarm {
    val key = day.toEpochDay()
    val remaining = listOfNotNull(skipDay, pairedSkipDay) - key
    return copy(skipDay = remaining.firstOrNull(), pairedSkipDay = remaining.getOrNull(1),
        repeat = repeat.copy(exceptions = repeat.exceptions - key))
}

/** Setting the usual time removes the exception. A skip on an extra day removes that extra alarm. */
fun Alarm.changeDate(day: LocalDate, time: Int?, at: Long, zone: ZoneId = ZoneId.systemDefault()): Alarm {
    require(canChange(day) && day >= firstScheduleDate(at, zone)) { "Choose a date in the active schedule." }
    require(time == null || time in 0..1439 && day.alarmAt(time, at, zone) > at) { "Choose a time in the future." }
    val clean = withoutChange(day).prepared(at, zone)
    if (time == usualMinute(day)) return clean
    require(clean.repeat.exceptions.size < RepeatRule.MAX_CHANGES) { "Remove a date change before adding another." }
    val updates = clean.repeat.exceptions + (day.toEpochDay() to time)
    return clean.copy(repeat = clean.repeat.copy(exceptions = updates))
}

fun Alarm.upcomingChanges(today: LocalDate): List<LocalDate> =
    (repeat.exceptions.keys + listOfNotNull(skipDay, pairedSkipDay)).asSequence().filter { it >= today.toEpochDay() }
        .sorted().map(LocalDate::ofEpochDay).toList()

data class AlarmSlot(val alarm: Alarm, val at: Long, val skipped: Boolean, val shiftedFrom: LocalDate? = null) {
    fun changed(day: LocalDate) = (shiftedFrom ?: day).toEpochDay() in alarm.repeat.exceptions
}

internal fun List<AlarmSlot>.ringCount() = asSequence().filterNot { it.skipped }
    .distinctBy { it.alarm.id to it.at }.count()

/** Group by delivery date, keeping the schedule date for skips and edits. */
fun List<Alarm>.weekAhead(
    after: Long, zone: ZoneId = ZoneId.systemDefault(), deadlines: Map<String, Long> = emptyMap(),
): Map<LocalDate, List<AlarmSlot>> {
    val first = firstScheduleDate(after, zone, includeShifted = false)
    val days = (0L..6L).associate { first.plusDays(it) to mutableListOf<AlarmSlot>() }
    for (alarm in this) {
        if (!alarm.enabled) continue
        // The alarm list already shows "Due now" while the first occurrence awaits delivery.
        val pending = deadlines[alarm.id]?.takeIf { it <= after }?.let { alarm.scheduledDay(it, zone) }
        for (slot in alarm.slots(first, after, zone, pending)) {
            days[slot.at.local(zone).toLocalDate()]?.add(slot)
        }
    }
    return days.mapValues { (_, slots) -> slots.sortedBy { it.at } }
}

private fun Alarm.slots(first: LocalDate, after: Long, zone: ZoneId, pending: LocalDate?): List<AlarmSlot> {
    if (fixed != null || days == 0) {
        val ready = if (date == null) prepared(after, zone) else this
        val at = ready.next(after, zone) ?: return emptyList()
        val day = ready.scheduledDay(at, zone)
        if (day == pending) return emptyList()
        return listOf(AlarmSlot(ready, at, false, day.takeUnless { it == at.local(zone).toLocalDate() }))
    }
    return (-1L..6L).mapNotNull { offset ->
        val day = first.plusDays(offset)
        if (day == pending) null else slot(day, after, zone)
    }
}

private fun Alarm.slot(day: LocalDate, after: Long, zone: ZoneId): AlarmSlot? {
    if (day < repeat.begin(day) || used(day)) return null
    val active = minuteOn(day)
    val time = active ?: undoSkip().minuteOn(day) ?: usualMinute(day) ?: return null
    val instant = day.alarmAt(time, after, zone)
    if (instant <= after) return null
    val shifted = day.takeUnless { it == instant.local(zone).toLocalDate() }
    return AlarmSlot(this, instant, active == null, shifted)
}
