package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

class InsightsTest {
    private val zone = ZoneId.of("UTC")
    private val sunday = LocalDate.of(2026, 12, 27)

    private fun night(index: Int, length: Int = 480, waking: Int = 420, nap: Boolean = false): Night {
        val end = sunday.plusDays(index.toLong()).at(waking, zone)
        return Night(end - length * MINUTE, end, zone = zone.id, nap = nap)
    }

    @Test fun emptyAndUnmeasuredDaysContributeNoSleepOrDebt() {
        for (nights in listOf(emptyList(), listOf(night(0).copy(sleepSec = 0, unknownSec = 8 * 3600)), listOf(night(-7), night(1)))) {
            val data = Trends(nights, 480, 7, sunday)
            assertEquals(7, data.calendar.size)
            assertEquals(sunday.minusDays(6), data.start)
            assertNull(data.average)
            assertEquals(0, data.debt)
            assertNull(data.jetLag)
            assertNull(data.midpoint)
            assertTrue(data.tags.isEmpty())
            assertEquals(0, data.logged.longestRun(480))
            for (metric in TrendMetric.entries) {
                val series = TrendSeries(data, metric)
                assertNull(series.average)
                assertEquals(0, series.latest)
                assertTrue(series.values.all { it == null })
            }
        }
        for (days in listOf(0, 367)) {
            assertThrows(IllegalArgumentException::class.java) { Trends(emptyList(), 480, days, sunday) }
        }
        for (goal in listOf(0, 1441)) {
            assertThrows(IllegalArgumentException::class.java) { Trends(emptyList(), goal, 1, sunday) }
        }
        assertEquals(366, Trends(emptyList(), 1440, 366, sunday).calendar.size)
        val current = Trends(emptyList(), 1, 1)
        assertEquals(current.until, current.start)
        assertEquals(1, current.goal)
        assertThrows(IllegalArgumentException::class.java) { Trends(emptyList(), 1, 1, sunday, ReportOptions(101)) }
    }

    @Test fun scaleUsesTheSameMarginAboveAndBelowTheObservedRangeAcrossMidnight() {
        val data = Trends(listOf(night(-1, 460), night(0, 440)), 480, 2, sunday)
        val series = TrendSeries(data, TrendMetric.BED)
        assertEquals(1410.0, series.average)
        assertEquals(0f, series.scale(1398.0), 0.0001f)
        assertEquals(1f / 12, series.scale(1400.0), 0.0001f)
        assertEquals(11f / 12, series.scale(1420.0), 0.0001f)
        assertEquals(1f, series.scale(1422.0), 0.0001f)
        assertEquals(1f, series.scale(3.0), 0.0001f)
        assertTrue(series.connected(1439.0, 0.0))
        assertFalse(series.connected(689.0, 690.0))
        val later = PeriodMean(3, 10.0)
        val earlier = PeriodMean(7, 1430.0)
        assertEquals(20.0, TrendMetric.BED.difference(later, earlier), 0.0)
        assertEquals(-20.0, TrendMetric.BED.difference(earlier, later), 0.0)
        assertEquals(-1420.0, TrendMetric.SLEEP.difference(later, earlier), 0.0)
    }

