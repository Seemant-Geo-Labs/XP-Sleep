package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class JournalTimeTest {
    private val newYork = ZoneId.of("America/New_York")
    private val november = LocalDate.of(2026, 11, 1)
    private val first = instant("2026-11-01T05:30:00Z")
    private val second = first + HOUR
    private fun instant(value: String) = Instant.parse(value).toEpochMilli()

    @Test fun confirmingTheDisplayedMinuteKeepsEveryMillisecondOfEitherOccurrence() {
        for (base in listOf(first, second)) {
            for (ms in listOf(0L, 1L, 999L, 1000L, 59_999L)) {
                val at = base + ms
                val clock = at.local(newYork)
                assertTrue(clock.repeatedTime)
                assertEquals(at, clock.editJournalTime(november, 90))
                assertEquals(base + MINUTE, clock.editJournalTime(november, 91))
                assertEquals(base - MINUTE, clock.editJournalTime(november, 89))
            }
        }
    }

    @Test fun trimmingTheSecondHourKeepsReadingsAndClipsFromTheFirstHour() {
        val run = Running(first, Preferences(), zone = newYork.id)
        val readings = List(90) { Sample(first + it * MINUTE, 60, Phase.QUIET, movement = it) }
        val clip = Event(first + 15 * MINUTE, EventType.TALK, clip = "recording")
        val saved = Analysis.finish(run, second + 30 * MINUTE, readings, listOf(clip))
        val end = requireNotNull(saved.night.end.local(newYork).editJournalTime(november, 95))
        val edit = JournalEdit(saved, saved.night.copy(end = end), 0)
        assertTrue(edit.trimming)
        assertTrue(edit.removedClips.isEmpty())
        val changed = edit.save("", second + HOUR)
        assertEquals(second + 5 * MINUTE, changed.night.end)
        assertEquals(65 * 60, changed.night.sleepSec)
        assertEquals(readings.take(65), changed.samples)
        assertEquals(listOf(clip), changed.events)
    }

    @Test fun changingTheDateKeepsTheCurrentOffsetWhenPossibleAndUsesTheNewOneOtherwise() {
        val before = november.minusDays(1)
        val after = november.plusDays(1)
        val previous = before.at(90, newYork)
        val next = after.at(90, newYork)
        assertEquals(first, previous.local(newYork).editJournalTime(november, 90))
        assertEquals(second, next.local(newYork).editJournalTime(november, 90))
        assertEquals(previous, second.local(newYork).editJournalTime(before, 90))
        assertEquals(next, first.local(newYork).editJournalTime(after, 90))
        assertEquals(first - 31 * MINUTE, second.local(newYork).editJournalTime(november, 59))
        assertEquals(second + 30 * MINUTE, first.local(newYork).editJournalTime(november, 120))
        assertNull(previous.local(newYork).editJournalTime(LocalDate.of(2026, 3, 8), 150))
    }

    @Test fun thePickerRequiresConfirmationForSkippedMinutesIncludingThirtyMinuteAndWholeDayGaps() {
        fun skipped(day: String, name: String, range: IntRange, length: Int) {
            val zone = ZoneId.of(name)
            val date = LocalDate.parse(day)
            val local = date.minusDays(1).at(0, zone).local(zone)
            val start = date.atStartOfDay()
            for (minute in range) {
                assertNull(local.editJournalTime(date, minute))
                assertEquals(start.plusMinutes((minute + length).toLong()), date.at(minute, zone).local(zone).toLocalDateTime())
            }
            for (minute in listOf(range.first - 1, range.last + 1)) {
                val valid = start.plusMinutes(minute.toLong())
                assertEquals(valid.atZone(zone).toInstant().toEpochMilli(),
                    local.editJournalTime(valid.toLocalDate(), valid.toLocalTime().minutes()))
            }
        }
        skipped("2026-03-08", newYork.id, 120..179, 60)
        skipped("2026-10-04", "Australia/Lord_Howe", 120..149, 30)
        skipped("2011-12-30", "Pacific/Apia", 0..1439, 1440)
    }

    @Test fun theTwoChoicesOnLordHoweAreThirtyMinutesApartAndKeepTheOriginalSeconds() {
        val zone = ZoneId.of("Australia/Lord_Howe")
        val at = instant("2026-04-04T14:45:45.678Z")
        val early = at.local(zone)
        val late = (at + 30 * MINUTE).local(zone)
        assertEquals(early.toLocalDateTime(), late.toLocalDateTime())
        assertEquals(early, late.withEarlierOffsetAtOverlap())
        assertEquals(late, early.withLaterOffsetAtOverlap())
        for (local in listOf(early, late)) {
            val adjusted = requireNotNull(local.editJournalTime(local.toLocalDate(), 106))
            assertEquals(local.withMinute(46).withSecond(0).withNano(0), adjusted.local(zone))
        }
    }
}
