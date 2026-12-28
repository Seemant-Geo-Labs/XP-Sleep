package com.seemantgeolabs.xpsleep.ui

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.Instant

class JournalLabelsTest {
    private val first = Instant.parse("2026-11-01T05:30:00Z").toEpochMilli()
    private val second = first + HOUR
    private val night = Night(first, second + DAY, zone = "America/New_York")

    @Test fun theOffsetAppearsOnlyForTimesThatCanOccurTwice() {
        assertEquals("01:30 (UTC-04:00)", night.boundaryText(first, true))
        assertEquals("01:30 (UTC-05:00)", night.boundaryText(second, true))
        assertEquals("02:00", night.boundaryText(second + 30 * MINUTE, true))
        val tomorrow = night.date.format(stamp("EEE"))
        assertEquals("$tomorrow 01:30", night.boundaryText(night.end, true))
        assertEquals("$tomorrow 01:29:59", night.boundaryText(night.end - 1, true))
    }

    @Test fun everySecondOfTheRepeatedMinuteHasADistinctLabelInBothClockFormats() {
        for (at in listOf(first, second)) {
            for (use24 in listOf(true, false)) {
                val labels = List(60) { night.boundaryText(at + it * 1000 + 123, use24) }
                assertEquals(60, labels.distinct().size)
                val local = at.local(night.zoneId)
                val am = local.format(stamp("a"))
                val time = if (use24) "01:30" else "1:30"
                val suffix = (if (use24) "" else " $am") + local.alarmOffset()
                assertEquals("$time$suffix", labels.first())
                assertEquals("$time:01$suffix", labels[1])
                assertEquals("$time:59$suffix", labels.last())
                assertEquals("$time:00$suffix", local.timeText(use24, seconds = true))
            }
        }
    }

    @Test fun mixedOffsetLengthsAndZeroOffsetAreReadableInTheRecordingZone() {
        val island = night.copy(zone = "Australia/Lord_Howe")
        val at = Instant.parse("2026-04-04T14:45:30Z").toEpochMilli()
        assertEquals("01:45:30 (UTC+11:00)", at.local(island.zoneId).timeText(true, true))
        assertEquals("01:45:30 (UTC+10:30)", (at + 30 * MINUTE).local(island.zoneId).timeText(true, true))
        val london = night.copy(zone = "Europe/London")
        val end = Instant.parse("2026-10-25T01:30:19Z").toEpochMilli()
        assertEquals("01:30 (UTC)", end.local(london.zoneId).timeText(true))
        assertNotEquals(end.local(london.zoneId).timeText(false), (end - HOUR).local(london.zoneId).timeText(false))
    }
}