    @Test fun napsAddToTheDayButDoNotDisplaceTheLongestNightsTimesAndMeasurements() {
        val n = night(0, 420, 450).copy(latencySec = 130, awakeCount = 3, noiseDb = -42, avgBpm = 65,
            avgBreaths = 14, avgOxygen = 96, rating = 4.25, snoreSec = 178, sleepSec = 6 * 3600,
            avgRmssd = 46, avgLux = 8)
        val short = night(0, 10, 800).copy(avgBpm = 91, snoreSec = 20, rating = 1.0)
        val nap = night(0, 20, 900, true).copy(avgBpm = 75, snoreSec = 600, rating = 5.0)
        val data = Trends(listOf(short, n, nap), 480, 1, sunday)
        val day = data.logged.single()
        assertEquals(390, day.minutes)
        assertEquals(1, day.naps)
        assertEquals(n, day.main)
        assertEquals(90, data.debt)
        assertEquals(65, data.pulse)
        assertEquals(178, data.snoreSec)
        assertEquals(78, data.score)
        assertEquals(86, data.efficiency)
        assertEquals(listOf(n), data.nights)
        assertEquals(4.25, data.rating!!, 0.0)
        assertEquals(30, data.bedtime)
        assertEquals(450, data.wake)
        assertEquals(240, data.midpoint)
        assertNull(data.variationMin)
        val expected = listOf(390.0, 30.0, 450.0, 78.0, 4.25, 86.0, 130.0, 3.0, 178.0,
            65.0, 96.0, 14.0, -42.0, 46.0, 8.0, null, null, null, null, null,
            240.0, 32.0, 420 * 60.0, 60 * 60.0, null, null)
        assertEquals(expected, TrendMetric.entries.map { it.reading(day) })
        val onlyNap = Trends(listOf(nap), 480, 1, sunday)
        assertNull(onlyNap.bedtime)
        assertNull(onlyNap.pulse)
        assertNull(onlyNap.snoreSec)
        assertNull(onlyNap.rating)
        assertNull(onlyNap.efficiency)
        assertNull(onlyNap.score)
        assertEquals(20, onlyNap.average)
        assertEquals(1, onlyNap.calendar.single().naps)
        assertTrue(TrendMetric.entries.drop(1).all { it.reading(onlyNap.calendar.single()) == null })
    }

    @Test fun clockSeriesUnwrapMidnightAndDoNotInventAnAverageForOpposites() {
        val early = night(-2, 490)
        val late = night(0, 470)
        val data = Trends(listOf(early, late), 480, 4, sunday)
        val series = TrendSeries(data, TrendMetric.BED)
        assertEquals(1380.0, series.average!!, 0.001)
        assertEquals(listOf(null, 1370.0, null, 1390.0), series.values)
        assertEquals(10, data.variationMin)
        assertEquals(3, series.latest)
        val midnight = TrendSeries(Trends(listOf(night(-1, 430), night(0, 410)), 480, 2, sunday), TrendMetric.BED)
        assertEquals(0.0, midnight.average!!, 0.001)
        assertTrue(midnight.scale(1430.0) < midnight.scale(10.0))
        assertEquals(0.5f, midnight.scale(0.0), 0.0001f)
        assertEquals(0, data.rhythm.pairs)
        assertNull(Trends.clockMean(listOf(60, 780)))
        val opposed = Trends(listOf(night(-1), night(0, waking = 1140)), 480, 2, sunday)
        assertNull(opposed.variationMin)
        assertNull(TrendSeries(opposed, TrendMetric.WAKE).average)
    }

    @Test fun scatteredShiftsCannotProduceDifferentTypicalTimesInTheSummaryAndChart() {
        val ordinary = night(-1)
        val changing = Trends(listOf(ordinary, night(0, waking = 781)), 480, 2, sunday)
        assertNull(TrendSeries(changing, TrendMetric.BED).average)
        assertNull(changing.bedtime)
        assertNull(changing.wake)
        assertNull(changing.midpoint)
        assertNull(changing.variationMin)
        assertNull(changing.rhythm.freeMidpoint)
        val edge = Trends(listOf(ordinary, night(0, waking = 780)), 480, 2, sunday)
        assertEquals(120, edge.bedtime)
        assertEquals(600, edge.wake)
        assertEquals(360, edge.midpoint)
        assertEquals(180, edge.variationMin)
        assertEquals(360, edge.rhythm.freeMidpoint)
        assertEquals(600.0, TrendSeries(edge, TrendMetric.WAKE).average)
    }

