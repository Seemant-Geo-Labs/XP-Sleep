package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class MovingAverageTest {
    private val first = LocalDate.of(2026, 4, 1)

    private fun night(index: Int, minutes: Int = 480, wake: Int = 420): Night {
        val end = first.plusDays(index.toLong()).at(wake, ZoneOffset.UTC)
        return Night(end - minutes * MINUTE, end, zone = "UTC")
    }

    private fun data(entries: List<Night>, size: Int = 14, tag: String? = null) =
        Trends(JournalDays(entries), 480, size, first.plusDays(size - 1L), ReportOptions(), tag)

    @Test fun eachAverageUsesOnlyTheCalendarWindowEndingOnTheSelectedDay() {
        val nights = (-7..14).map { night(it, 400 + 10 * it) }
        val series = TrendSeries(data(nights), TrendMetric.SLEEP)
        val line = MovingAverage(series, 7)
        assertEquals(4, line.minimum)
        assertEquals(14, line.points.size)
        assertEquals(List<PeriodMean?>(6) { null }, line.points.take(6))
        for (index in 6..13) {
            assertEquals(PeriodMean(7, 400.0 + (index - 3) * 10), line.points[index])
        }
        assertEquals(530.0, series.values.last())
        assertEquals(465.0, series.average)
        assertEquals(480.0, series.reference)
        for (invalid in listOf(-1, 0, 1, 6, 8, 14, 30)) {
            assertThrows(IllegalArgumentException::class.java) { MovingAverage(series, invalid) }
        }
    }

    @Test fun gapsStayEmptyAndZeroCountsAsAReading() {
        val nights = listOf(
            night(0).rated(0.0), night(1).rated(1.0), night(3).rated(4.0),
            night(4).rated(5.0), night(5).rated(null), night(6).rated(null),
            night(7).rated(3.0), night(8).rated(0.0), night(9).rated(3.0).copy(excluded = true),
            night(10).rated(1.0), night(11).rated(4.0), night(12).rated(3.0).copy(nap = true),
        )
        val series = TrendSeries(data(nights), TrendMetric.RATING)
        val line = MovingAverage(series, 7)
        assertNull(line.points[6])
        assertEquals(PeriodMean(4, 3.25), line.points[7])
        assertEquals(PeriodMean(4, 3.0), line.points[8])
        assertNull(line.points[9])
        assertEquals(PeriodMean(4, 2.25), line.points[10])
        assertEquals(PeriodMean(4, 2.0), line.points[11])
        assertNull(line.points[12])
        assertNull(line.points[13])
    }

    @Test fun aMonthRequiresFifteenDifferentDaysAndRespectsTheTagFilter() {
        val nights = (0..30).map {
            night(it).copy(tags = if (it % 2 == 0) listOf("walk") else emptyList(), avgBpm = 60 + it)
        }
        val nap = night(30, 30, 900).copy(nap = true, avgBpm = 150)
        val dates = data(nights + nap, 31, "walk")
        val pulse = MovingAverage(TrendSeries(dates, TrendMetric.PULSE), 30)
        assertEquals(15, pulse.minimum)
        assertTrue(pulse.points.take(30).all { it == null })
        assertEquals(PeriodMean(15, 76.0), pulse.points.last())
        val sleep = MovingAverage(TrendSeries(dates, TrendMetric.SLEEP), 30)
        assertEquals(PeriodMean(15, 482.0), sleep.points.last())
        val sparse = data(nights.filterIndexed { index, _ -> index != 2 } + nap, 31, "walk")
        assertNull(MovingAverage(TrendSeries(sparse, TrendMetric.SLEEP), 30).points.last())
    }

    @Test fun aShortWindowNeverReachesFurtherBackToReplaceAMissingDay() {
        val nights = (0..13).map { night(it).copy(avgBpm = if (it in 7..10) null else 64) }
        val line = MovingAverage(TrendSeries(data(nights), TrendMetric.PULSE), 7)
        assertEquals(PeriodMean(7, 64.0), line.points[6])
        assertTrue(line.points.drop(7).all { it == null })
    }

    @Test fun anExactWindowHasOneResultAndAOneDayShorterRangeHasNone() {
        for (size in listOf(7, 30)) {
            val entries = List(size) { night(it, 360 + 2 * it) }
            val full = TrendSeries(data(entries, size), TrendMetric.SLEEP)
            val short = TrendSeries(data(entries, size - 1), TrendMetric.SLEEP)
            val points = MovingAverage(full, size).points
            assertTrue(points.dropLast(1).all { it == null })
            assertEquals(PeriodMean(size, 359.0 + size), points.last())
            assertThrows(IllegalArgumentException::class.java) { MovingAverage(short, size) }
        }
    }

    @Test fun unrelatedShiftsHaveNoTypicalTimeAndMidnightHasNoArtificialJump() {
        val entries = listOf(0, 1, 2, 6)
        val midnight = entries.map { night(it, if (it < 2) 430 else 410) }
        val times = TrendSeries(data(midnight), TrendMetric.BED)
        assertEquals(PeriodMean(4, 0.0), MovingAverage(times, 7).points[6])
        assertTrue(times.connected(1430.0, 10.0))
        assertFalse(times.connected(719.0, 721.0))
        assertFalse(times.connected(0.0, 720.0))
        val shifts = entries.map { night(it, wake = if (it < 2) 400 else 800) }
        val mixed = TrendSeries(data(shifts), TrendMetric.WAKE)
        assertNull(mixed.average)
        assertNull(MovingAverage(mixed, 7).points[6])
        assertTrue(TrendSeries(data(shifts), TrendMetric.IN_BED).connected(1.0, 9000.0))
    }

    @Test fun pairedLinesKeepIndependentDenominatorsAndPairedMeansStillUseCommonDates() {
        val nights = (0..6).map { night(it, 420 + 10 * it).copy(avgBpm = if (it < 3) null else 60 + it) }
        val dates = data(nights)
        val pair = TrendPair(TrendSeries(dates, TrendMetric.SLEEP), TrendSeries(dates, TrendMetric.PULSE))
        assertEquals(PeriodMean(7, 450.0), MovingAverage(pair.first, 7).points[6])
        assertEquals(PeriodMean(4, 64.5), MovingAverage(pair.second, 7).points[6])
        assertEquals(PeriodMean(4, 465.0), pair.primary)
        assertEquals(PeriodMean(4, 64.5), pair.secondary)
    }
}
