package com.seemantgeolabs.xpsleep.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.zone.ZoneOffsetTransition
import org.junit.Assert.*
import org.junit.Test

/** Compare schedules with a list of possible instants built directly from the JDK time-zone rules. */
class ZoneRulesTest {
    private val start = Instant.parse("1970-01-02T00:00:00Z")
    private val end = Instant.parse("2099-12-30T00:00:00Z")
    private val routine = BedSchedule()
    private val daily = Alarm(days = 127)

    @Test fun alarmAndBedtimeSchedulesFollowClockChangesAtEveryLocalTimeAndJumpSize() {
        // Many zones have identical yearly transitions. Exercise each local time and duration once.
        val seen = mutableSetOf<Pair<LocalTime, Duration>>()
        for (name in ZoneId.getAvailableZoneIds().sorted()) {
            val zone = ZoneId.of(name)
            val changes = generateSequence(zone.rules.nextTransition(start)) { zone.rules.nextTransition(it.instant) }
            for (change in changes.takeWhile { it.instant < end }) {
                if (seen.add(change.dateTimeBefore.toLocalTime() to change.duration)) verify(zone, change)
            }
        }
        assertTrue(seen.any { it.second.isNegative })
        assertTrue(seen.any { it.second == Duration.ofDays(1) })
    }

    private fun verify(zone: ZoneId, change: ZoneOffsetTransition) {
        val from = minOf(change.dateTimeBefore, change.dateTimeAfter)
        val minutes = change.duration.abs().toMinutes()
        val at = change.instant.toEpochMilli()
        for (offset in setOf(-1L, 0L, minutes / 2, minutes - 1, minutes)) {
            val time = from.plusMinutes(offset).withSecond(0)
            val readings = zone.instants(time)
            for (after in setOf(at - 1, at, at + 1, readings.first(), readings.last() - 1)) {
                try {
                    verifySchedule(zone, time, after)
                } catch (failure: AssertionError) {
                    throw AssertionError("$zone: $change, requested $time, selected at ${Instant.ofEpochMilli(after)}", failure)
                }
            }
        }
    }

    private fun ZoneId.instants(time: LocalDateTime): List<Long> {
        val offsets = rules.getValidOffsets(time)
        // A skipped minute moves forward by the gap, keeping its instant under the old offset.
        if (offsets.isEmpty()) return listOf(time.toInstant(rules.getTransition(time).offsetBefore).toEpochMilli())
        return offsets.map { time.toInstant(it).toEpochMilli() }
    }

    private fun verifySchedule(zone: ZoneId, time: LocalDateTime, after: Long) {
        val today = Instant.ofEpochMilli(after).atZone(zone).toLocalDate()
        val days = (-2L..3L).map { today.plusDays(it) }
        val readings = days.associateWith { zone.instants(it.atTime(time.toLocalTime())) }
        val remaining = readings.mapNotNull { (day, instants) ->
            instants.firstOrNull { it > after }?.let { day to it }
        }.toMap()
        val alarm = daily.copy(minute = time.hour * 60 + time.minute)
        verifyRepeats(alarm, zone, after, remaining)
        val requested = time.toLocalDate()
        remaining[requested]?.let {
            assertEquals(it, alarm.copy(days = 1 shl requested.dayOfWeek.ordinal).next(after, zone))
        }
        val once = remaining.filter { (day, at) ->
            day >= today || Instant.ofEpochMilli(at).atZone(zone).toLocalDate() == day
        }.values.min()
        val draft = alarm.copy(days = 0)
        assertEquals(once, draft.next(after, zone))
        assertEquals(once, draft.prepared(after, zone).next(after, zone))
        val bedtimes = readings.values.map { it.first() }.filter { it > after }.distinct().sorted()
        val next = routine.nextBedtime(after, alarm.minute, zone)
        assertEquals(bedtimes.first(), next.at)
        val skipped = routine.withSkip(next)
        assertEquals(bedtimes[1], skipped.next(after, alarm.minute, zone = zone))
        assertEquals(routine, skipped.withSkip(null))
    }

    private fun verifyRepeats(alarm: Alarm, zone: ZoneId, after: Long, remaining: Map<LocalDate, Long>) {
        val first = remaining.values.min()
        val dates = remaining.filterValues { it == first }.keys.sorted()
        val next = remaining.values.filter { it > first }.min()
        assertEquals(first, alarm.next(after, zone))
        assertEquals(first, alarm.next(first - 1, zone))
        val calendar = listOf(alarm).weekAhead(after, zone).values.flatten()
        assertEquals(first, calendar.minOf { it.at })
        assertEquals(dates.size, calendar.count { it.at == first })
        val consumed = requireNotNull(alarm.consumed(first, zone))
        assertEquals(dates.first().toEpochDay(), consumed.consumedDay)
        assertEquals(next, consumed.next(after, zone))
        val skipped = alarm.skipOccurrence(first, zone)
        assertEquals(dates.first().toEpochDay(), skipped.skipDay)
        assertEquals(dates.getOrNull(1)?.toEpochDay(), skipped.pairedSkipDay)
        assertEquals(next, skipped.next(after, zone))
        assertTrue(skipped.canUndoSkip(after, zone))
        assertEquals(alarm, skipped.undoSkip())
    }
}
