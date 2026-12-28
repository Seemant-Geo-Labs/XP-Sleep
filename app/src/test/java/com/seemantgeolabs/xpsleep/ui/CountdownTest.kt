package com.seemantgeolabs.xpsleep.ui

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.assertEquals
import org.junit.Test

class CountdownTest {
    private val alarm = Due(Alarm(), 6 * DAY)

    @Test fun wholeMinutesKeepTheirSignAndSwitchUnitsAtExactlyOneHour() {
        val expected = listOf(0 to "0 min", 1 to "1 min", 59 to "59 min", 60 to "1 h",
            61 to "1 h 1 min", 120 to "2 h", 1439 to "23 h 59 min", 1440 to "24 h", 2880 to "48 h")
        for ((minutes, label) in expected) {
            assertEquals(label, minutesText(minutes))
            if (minutes > 0) {
                assertEquals("−$label", minutesText(-minutes))
                assertEquals(label, secondsText(minutes * 60 + 59))
            }
        }
        assertEquals("0 s", secondsText(0))
        assertEquals("59 s", secondsText(59))
        assertEquals("1 min", secondsText(60))
        assertEquals("1 h", secondsText(3600))
    }

    @Test fun elapsedLabelsKeepCountingAfterMidnightAndIgnorePartialSeconds() {
        assertEquals("00:00:00", elapsed(-1000))
        assertEquals("00:00:00", elapsed(999))
        assertEquals("00:00:01", elapsed(1000))
        assertEquals("00:59:59", elapsed(HOUR - 1))
        assertEquals("23:59:59", elapsed(DAY - 1))
        assertEquals("24:00:00", elapsed(DAY))
        assertEquals("25:02:03", elapsed(DAY + HOUR + 2 * MINUTE + 3999))
        assertEquals("48:00:00", elapsed(MAX_NIGHT))
    }

    @Test fun theSameCountdownWorksForImminentAndDistantAlarms() {
        assertEquals("Alarm due now", alarm.countdown(alarm.at + 100))
        assertEquals("Next alarm due now", alarm.countdown(alarm.at, "Next alarm"))
        assertEquals("Alarm in 1 min", alarm.countdown(alarm.at - 1))
        assertEquals("Alarm in 1 h 1 min", alarm.countdown(alarm.at - HOUR - 1))
        assertEquals("Alarm in 1 day", alarm.countdown(alarm.at - DAY))
        assertEquals("Next alarm in 1 day 2 h", alarm.countdown(alarm.at - DAY - 2 * HOUR, "Next alarm"))
        assertEquals("Alarm in 2 days 1 h 5 min", alarm.countdown(alarm.at - 2 * DAY - 65 * MINUTE))
        assertEquals("Alarm in 6 days", alarm.countdown(0))
    }
}
