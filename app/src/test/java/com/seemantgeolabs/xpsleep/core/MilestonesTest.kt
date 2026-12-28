package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class MilestonesTest {
    private val first = LocalDate.of(2026, 12, 22)
    private fun night(day: Int, length: Int = 480, wake: Int = 420, nap: Boolean = false): Night {
        val end = first.plusDays(day.toLong()).at(wake, ZoneId.of("UTC"))
        return Night(end - length * MINUTE, end, zone = "UTC", nap = nap)
    }

    @Test fun missingFutureExcludedAndOverlappingDaysCannotEarnMilestones() {
        val history = listOf(night(1), night(1, 120), night(0).copy(excluded = true),
            night(2).copy(sleepSec = 0, unknownSec = 480 * 60), night(3))
        val index = JournalDays(history)
        assertTrue(index.hasOverlap(first.plusDays(1)))
        assertFalse(index.hasOverlap(first.plusDays(2)))
        assertTrue(index.through(first.plusDays(2)).isEmpty())
        val results = Milestones(index, 480, first.plusDays(2))
        assertEquals(0, results.logged)
        assertEquals(1, results.next)
        assertNull(results.first)
        assertNull(results.latest)
        assertNull(results.recorded)
        assertNull(results.onTarget)
        assertNull(results.routine)
        assertNull(JournalDays(emptyList()).first)
    }

    @Test fun longestStreaksFollowAdjacentWakeDatesAndTiesFavorTheMostRecent() {
        val dates = listOf(0, 1, 2, 4, 5, 6).map { night(it, if (it == 2 || it == 6) 450 else 480) }
        val index = JournalDays(dates.reversed())
        val end = first.plusDays(6)
        val results = Milestones(index, 480, end)
        assertEquals(6, results.logged)
        assertEquals(7, results.next)
        assertEquals(4, results.goals)
        assertEquals(480, results.goal)
        assertEquals(first, results.first)
        assertEquals(end, results.latest)
        assertEquals(Streak(first.plusDays(4), end), results.recorded)
        assertEquals(Streak(first.plusDays(4), end.minusDays(1)), results.onTarget)
        assertEquals(Streak(first.plusDays(4), end), results.routine)
        assertEquals(3, results.routine?.length)
        assertEquals(2, index.through(end).longestRun(480))
        assertEquals(0, index.through(end).longestRun(481))
        val changed = listOf(night(0), night(1, wake = 451), night(2, wake = 482))
        assertNull(Milestones(JournalDays(changed), 480, end).routine)
    }

    @Test fun contributionsCountDatesOnceAndIncludeConfirmedNaps() {
        val morning = night(0, 400).copy(source = Source.TRACKED, tags = listOf("Tea"), rating = 4.0, dream = "Fog")
        val afternoon = night(0, 80, 900, true).copy(source = Source.TRACKED, tags = listOf("tea"), rating = 5.0, dream = "Snow")
        val second = night(1, 20, 800, true)
        val third = night(2, 500)
        val data = Milestones(JournalDays(listOf(morning, afternoon, second, third)), 480, first.plusDays(2))
        assertEquals(2, data.goals)
        assertEquals(3, data.logged)
        assertEquals(3, data.recorded?.length)
        assertNull(data.routine)
        assertEquals(1, data.onTarget?.length)
        assertEquals(1, data.tagged)
        assertEquals(1, data.rated)
        assertEquals(1, data.tracked)
        assertEquals(1, data.dreams)
    }

    @Test fun milestonesAdvanceAcrossYearBoundariesAndAfterAFullYear() {
        val dates = JournalDays(List(730) { night(it) })
        val targets = listOf(1, 7, 14, 30, 60, 100, 180, 365, 730, 1095)
        for ((length, target) in targets.zipWithNext()) {
            val data = Milestones(dates, 480, first.plusDays(length - 1L))
            assertEquals(length, data.logged)
            assertEquals(length, data.recorded?.length)
            assertEquals(length, data.onTarget?.length)
            assertEquals(target, data.next)
        }
    }

    @Test fun aTagSelectsWholeWakeDatesForChartsDebtBalanceAndComparisons() {
        val main = night(0, 430).copy(avgBpm = 60, tags = listOf("Reading"))
        val nap = night(0, 20, 800, true).copy(tags = listOf("TEA"))
        val second = night(1, 510).copy(tags = listOf("tea", "walking"))
        val third = night(2, 360).copy(tags = listOf("late tea"))
        val ignored = night(3).copy(excluded = true, tags = listOf("Hidden"))
        val index = JournalDays(listOf(main, nap, second, third, ignored))
        val data = Trends(index, 480, 4, first.plusDays(3), ReportOptions(), "Tea")
        assertEquals(listOf("late tea", "Reading", "TEA", "walking"), index.tags)
        assertEquals("Tea", data.tag)
        assertEquals(listOf(main, nap), data.calendar.first().nights)
        assertEquals(listOf(main, second), data.nights)
        assertEquals(480, data.average)
        assertEquals(30, data.debt)
        assertEquals(30, data.surplus)
        assertEquals(1, data.met)
        assertEquals(listOf(450.0, 510.0, null, null), TrendSeries(data, TrendMetric.SLEEP).values)
        assertEquals(listOf(60.0, null, null, null), TrendSeries(data, TrendMetric.PULSE).values)
        assertEquals(150, Trends(index, 480, 4, first.plusDays(3), ReportOptions()).debt)
        assertTrue(Trends(index, 480, 4, first.plusDays(3), ReportOptions(), "Hidden").logged.isEmpty())
    }

    @Test fun tagsCannotHideAnOverlapAndRecheckingAfterAnEditRestoresTheDay() {
        val entry = night(0).copy(tags = listOf("Ski"))
        val other = night(0, 30, 400)
        val index = JournalDays(listOf(entry, other))
        fun matches(tag: String?) = Trends(index, 480, 1, first, ReportOptions(), tag)
        assertEquals(setOf(first), matches("ski").overlapDates)
        assertTrue(matches("other").overlapDates.isEmpty())
        assertTrue(matches(null).logged.isEmpty())
        assertTrue(matches("ski").logged.isEmpty())
        val edited = JournalDays(listOf(entry, other.copy(excluded = true)))
        assertEquals(1, Milestones(edited, 480, first).logged)
        assertEquals(entry, Trends(edited, 480, 1, first, ReportOptions(), "ski").logged.single().main)
    }

    @Test fun restartingUsesTheNextWakeDateAndPreservesTargetAndHistory() {
        val goal = SleepGoal(GoalMetric.BEDTIME, 1380, first.toEpochDay(), 7, "Earlier start")
        val day = first.plusDays(10)
        val next = goal.restart(day)
        assertEquals(day.plusDays(1), next.from)
        assertEquals(goal.copy(firstDay = day.toEpochDay() + 1), next)
        assertEquals(day.plusDays(7), next.until)
        assertEquals(GoalState.UPCOMING, GoalProgress(next, listOf(night(0)), day).state)
        assertEquals(1, GoalProgress(goal, listOf(night(0)), day).recorded)
        assertThrows(IllegalArgumentException::class.java) { goal.restart(LocalDate.ofEpochDay(47_500)) }
    }
}
