package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class MainSleepTest {
    private val date = LocalDate.of(2026, 5, 2)
    private val bedtime = SleepGoal(GoalMetric.BEDTIME, 23 * 60, date.toEpochDay(), 7)
    private val duration = bedtime.copy(metric = GoalMetric.DURATION, target = 480)
    private val end = date.at(420, ZoneOffset.UTC)
    private val night = Night(end - 8 * HOUR, end, zone = "UTC", rating = 4.0, avgBpm = 60)

    private fun progress(entries: List<Night>, goal: SleepGoal = bedtime) =
        GoalProgress(goal, entries, date.plusDays(7))

    @Test fun twoOverlappingNightsCannotDecideTheBedtimeChallengeByImportOrder() {
        val later = night.copy(id = newId(), start = night.start + HOUR, end = end + HOUR)
        for (entries in listOf(listOf(night, later), listOf(later, night))) {
            val challenge = progress(entries)
            assertEquals(1, challenge.conflicts)
            assertEquals(GoalDay(date, null, conflict = true), challenge.days.first())
            assertEquals(0, challenge.recorded)
            assertEquals(0, challenge.onTarget)
            assertNull(challenge.dailyChangeSec)
            assertEquals(setOf(date), Trends(entries, 480, 1, date).overlapDates)
        }
        val early = progress(listOf(night, later.copy(excluded = true)))
        assertEquals(0, early.conflicts)
        assertEquals(0L, early.dailyChangeSec)
        assertEquals(1, early.onTarget)
        val late = progress(listOf(night.copy(excluded = true), later))
        assertEquals(-HOUR / 1000, late.dailyChangeSec)
        assertEquals(0, late.onTarget)
    }

    @Test fun oneConflictingDayCannotSupplyTheFifthDayOfASevenDayChallenge() {
        val five = List(5) { night.copy(id = newId(), start = night.start + it * DAY, end = end + it * DAY) }
        val duplicate = night.copy(id = newId(), start = night.start + 15 * MINUTE, sleepSec = night.sleepSec - 900)
        for (goal in listOf(bedtime, duration)) {
            val count = progress(five + duplicate, goal)
            assertEquals(4, count.recorded)
            assertEquals(4, count.onTarget)
            assertEquals(GoalState.INCOMPLETE, count.state)
            val reviewed = progress(five + duplicate.copy(excluded = true), goal)
            assertEquals(5, reviewed.recorded)
            assertEquals(GoalState.REACHED, reviewed.state)
        }
    }

    @Test fun anOverlapOnTheOtherSideOfACutoffStillNeedsReview() {
        val other = Night(night.start - HOUR, night.start + MINUTE, zone = "UTC")
        val history = listOf(night, other)
        assertEquals(date.minusDays(1), other.date)
        val goal = bedtime.copy(firstDay = other.date.toEpochDay())
        val recorded = progress(history, goal)
        assertEquals(2, recorded.conflicts)
        assertEquals(listOf(other.date, date), recorded.days.filter { it.conflict }.map { it.date })
        val before = GoalProgress(goal, history, other.date)
        assertEquals(1, before.conflicts)
        assertEquals(GoalDay(date, null), before.days[1])
        assertEquals(1, progress(history).conflicts)
        val shifted = GoalProgress(goal, history, date, SleepDay(12 * 60))
        assertEquals(1, shifted.conflicts)
        assertEquals(GoalDay(other.date, null, conflict = true), shifted.days.first())
    }

    @Test fun bedtimeIgnoresNapsEvenWhenOneOverlapsTheNight() {
        val nap = Night(end - HOUR, end, zone = "UTC", nap = true)
        val all = listOf(night, nap)
        assertEquals(1, progress(all, duration).conflicts)
        assertEquals(0, progress(all).conflicts)
        assertEquals(0L, progress(all).dailyChangeSec)
        assertEquals(0, progress(listOf(nap)).recorded)
        assertEquals(0, progress(all + nap.copy(id = newId())).conflicts)
        assertEquals(0, progress(all + nap.copy(id = newId(), nap = false, unknownSec = 3600, sleepSec = 0)).conflicts)
    }

    @Test fun equallyLongSeparateNightsUseTheLaterWakeTimeInEveryComparison() {
        val later = Night(end + HOUR, end + 9 * HOUR, zone = "UTC", rating = 2.0, avgBpm = 80)
        val others = (1..2).map { later.copy(id = newId(), start = later.start + it * DAY, end = later.end + it * DAY) }
        val today = later.copy(id = newId(), start = later.start + 3 * DAY, end = later.end + 3 * DAY)
        for (entries in listOf(listOf(night, later), listOf(later, night))) {
            val day = Trends(entries, 480, 1, date)
            assertEquals(later, day.calendar.single().main)
            assertEquals(960, day.average)
            assertEquals(80, day.pulse)
            assertEquals(2.0, requireNotNull(day.rating), 0.0)
            assertEquals(-9 * HOUR / 1000, progress(entries).dailyChangeSec)
            assertEquals(0, JournalDays(others + entries).morning(today)?.pulseChange)
            assertEquals(0, MorningComparison.of(today, others + entries)?.pulseChange)
            assertEquals(0, MorningComparison.of(today, others + entries)?.bedShiftMin)
        }
    }
}
