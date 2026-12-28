package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SleepGoalTest {
    private val day = LocalDate.of(2026, 12, 29)
    private val duration = SleepGoal(GoalMetric.DURATION, 480, day.toEpochDay(), 7, "Leave time to read")
    private val bedtime = duration.copy(metric = GoalMetric.BEDTIME, target = 1430)

    private fun log(offset: Int, length: Int, wake: Int = 420, nap: Boolean = false): Night {
        val end = day.plusDays(offset.toLong()).at(wake, ZoneId.of("UTC"))
        return Night(end - length * MINUTE, end, nap = nap, zone = "UTC")
    }

    private fun result(history: List<Night>, today: Int = 7, goal: SleepGoal = duration) =
        GoalProgress(goal, history, day.plusDays(today.toLong()))

    @Test fun challengeChangesRequireTheReviewedTargetAndPreserveUnrelatedEdits() {
        val empty = Preferences(bedtime = 1234)
        val initial = empty.withChallenge(null, duration)
        val edited = initial.withChallenge(duration, bedtime)
        assertEquals(empty.copy(personalGoal = bedtime), edited)
        assertEquals(empty, edited.withChallenge(bedtime, null))
        invalid { initial.withChallenge(null, bedtime) }
        invalid { edited.withChallenge(duration, null) }
        invalid { edited.withChallenge(duration, duration.restart(day)) }
        invalid { empty.withChallenge(duration, bedtime) }
        assertEquals(bedtime, edited.personalGoal)
    }

    @Test fun goalIsSeparateFromScheduleAndSurvivesTheBackupFormat() {
        val prefs = Preferences(goalMin = 420, bedtime = 1380, personalGoal = duration)
        val restored = json.decodeFromString<Preferences>(json.encodeToString(prefs)).checked()
        assertEquals(prefs, restored)
        assertEquals(duration, restored.personalGoal)
        assertNull(json.decodeFromString<Preferences>("{}").personalGoal)
        assertEquals(1380, prefs.bedtime)
        assertEquals(420, prefs.goalMin)
        for (length in listOf(7, 14, 30)) duration.copy(days = length).checked()
        for (length in listOf(0, 1, 13, 365)) invalid { duration.copy(days = length).checked() }
        bounds(60..960) { duration.copy(target = it).checked() }
        bounds(0..1439) { bedtime.copy(target = it).checked() }
        bounds(0..47_500) { duration.copy(firstDay = it.toLong()).checked() }
        duration.copy(reason = "x".repeat(140)).checked()
        invalid { prefs.copy(personalGoal = duration.copy(reason = "x".repeat(141))).checked() }
    }

    @Test fun durationUsesNapsAndOnlyEligibleDatesWithoutAssumingMissingDaysAreZero() {
        val empty = log(2, 500).copy(sleepSec = 0, unknownSec = 500 * 60)
        val entries = listOf(log(-1, 900), log(0, 435), log(0, 15, 780, true), log(1, 510),
            empty, log(2, 120).copy(excluded = true), log(3, 480), log(7, 960))
        val current = result(entries, today = 2)
        assertEquals(GoalState.ACTIVE, current.state)
        assertEquals(3, current.elapsedDays)
        assertEquals(2, current.recorded)
        assertEquals(1, current.onTarget)
        assertEquals(0L, current.balanceSec)
        assertEquals(0L, current.dailyChangeSec)
        assertEquals(listOf(-1800L, 1800L, null, null, null, null, null), current.days.map { it.changeSec })
        assertEquals(day, current.days.first().date)
        assertEquals(day.plusDays(6), current.days.last().date)
        assertEquals(GoalState.INCOMPLETE, result(entries).state)
        assertEquals(3, result(entries).recorded)
    }

    @Test fun bedtimeUsesLongestNightAndTreatsMidnightAsANearbyTime() {
        val nights = listOf(log(0, 450), log(0, 40, 860), log(0, 530, 1200, nap = true),
            log(1, 400), log(2, 12, 750, nap = true), log(3, 430))
        val goal = result(nights, today = 3, goal = bedtime)
        assertEquals(listOf(1200L, -1800L, null, 0L), goal.days.take(4).map { it.changeSec })
        assertEquals(3, goal.recorded)
        assertEquals(2, goal.onTarget)
        assertEquals(-600L, goal.balanceSec)
        assertEquals(-200L, goal.dailyChangeSec)
        val after = result(listOf(log(0, 430)), goal = bedtime.copy(target = 10))
        assertEquals(1200L, after.balanceSec)
    }

    @Test fun missingDaysAreLeftOpenAndOverlappingTotalsNeedReview() {
        val before = result(listOf(log(0, 500)), -1)
        assertEquals(0, before.recorded)
        assertEquals(0, before.elapsedDays)
        assertEquals(GoalState.UPCOMING, before.state)
        assertNull(before.dailyChangeSec)
        val blank = result(emptyList(), 0)
        assertEquals(GoalState.WAITING, blank.state)
        assertEquals(1, blank.elapsedDays)
        assertEquals(0L, blank.balanceSec)
        assertEquals(7, result(emptyList(), 150).elapsedDays)
        val overlap = result(listOf(log(0, 480), log(0, 80, 440), log(1, 480), log(1, 20, 440)))
        assertEquals(1, overlap.recorded)
        assertEquals(1, overlap.conflicts)
        assertNull(overlap.days.first().changeSec)
        assertEquals(1200L, overlap.days[1].changeSec)
    }

    @Test fun fullPeriodNeedsSeventyPercentAndNetBalanceAtLeastZero() {
        for ((period, minimum) in listOf(7 to 5, 14 to 10, 30 to 21)) {
            val goal = duration.copy(days = period)
            val success = List(minimum) { log(it, 480) }
            assertEquals(GoalState.ACTIVE, result(success, period - 1, goal).state)
            val complete = result(success, period, goal)
            assertEquals(minimum, complete.required)
            assertEquals(GoalState.REACHED, complete.state)
            assertEquals(GoalState.INCOMPLETE, result(success.dropLast(1), period, goal).state)
            val close = success.drop(1) + success.first().copy(sleepSec = 480 * 60 - 1)
            assertEquals(GoalState.SHORT, result(close, period, goal).state)
            assertEquals(-1L, result(close, period, goal).balanceSec)
        }
    }

    @Test fun editsAndMissingMeasurementsAffectProgressWithoutChangingHistory() {
        val half = log(0, 500).copy(sleepSec = 250 * 60, unknownSec = 250 * 60)
        val weak = log(1, 500).copy(sleepSec = 250 * 60 - 1, unknownSec = 250 * 60 + 1)
        val tiny = log(2, 1).let { it.copy(end = it.start + 59_000, sleepSec = 59) }
        val before = listOf(half, weak, tiny)
        val progress = result(before, 3)
        assertEquals(1, progress.recorded)
        assertEquals(-230 * 60L, progress.dailyChangeSec)
        assertEquals(0, result(before.map { it.copy(excluded = true) }, 3).recorded)
        assertEquals(1, result(before, 3).recorded)
    }

    @Test fun bedtimeProgressUsesTheLongestMainSleepAndTheRecordedReportingDay() {
        val morning = log(0, 300, 480)
        val evening = log(0, 120, 1140)
        val nap = log(0, 420, 970, nap = true)
        val goal = bedtime.copy(target = 120)
        val before = result(listOf(evening, nap, morning), 0, goal)
        assertEquals(1, before.recorded)
        assertEquals(-3600L, before.balanceSec)
        assertEquals(0, before.onTarget)
        val cutoff = SleepDay(12 * 60, endDate = false)
        val after = GoalProgress(goal, listOf(evening, nap, morning), day, cutoff)
        assertEquals(9 * 3600L, after.balanceSec)
        assertEquals(1, after.onTarget)
        invalid { GoalProgress(goal, emptyList(), day, SleepDay(1440)) }
    }
}
