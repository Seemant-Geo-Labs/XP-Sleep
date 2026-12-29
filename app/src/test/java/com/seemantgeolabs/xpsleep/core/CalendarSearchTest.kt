package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class CalendarSearchTest {
    private val day = LocalDate.of(2026, 12, 30)
    private val zone = ZoneId.of("UTC")

    @Test fun aSearchWithNoRemainingOccurrencesStaysWithinTheSelectedDates() {
        val dates = mutableListOf<LocalDate>()
        val at = day.at(0, zone)
        val end = day.plusDays(3)
        val selected = day.firstAfter(at, -1L..3L) { date ->
            assertTrue("Outside the requested dates: $date", date in day.minusDays(1)..end)
            dates += date
            when {
                date < day -> at - 1
                date == day -> at
                else -> null
            }
        }
        assertNull(selected)
        assertEquals((-1L..3L).map(day::plusDays), dates)
    }

    @Test fun aLateNightExceptionCanBeDeliveredAfterTheNextDatesRegularAlarm() {
        val nuuk = ZoneId.of("America/Nuuk")
        val saturday = LocalDate.of(2026, 3, 28)
        val sunday = saturday.plusDays(1)
        val now = saturday.at(19 * 60, nuuk)
        val rule = Alarm(days = 127, minute = 5).changeDate(saturday, 1439, now, nuuk)
        val first = sunday.at(5, nuuk)
        val last = sunday.at(59, nuuk)
        val week = listOf(rule).weekAhead(now, nuuk).getValue(sunday)
        assertEquals(listOf(first, last), week.map { it.at })
        assertEquals(listOf(null, saturday), week.map { it.shiftedFrom })
        assertEquals(first, rule.next(now, nuuk))
        val remaining = requireNotNull(rule.consumed(first, nuuk))
        assertEquals(last, remaining.next(first, nuuk))
        assertEquals(last, rule.skipOccurrence(first, nuuk).next(now, nuuk))
        assertEquals(sunday.plusDays(1).at(5, nuuk), remaining.consumed(last, nuuk)?.next(now, nuuk))
    }
}
