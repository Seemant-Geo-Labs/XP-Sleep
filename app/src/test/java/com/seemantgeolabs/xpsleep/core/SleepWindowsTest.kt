package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SleepWindowsTest {
    private val firstDate = LocalDate.of(2026, 4, 4)
    private val zone = ZoneId.of("Asia/Kolkata")
    private val first = firstDate.at(0, zone)
    private fun night(day: Long = 0, from: Int = -60, to: Int = 420, tag: String = "A") = Night(
        first + day * DAY + from * MINUTE, first + day * DAY + to * MINUTE, zone = zone.id, tags = listOf(tag),
    ).checked()

    @Test fun localClockStartsAtNoonAndWrapsWithoutLosingTime() {
        assertEquals(listOf(ClockSpan(11 * HOUR, 19 * HOUR)), night().clockSpans())
        assertEquals(listOf(ClockSpan(0, 7 * HOUR), ClockSpan(23 * HOUR, DAY)), night().clockSpans(0))
        assertEquals(listOf(ClockSpan(0, HOUR)), night(from = 720, to = 780).clockSpans())
        assertEquals(listOf(ClockSpan(23 * HOUR, DAY)), night(from = 660, to = 720).clockSpans())
        for (length in listOf(1440, 1500, 2880)) {
            assertEquals(listOf(ClockSpan(0, DAY)), night(from = 0, to = length).clockSpans())
        }
        for (origin in listOf(-1, 1440)) {
            assertThrows(IllegalArgumentException::class.java) { night().clockSpans(origin) }
        }
        val tiny = Night(first - 700, first + 300, zone = zone.id)
        assertEquals(listOf(ClockSpan(0, 300), ClockSpan(DAY - 700, DAY)), tiny.clockSpans(0))
    }

    @Test fun clocksSkipAForwardGapAndMergeARepeatedHour() {
        val ny = ZoneId.of("America/New_York")
        fun dst(date: LocalDate) = Night(date.at(30, ny), date.at(270, ny), zone = ny.id).checked()
        val spring = dst(LocalDate.of(2026, 3, 8))
        val autumn = dst(LocalDate.of(2026, 11, 1))
        val normal = dst(LocalDate.of(2026, 11, 2))
        assertEquals(3 * 3600, spring.totalSec)
        assertEquals(5 * 3600, autumn.totalSec)
        assertEquals(listOf(ClockSpan(30 * MINUTE, 2 * HOUR), ClockSpan(3 * HOUR, 270 * MINUTE)), spring.clockSpans(0))
        assertEquals(listOf(ClockSpan(30 * MINUTE, 270 * MINUTE)), autumn.clockSpans(0))
        assertEquals(75, TimingComparison(spring, normal).overlap)
        assertEquals(100, TimingComparison(autumn, normal).overlap)
        assertEquals(0, TimingComparison(spring, normal).shiftSeconds)
    }

    @Test fun aCustomChartOriginWorksOnEitherSideOfTheUnixEpochInLocalTime() {
        val interval = Night(0, 75 * MINUTE, zone = "America/Los_Angeles").checked()
        assertEquals(listOf(ClockSpan(15 * HOUR, 16 * HOUR + 15 * MINUTE)), interval.clockSpans(60))
        val split = listOf(ClockSpan(0, 45 * MINUTE), ClockSpan(DAY - 30 * MINUTE, DAY))
        assertEquals(split, interval.clockSpans(990))
        assertEquals(split, night(from = 960, to = 1035).clockSpans(990))
        assertEquals(listOf(ClockSpan(16 * HOUR + MINUTE, 17 * HOUR + 16 * MINUTE)), interval.clockSpans(1439))
    }

    @Test fun compareOnlyConsecutiveEligibleMainNightsWithinThePeriod() {
        val yesterday = night()
        val short = night(1, 0, 420)
        val nap = night(1, 770, 790).copy(nap = true)
        val records = listOf(yesterday, short, nap, night(2, tag = "B"), night(3), night(5), night(6).copy(nap = true), night(7))
        val all = Trends(records.reversed(), 480, 8, firstDate.plusDays(7))
        assertEquals(listOf(null, 88.0, 88.0, 100.0, null, null, null, null), TrendSeries(all, TrendMetric.OVERLAP).values)
        assertEquals(listOf(null, 1800.0, 1800.0, 0.0, null, null, null, null), TrendSeries(all, TrendMetric.SHIFT).values)
        val filtered = Trends(JournalDays(records), 480, 8, all.until, ReportOptions(), "A")
        assertEquals(listOf(88), filtered.calendar.mapNotNull { it.timing?.overlap })
        assertNull(Trends(records, 480, 1, short.date).logged.single().timing)
        assertNull(Trends(records + short.copy(id = newId()), 480, 2, short.date).calendar.last().timing)
        assertNull(listOf(all.calendar.first(), all.calendar[7]).withTiming().last().timing)
    }

    @Test fun shortClockDistanceAndOverlapCoverShiftWorkAndDisjointRecordings() {
        val shift = TimingComparison(night(from = -5, to = 420), night(1, 5, 421))
        assertEquals(10, shift.bedtime)
        assertEquals(1, shift.wake)
        assertEquals(330, shift.shiftSeconds)
        assertEquals(97, shift.overlap)
        assertEquals(0, TimingComparison(night(), night(1, 420, 840)).overlap)
        assertEquals(0, TimingComparison(night(), night(1, 610, 990)).overlap)
        val narrow = night(1, 710, 790)
        val wide = night(2, 650, 810)
        assertEquals(50, TimingComparison(narrow, wide).overlap)
        assertEquals(50, TimingComparison(wide, narrow).overlap)
    }

    @Test fun otherTrendsUseMeasuredTimeAndTheOnsetClockInTheRecordingZone() {
        val wake = night().copy(sleepSec = 430 * 60, unknownSec = 20 * 60, latencySec = 90)
        val d = Trends(listOf(wake), 480, 1, firstDate).logged.single()
        assertEquals(1381.0, TrendMetric.ONSET.reading(d))
        assertEquals(1800.0, TrendMetric.AWAKE.reading(d))
        assertEquals(28_800.0, TrendMetric.IN_BED.reading(d))
        assertEquals(180.0, TrendMetric.MIDPOINT.reading(d))
        assertNull(TrendMetric.ONSET.reading(d.copy(nights = listOf(night()))))
    }
}
