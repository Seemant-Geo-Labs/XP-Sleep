package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class TrendsTest {
    private val zone = ZoneId.of("America/New_York")
    private val dates = ReportOptions(sleepDay = SleepDay(720, endDate = true))

    private fun overnight(day: LocalDate) =
        Night(day.minusDays(1).at(23 * 60 + 30, zone), day.at(7 * 60 + 30, zone), zone = zone.id)

    @Test fun theSameClockTimesGiveSevenOrNineHoursAndTheNapSelectsTheWholeDay() {
        for ((day, hours, midpoint) in listOf(
            Triple(LocalDate.of(2026, 3, 8), 7, 240),
            Triple(LocalDate.of(2026, 11, 1), 9, 180),
        )) {
            val main = overnight(day)
            val nap = Night(main.end + 2 * HOUR, main.end + 3 * HOUR, zone = zone.id, nap = true, tags = listOf("Tea"))
            val excluded = main.copy(id = newId(), excluded = true, tags = listOf("Trip"))
            val index = JournalDays(listOf(nap, excluded, main), dates.sleepDay)
            val selected = Trends(index, 480, 2, day, dates, "tea")
            val minutes = (hours + 1) * 60
            assertEquals(listOf(main), selected.nights)
            assertEquals(1, selected.logged.single().naps)
            assertEquals(minutes, selected.average)
            assertEquals(0, selected.debt)
            assertEquals(minutes - 480, selected.surplus)
            assertEquals(1, selected.met)
            assertEquals(1410, selected.bedtime)
            assertEquals(450, selected.wake)
            assertEquals(midpoint, selected.midpoint)
            assertEquals(listOf(null, minutes.toDouble()), TrendSeries(selected, TrendMetric.SLEEP).values)
            assertEquals(listOf(null, hours * 3600.0), TrendSeries(selected, TrendMetric.IN_BED).values)
            assertEquals(listOf(null, minutes), selected.diary().rows.map { it.minutes })
            assertTrue(Trends(index, 480, 2, day, dates, "Trip").logged.isEmpty())
        }
    }

    @Test fun onlyMeasuredZeroRestContributesDebtEvenWhenTheMissingDayHasTheSameTag() {
        val date = LocalDate.of(2026, 11, 1)
        val measured = overnight(date).copy(source = Source.TRACKED, tags = listOf("Read"), sleepSec = 0, awakeCount = 0)
        val settling = overnight(date.minusDays(1)).copy(source = Source.TRACKED, tags = listOf("READ"), sleepSec = 0)
        val index = JournalDays(listOf(settling, measured), dates.sleepDay)
        val data = Trends(index, 480, 2, date, dates, "read")
        assertEquals(listOf(measured), data.nights)
        assertEquals(listOf(null, 0), data.diary().rows.map { it.minutes })
        assertEquals(0, data.average)
        assertEquals(480, data.debt)
        assertEquals(0, data.met)
        assertEquals(0, data.score)
        assertEquals(listOf(null, 0.0), TrendSeries(data, TrendMetric.AWAKENINGS).values)
    }
}