    @Test fun aScatteredWorkweekDoesNotProduceSocialJetLagOrAnAdjustedFreeDayTime() {
        val week = (-6..0).map { night(it, waking = if (it == -5 || it == -3) 970 else 420) }
        val trends = Trends(week, 480, 7, sunday)
        assertEquals(180, trends.rhythm.freeMidpoint)
        assertNull(trends.rhythm.workMidpoint)
        assertNull(trends.rhythm.correctedMidpoint)
        assertNull(trends.jetLag)
        val morning = requireNotNull(JournalDays(week).morning(week.last()))
        assertNull(morning.bedShiftMin)
        assertNull(morning.wakeShiftMin)
        assertEquals(6, morning.count)
        assertEquals(0, morning.durationMin)
    }

    @Test fun allSeriesKeepMissingDataDistinctFromZero() {
        val first = night(-2).copy(noiseDb = -60, snoreSec = 0, awakeCount = 0, rating = 4.0)
        val third = night(0).copy(noiseDb = -30, snoreSec = 300, rating = 3.5)
        val data = Trends(listOf(first, night(-1), third), 420, 3, sunday)
        val hearing = TrendSeries(data, TrendMetric.SOUND)
        assertEquals(listOf(-60.0, null, -30.0), hearing.values)
        assertEquals(-45.0, hearing.reference!!, 0.001)
        assertEquals(0.5f, hearing.scale(-45.0), 0.001f)
        assertEquals(1f, hearing.scale(300.0), 0.0f)
        assertEquals(0f, hearing.scale(-300.0), 0.0f)
        assertEquals(listOf(0.0, null, 300.0), TrendSeries(data, TrendMetric.SNORING).values)
        assertEquals(150.0, TrendSeries(data, TrendMetric.SNORING).average!!, 0.0)
        assertEquals(3.75, TrendSeries(data, TrendMetric.RATING).average!!, 0.0)
        val sleep = TrendSeries(data, TrendMetric.SLEEP)
        assertEquals(420.0, sleep.reference!!, 0.0)
        assertEquals(1f, sleep.scale(480.0), 0.0f)
        assertEquals(0.0, TrendSeries(data, TrendMetric.AWAKENINGS).average!!, 0.0)
        assertEquals(0, TrendSeries(data, TrendMetric.AWAKENINGS).latest)
        assertEquals(3, data.met)
    }

    @Test fun rhythmAccountsForCatchupSleepWithoutCountingMissedDays() {
        val work = (-6..-2).map { night(it, 420) }
        val free = (-1..0).map { night(it, 504, 504) }
        val data = Trends((work + free).reversed(), 420, 7, sunday)
        val rhythm = data.rhythm
        assertEquals(6, rhythm.pairs)
        assertEquals(5, rhythm.consistent)
        assertEquals(210, rhythm.workMidpoint)
        assertEquals(252, rhythm.freeMidpoint)
        assertEquals(222, rhythm.correctedMidpoint)
        assertEquals(42, data.jetLag)
        assertEquals(7, data.logged.longestRun(420))
        assertEquals(2, data.logged.longestRun(421))
        assertEquals(DayOfWeek.entries, data.weekdays.map { it.day })
        assertEquals(420, data.weekdays.first().minutes)
        assertEquals(504, data.weekdays.last().minutes)
        assertEquals(1, data.weekdays.last().count)
        val missing = Trends(work.dropLast(2) + free, 420, 7, sunday)
        assertEquals(3, missing.logged.longestRun(420))
        assertEquals(3, missing.rhythm.pairs)
        assertEquals(3, missing.rhythm.consistent)
        assertNull(Rhythm(work + free.take(1)).correctedMidpoint)
        assertNull(Rhythm(work.take(2) + free).correctedMidpoint)
        assertEquals(210, Rhythm(work + listOf(night(-1, 400, 410), night(0, 400, 410))).correctedMidpoint)
        assertEquals(1, Rhythm(listOf(night(-1), night(0, waking = 450))).consistent)
        assertEquals(0, Rhythm(listOf(night(-1), night(0, waking = 451))).consistent)
        assertEquals(0, Rhythm(listOf(night(-1), night(0, length = 511, waking = 451))).consistent)
    }

