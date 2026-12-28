package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class TrendComparisonTest {
    private val sunday = LocalDate.of(2026, 12, 27)
    private val zone = ZoneId.of("UTC")

    private fun night(offset: Int, length: Int = 480, wake: Int = 420): Night {
        val end = sunday.plusDays(offset.toLong()).at(wake, zone)
        return Night(end - length * MINUTE, end, zone = zone.id)
    }

    private fun trend(vararg nights: Night) = Trends(nights.toList(), 480, 7, sunday)

    private fun Trends.pair(first: TrendMetric, second: TrendMetric) =
        TrendPair(TrendSeries(this, first), TrendSeries(this, second))

    @Test fun bothDatesMatterForAveragesAndZeroIsARealObservation() {
        val data = trend(
            night(-6).copy(avgBpm = 58).rated(0.0),
            night(-4).copy(avgBpm = 99),
            night(-3).rated(5.0),
            night(-2).copy(avgBpm = 62).rated(4.25),
            night(-1).copy(avgBpm = 75, excluded = true).rated(3.0),
            night(0).copy(avgBpm = 88, nap = true).rated(5.0),
        )
        val pair = data.pair(TrendMetric.RATING, TrendMetric.PULSE)
        assertEquals(2, pair.count)
        assertEquals(PeriodMean(2, 2.125), pair.primary)
        assertEquals(PeriodMean(2, 60.0), pair.secondary)
        assertEquals(listOf(0.0, null, null, 5.0, 4.25, null, null), pair.first.values)
        assertEquals(listOf(58.0, null, 99.0, null, 62.0, null, null), pair.second.values)
        assertNull(pair.earlier(0))
        for (index in 1..4) assertEquals(0, pair.earlier(index))
        for (index in 0..3) assertEquals(4, pair.later(index))
        assertEquals(4, pair.earlier(6))
        assertNull(pair.later(4))
        assertNull(pair.later(5))
    }

    @Test fun mismatchedCalendarsAndDuplicateAxesAreRejected() {
        val a = trend(night(0))
        val b = trend(night(-1))
        val sleep = TrendSeries(a, TrendMetric.SLEEP)
        assertThrows(IllegalArgumentException::class.java) { TrendPair(sleep, TrendSeries(b, TrendMetric.BED)) }
        assertThrows(IllegalArgumentException::class.java) { TrendPair(sleep, TrendSeries(a, TrendMetric.SLEEP)) }
        val none = a.pair(TrendMetric.SLEEP, TrendMetric.RATING)
        assertEquals(0, none.count)
        assertNull(none.earlier(6))
        assertNull(none.later(0))
        assertNull(none.primary)
        assertNull(none.secondary)
        val one = a.pair(TrendMetric.SLEEP, TrendMetric.BED)
        assertEquals(1, one.count)
        assertEquals(6, one.later(5))
        assertNull(one.primary)
        assertNull(one.secondary)
    }

    @Test fun dailySleepAddsNapsButOnlyOnDatesWithBothMeasures() {
        val data = trend(night(-2, 400), night(-2, 20, 800).copy(nap = true),
            night(-1, 60, 800).copy(nap = true), night(0, 480), night(0, 30, 820))
        val pair = data.pair(TrendMetric.SLEEP, TrendMetric.WAKE)
        assertEquals(2, pair.count)
        assertEquals(PeriodMean(2, 465.0), pair.primary)
        assertEquals(PeriodMean(2, 420.0), pair.secondary)
        assertEquals(60.0, pair.first.values[5])
        assertNull(pair.second.values[5])
    }

    @Test fun clocksCrossMidnightAndUnrelatedShiftTimesHaveNoTypicalHour() {
        val together = trend(night(-1, 430), night(0, 410)).pair(TrendMetric.BED, TrendMetric.SLEEP)
        assertEquals(PeriodMean(2, 0.0), together.primary)
        assertEquals(PeriodMean(2, 420.0), together.secondary)
        for (difference in listOf(361, 420, 720)) {
            val data = trend(night(-2), night(0, wake = 420 + difference))
            val pair = data.pair(TrendMetric.SLEEP, TrendMetric.WAKE)
            assertEquals(PeriodMean(2, 480.0), pair.primary)
            assertNull(pair.secondary)
        }
        assertEquals(PeriodMean(2, 180.0), TrendMetric.BED.meanOf(listOf(0.0, 360.0), 2))
    }

    @Test fun clockDifferencesTakeTheShorterRouteAcrossMidnightInEitherDirection() {
        val after = PeriodMean(2, 15.0)
        val before = PeriodMean(3, 1430.0)
        for (metric in listOf(TrendMetric.BED, TrendMetric.WAKE)) {
            assertEquals(25.0, metric.difference(after, before), 0.0)
            assertEquals(-25.0, metric.difference(before, after), 0.0)
            assertEquals(0.0, metric.difference(before, before), 0.0)
            assertEquals(-720.0, metric.difference(after, PeriodMean(2, 735.0)), 0.0)
            assertEquals(-720.0, metric.difference(PeriodMean(2, 735.0), after), 0.0)
        }
        assertEquals(-1415.0, TrendMetric.SLEEP.difference(after, before), 0.0)
    }

    @Test fun tagGroupsUseTheMainNightsEvenWhenTheNapsHaveOtherTags() {
        val walk = listOf("Walk")
        val data = trend(
            night(-6, 420).copy(tags = walk, avgBpm = 58, snoreSec = 0).rated(0.0),
            night(-5, 410).copy(tags = listOf("WALK"), avgBpm = 62, snoreSec = 90).rated(4.5),
            night(-4, 490).copy(avgBpm = 71, snoreSec = 120).rated(3.0),
            night(-3, 480).copy(avgBpm = 69).rated(5.0),
            night(-3, 100, 800).copy(tags = walk, nap = true, avgBpm = 89),
            night(-3, 15, 900).copy(tags = walk, avgBpm = 90),
            night(-2, 180, 850).copy(tags = walk, nap = true, snoreSec = 100),
            night(-1).copy(tags = walk), night(-1, 15, 390), night(0).copy(excluded = true, tags = walk),
        )
        val rows = data.tagReadings("walk").associateBy { it.metric }
        val sleep = rows.getValue(TrendMetric.SLEEP)
        assertEquals(PeriodMean(2, 415.0), sleep.withTag)
        assertEquals(PeriodMean(2, 485.0), sleep.withoutTag)
        assertEquals(-70.0, sleep.difference, 0.0)
        assertEquals(70.0, rows.getValue(TrendMetric.BED).difference, 0.0)
        assertEquals(-10.0, rows.getValue(TrendMetric.PULSE).difference, 0.0)
        assertEquals(-1.75, rows.getValue(TrendMetric.RATING).difference, 0.0)
        assertNull(rows[TrendMetric.SNORING])
        assertTrue(data.tagReadings("unseen").isEmpty())
    }

    @Test fun aSingleTagReadingOnEitherSideCannotSupportAComparison() {
        val tagged = listOf("Outside")
        val only = trend(night(-2).copy(tags = tagged), night(-1), night(0))
        assertTrue(only.tagReadings("Outside").isEmpty())
        val sparse = trend(night(-4).copy(tags = tagged, avgBpm = 58), night(-3).copy(tags = tagged),
            night(-2).copy(avgBpm = 65), night(-1), night(0).copy(avgBpm = 67))
        val rows = sparse.tagReadings("Outside")
        assertFalse(rows.any { it.metric == TrendMetric.PULSE })
        assertEquals(2, rows.first().withTag.count)
        assertEquals(3, rows.first().withoutTag.count)
    }
}
