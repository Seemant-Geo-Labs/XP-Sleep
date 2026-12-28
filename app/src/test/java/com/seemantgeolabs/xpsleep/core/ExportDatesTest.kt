package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ExportDatesTest {
    private val utc = ExportDates(ZoneId.of("UTC"))
    private val newYork = ExportDates(ZoneId.of("America/New_York"))
    private fun instant(value: String) = Instant.parse(value).toEpochMilli()

    @Test fun localSpellingsUseTheRecordingZoneAndPreserveSeconds() {
        val expected = instant("2026-01-05T04:02:09Z")
        for (text in listOf("4.1.2026 23:02:09", "4. 1. 2026.  23:02:09", "2026-01-04 23:02:09",
                "4/1/2026 23:02:09", "1/4/2026 11:02:09 PM", "2026-01-04T23:02:09-05:00")) {
            assertEquals(text, expected, newYork.start("", text))
        }
        assertEquals(expected - 9000, newYork.start("", "4.1.2026 23:02"))
        for (text in listOf("2026-02-29 7:00", "5.1.2026 24:00", "tomorrow", "")) {
            assertThrows(IllegalArgumentException::class.java) { utc.start("", text) }
            assertNull(utc.scheduled(text, expected))
        }
    }

    @Test fun numericIdsOnlyOverrideWallTimeWithinTheSameMinuteOfPrecision() {
        val at = instant("2026-12-01T23:59:00Z")
        val wall = "1.12.2026 23:59"
        for (offset in listOf(-59_999L, 0, 1, 59_999)) {
            assertEquals(at + offset, utc.start("${at + offset}", wall))
        }
        for (offset in listOf(-MINUTE, MINUTE, DAY)) assertEquals(at, utc.start("${at + offset}", wall))
        assertEquals(at, utc.start("bad id", wall))
        assertEquals(at, utc.start("${at / 1000}", ""))
        assertEquals(at, utc.start("", "$at"))
        assertEquals(at, utc.start("$at", "invalid"))
    }

    @Test fun aRepeatedOrMissingClockHourUsesTheAvailableEvidence() {
        val first = instant("2026-11-01T05:30:00Z")
        val second = first + HOUR
        val wall = "1.11.2026 1:30"
        assertEquals(first, newYork.start("", wall))
        assertEquals(second, newYork.start("$second", wall))
        assertEquals(first, newYork.scheduled(wall, first + 29 * MINUTE))
        assertEquals(second, newYork.scheduled(wall, first + 31 * MINUTE))
        assertEquals(second, newYork.end(first, wall, null))
        assertEquals(first, newYork.end(first - HOUR, wall, 1.0))
        assertEquals(second, newYork.end(first - HOUR, wall, 2.0))
        assertEquals(instant("2026-03-08T07:15:00Z"), newYork.start("", "8.3.2026 02:15"))
    }

    @Test fun aMissingEndNeedsADurationAndExplicitEndsMustFitTheRecording() {
        val start = instant("2026-05-21T09:15:00Z")
        assertEquals(start + 90 * MINUTE, utc.end(start, "", 1.5))
        assertEquals(start + 1000, utc.end(start, "${start + 1000}", null))
        assertEquals(start + MAX_NIGHT, utc.end(start, "${start + MAX_NIGHT}", 1.0))
        for (to in listOf("", "invalid", "${start - 1}", "${start + 999}", "${start + MAX_NIGHT + 1}")) {
            assertThrows(IllegalArgumentException::class.java) { utc.end(start, to, null) }
        }
        assertThrows(IllegalArgumentException::class.java) { utc.end(start, "$start", 2.0) }
    }

    @Test fun durationOnlyDisambiguatesAStartWhenItAlsoFitsTheRecordingLimits() {
        val first = instant("2026-11-01T05:30:00Z")
        val second = first + HOUR
        val wall = "1.11.2026 1:30"
        fun inferred(ms: Long) = newYork.start("", wall, "${second + ms}", ms.toDouble() / HOUR)
        assertEquals(first, inferred(999))
        assertEquals(second, inferred(1000))
        assertEquals(second, inferred(MAX_NIGHT))
        assertEquals(first, inferred(MAX_NIGHT + 1))
        assertEquals(first, newYork.start("", wall, "invalid", 1.0))
    }

    @Test fun scheduledTimesOutsideTheSupportedRangeRemainUnanswered() {
        assertEquals(1_000_000_000_000L, utc.scheduled("1000000000", 0))
        assertEquals(10_000_000_000L, utc.scheduled("10000000000", 0))
        assertEquals(1L, utc.scheduled("1970-01-01T00:00:00.001Z", 0))
        assertEquals(LAST_START, utc.scheduled("$LAST_START", 0))
        for (value in listOf("0", "-1", "999999999", "9999999999", "${LAST_START + 1}",
                "1970-01-01T00:00:00Z", "2100-01-01T00:00:00.001Z")) {
            assertNull(utc.scheduled(value, LAST_START))
        }
    }

    @Test fun anExplicitStopOnTheMinuteOutranksLaterStageLabelsAndEarlierStops() {
        val end = instant("2026-05-21T09:15:00Z")
        val start = end - HOUR
        fun events(stop: Long) = listOf(
            Event(start, EventType.IMPORT, "LIGHT_START:$start"),
            Event(end - 1, EventType.STOP),
            Event(stop, EventType.STOP),
            Event(end + 5000, EventType.IMPORT, "LIGHT_END:${end + 5000}"),
        )
        val wall = "21.5.2026 9:15"
        assertEquals(end, utc.end(start, wall, 1.0, events(end)))
        assertEquals(end + 1, utc.end(start, wall, 1.0, events(end + 1)))
        assertEquals(end + 5000, utc.end(start, wall, 1.0, events(end + MINUTE)))
        assertEquals(end + MINUTE - 1, utc.end(start, wall, 1.0, events(end + MINUTE - 1)))
    }

    @Test fun intervalLabelsCanReachASecondMidnightWithoutRedistributingEarlierSamples() {
        val start = instant("2026-05-21T23:55:00Z")
        val night = Night(start, start + 25 * HOUR + 15_000, zone = "UTC")
        val first = listOf("23:59", "00:08", "23:54", "00:05")
        assertEquals(listOf(240, 780, 86_340, 87_000, 90_015), ExportTimes.boundaries(night, first))
        assertEquals(listOf(0, 240, 780, 86_340, 87_000, 90_015), ExportTimes.boundaries(night, first + "0:55"))
        assertEquals(listOf(240, 780, 86_340, 87_000, 90_000, 90_015), ExportTimes.boundaries(night, first + "0:55:00"))
        assertEquals(LAST_START, utc.start("$LAST_START", ""))
        assertThrows(IllegalArgumentException::class.java) { utc.start("${LAST_START + 1}", "") }
    }
}