    @Test fun aMidnightFreeDayMidpointCanMoveBackIntoThePreviousEvening() {
        val work = (-6..-4).map { night(it, 420, 240) }
        val daysOff = (-1..0).map { night(it, 504, 252) }
        val rhythm = Rhythm(work + daysOff)
        assertEquals(0, rhythm.freeMidpoint)
        assertEquals(30, rhythm.workMidpoint)
        assertEquals(1410, rhythm.correctedMidpoint)
        val threeDaysOff = Rhythm(work + daysOff, freeDays = 112)
        assertEquals(1416, threeDaysOff.correctedMidpoint)
        assertNull(Rhythm(work.drop(1) + daysOff).correctedMidpoint)
        assertNull(Rhythm(work + daysOff.drop(1)).correctedMidpoint)
    }

    @Test fun durationChartLeavesAnHourAboveTheGoalUntilARecordingExceedsThatRange() {
        fun chart(minutes: Int) = TrendSeries(Trends(listOf(night(0, minutes)), 480, 1, sunday), TrendMetric.SLEEP)
        for (minutes in listOf(120, 480, 540)) {
            val data = chart(minutes)
            assertEquals(0f, data.scale(0.0), 0f)
            assertEquals(0.5f, data.scale(270.0), 0f)
            assertEquals(8f / 9, data.scale(480.0), 0.0001f)
            assertEquals(1f, data.scale(540.0), 0f)
        }
        assertEquals(0.8f, chart(600).scale(480.0), 0.0001f)
    }

    @Test fun tagComparisonsUseDistinctNightsAndRequireTwoRatingsPerGroup() {
        val read = night(-3, 480).copy(tags = listOf("Book", "book", "Tea"), rating = 4.0)
        val alsoRead = night(-2, 540).copy(tags = listOf("BOOK"), rating = 5.0)
        val others = listOf(night(-1, 420).copy(rating = 2.0), night(0, 420).copy(rating = 3.0))
        val records = listOf(read, alsoRead) + others
        val tags = Trends(records + night(0, 60, 800, true).copy(tags = listOf("Tea")), 480, 7, sunday).tags
        assertEquals(listOf(TagComparison("Book", 2, 90, 2.0)), tags)
        assertTrue(compareTags(records.dropLast(1)).isEmpty())
        assertTrue(compareTags(records.drop(1)).isEmpty())
        assertNull(compareTags(listOf(read.copy(rating = 0.0), alsoRead) + others).single().differenceRating)
        assertNull(compareTags(records.dropLast(1) + night(0, 420)).single().differenceRating)
    }

    @Test fun travelUsesDepartureDayOffsetsAndShortestRouteAtTheDateLine() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val london = ZoneId.of("Europe/London")
        val winter = sunday.at(720, zone)
        val summer = sunday.minusMonths(6).at(720, zone)
        assertEquals(540, Trends.travelShift(tokyo, winter, london))
        assertEquals(480, Trends.travelShift(tokyo, summer, london))
        assertEquals(-480, Trends.travelShift(london, summer, tokyo))
        assertEquals(0, Trends.travelShift(zone, winter, zone))
        assertEquals(60, Trends.travelShift(ZoneId.of("Pacific/Apia"), winter, ZoneId.of("Etc/GMT+12")))
        assertEquals(-60, Trends.travelShift(ZoneId.of("Etc/GMT+12"), winter, ZoneId.of("Pacific/Apia")))
        assertEquals(-720, Trends.travelShift(ZoneId.of("Etc/GMT-12"), winter, zone))
        assertEquals(-720, Trends.travelShift(ZoneId.of("Etc/GMT+12"), winter, zone))
    }
}
