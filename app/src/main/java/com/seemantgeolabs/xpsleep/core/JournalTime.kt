package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** A minute picker cannot express the offset of a repeated hour or the seconds in an existing entry. */
internal fun ZonedDateTime.editJournalTime(day: LocalDate, minute: Int): Long? {
    val requested = day.atTime(minute.clock())
    if (requested == toLocalDateTime().truncatedTo(ChronoUnit.MINUTES)) return toInstant().toEpochMilli()
    val result = ZonedDateTime.ofLocal(requested, zone, offset)
    // The editor asks before moving a time that the clock skipped.
    return result.takeIf { it.toLocalDateTime() == requested }?.toInstant()?.toEpochMilli()
}
