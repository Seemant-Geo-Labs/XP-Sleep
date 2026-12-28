package com.seemantgeolabs.xpsleep.ui

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.assertEquals
import org.junit.Test

class CountdownTest {
    private val alarm = Due(Alarm(), 6 * DAY)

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
