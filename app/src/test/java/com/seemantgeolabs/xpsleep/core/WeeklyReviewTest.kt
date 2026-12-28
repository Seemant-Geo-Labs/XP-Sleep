package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class WeeklyReviewTest {
    private val day = LocalDate.of(2026, 1, 3)
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun night(offset: Int, minutes: Int = 480, wake: Int = 420): Night {
        val end = day.plusDays(offset.toLong()).at(wake, zone)
        return Night(end - minutes * MINUTE, end, zone = zone.id, rating = 3.0, latencySec = 0, avgBpm = 68,
            wakeHistory = WakeHistory(1, 0, 0, 0), tags = listOf("Walk")).checked()
    }
    private fun review(input: List<Night>, tag: String? = null, options: ReportOptions = ReportOptions()) =
        WeeklyReview(JournalDays(input, options.sleepDay), day, options, tag)

    private val older = (-13..-7).map { night(it) }
    private val recent = (-2..0).map { night(it) }
    private val history = older + recent

    @Test fun validateReportingChoicesEvenWhenThereAreNoNightsToScore() {
        for (free in listOf(0, 127)) {
            assertNull(review(emptyList(), options = ReportOptions(freeDays = free)).focus)
        }
        for (options in listOf(ReportOptions(freeDays = -1), ReportOptions(freeDays = 128),
            ReportOptions(-1), ReportOptions(101))) {
            assertThrows(IllegalArgumentException::class.java) { review(emptyList(), options = options) }
        }
    }

    @Test fun separatePeriodsRespectTheExactMinimumForEachReading() {
        val all = review(history + night(1) + night(-67))
        assertEquals(day.minusDays(66), all.earlierStart)
        assertEquals(day.minusDays(7), all.earlierEnd)
        assertEquals(day.minusDays(6), all.start)
        assertEquals(day, all.until)
        assertEquals(3, all.recentDays)
        assertEquals(7, all.previousDays)
        assertEquals(WeeklyFocus.ROUTINE, all.focus)
        assertEquals(WeeklyChange(TrendMetric.PULSE, PeriodMean(3, 68.0), PeriodMean(7, 68.0)), all.changes[TrendMetric.PULSE])
        assertFalse(TrendMetric.OXYGEN in all.changes)
        assertFalse(TrendMetric.SHIFT in all.changes)
        val extended = review(history + night(-6) + night(-66))
        assertEquals(4, extended.recentDays)
        assertEquals(8, extended.previousDays)
        for (input in listOf(emptyList(), history.dropLast(1), history.drop(1), recent, older)) {
            assertNull(review(input).focus)
            assertTrue(review(input).changes.isEmpty())
        }
        for (index in listOf(0, history.lastIndex)) {
            val missing = history.mapIndexed { i, n -> if (i == index) n.copy(avgBpm = null, rating = 0.0) else n }
            val partial = review(missing)
            assertFalse(TrendMetric.RATING in partial.changes)
            assertFalse(TrendMetric.PULSE in partial.changes)
            assertEquals(WeeklyFocus.ROUTINE, partial.focus)
        }
    }

    @Test fun filtersExcludeWholeDaysWithConflictsAndUseTheLongestMainNight() {
        val conflict = recent.first().copy(id = newId())
        assertEquals(2, review(history + conflict).recentDays)
        val nap = night(0, 30, 850).copy(nap = true, avgBpm = 185, tags = listOf("Study"))
        val extra = night(0, 90, 670).copy(avgBpm = 110)
        val withNaps = history + nap + extra + night(-5, 60, 840).copy(nap = true)
        val all = review(withNaps, "wALK")
        assertEquals(3, all.recentDays)
        assertEquals(520.0, all.changes.getValue(TrendMetric.SLEEP).recent.value, 0.0)
        assertEquals(0.0, all.changes.getValue(TrendMetric.PULSE).difference, 0.0)
        assertEquals(1, review(withNaps, "Study").recentDays)
        assertTrue(review(withNaps, "Study").changes.isEmpty())
        assertEquals(2, review(older + recent.drop(1) + recent.first().copy(excluded = true)).recentDays)
        val timer = recent.first().copy(source = Source.TIMER, sleepSec = 0, unknownSec = 8 * 3600)
        assertEquals(2, review(older + recent.drop(1) + timer).recentDays)
    }

    @Test fun clockAveragesUseTheShortWayAroundMidnightAndDropOpposingShifts() {
        val last = (-2..0).map { night(it, 440, 460) }
        val before = (-13..-7).map { night(it, 480, 460) }
        val result = review(before + last)
        assertEquals(40.0, result.changes.getValue(TrendMetric.BED).difference, 0.0)
        assertEquals(WeeklyFocus.LATER_BEDTIME, result.focus)
        val reverse = review((-13..-7).map { night(it, 440, 460) } + (-2..0).map { night(it, 480, 460) })
        assertEquals(-40.0, reverse.changes.getValue(TrendMetric.BED).difference, 0.0)
        assertEquals(WeeklyFocus.LONGER, reverse.focus)
        val shifts = listOf(night(-6), night(-4), night(-2, wake = 1140))
        for (input in listOf(shifts, shifts + night(0, wake = 1140))) {
            val irregular = review(older + input)
            assertFalse(TrendMetric.BED in irregular.changes)
            assertFalse(TrendMetric.WAKE in irregular.changes)
            assertEquals(WeeklyFocus.ROUTINE, irregular.focus)
        }
    }

    @Test fun changedSchedulesUseTheSameCutoffTagsAndScoreWeightsAsTheSelectedDay() {
        val options = ReportOptions(durationWeight = 0, sleepDay = SleepDay(720))
        val entries = (-13..1).map { night(it).copy(sleepSec = 420 * 60, goalMin = 600) }
        val result = review(entries, options = options)
        assertEquals(7, result.recentDays)
        assertEquals(8, result.previousDays)
        assertEquals(88.0, result.changes.getValue(TrendMetric.SCORE).recent.value, 0.0)
        assertEquals(100.0, result.changes.getValue(TrendMetric.OVERLAP).previous.value, 0.0)
        assertEquals(0.0, result.changes.getValue(TrendMetric.SHIFT).recent.value, 0.0)
        assertThrows(IllegalArgumentException::class.java) { WeeklyReview(JournalDays(entries), day, options) }
        assertThrows(IllegalArgumentException::class.java) { review(entries, options = ReportOptions(101)) }
    }

    @Test fun onlyChangesWithEnoughEvidenceLeadToASuggestion() {
        fun focus(edit: (Night) -> Night) = review(older + recent.map { edit(it).checked() }).focus
        fun Night.less(minutes: Int) = copy(sleepSec = sleepSec - minutes * 60)
        assertEquals(WeeklyFocus.GAPS, focus { it.less(30).copy(unknownSec = 900) })
        assertEquals(WeeklyFocus.GAPS, review(older.map { it.less(30).copy(unknownSec = 901) } + recent).focus)
        assertEquals(WeeklyFocus.SHORTER, focus { it.less(30).copy(unknownSec = 899) })
        assertEquals(WeeklyFocus.EARLIER_MORNING, focus { it.less(30).copy(end = it.end - 30 * MINUTE) })
        assertEquals(WeeklyFocus.LATER_BEDTIME, focus { it.less(30).copy(start = it.start + 30 * MINUTE) })
        assertEquals(WeeklyFocus.SETTLING, focus { it.less(15).copy(latencySec = 900) })
        assertEquals(WeeklyFocus.SNOOZES, focus { it.copy(wakeHistory = WakeHistory(1, 1, 5, 0)) })
        assertEquals(WeeklyFocus.RATING, focus { it.copy(rating = 2.5) })
        assertEquals(WeeklyFocus.RATING, focus { it.copy(rating = 3.5) })
        assertEquals(WeeklyFocus.LONGER, focus { it.copy(start = it.start - 30 * MINUTE, sleepSec = 510 * 60) })
        assertEquals(WeeklyFocus.ROUTINE, focus { it.less(29).copy(rating = 3.49, latencySec = 899,
            wakeHistory = WakeHistory(1, 1, 4, 0)) })
    }
}
