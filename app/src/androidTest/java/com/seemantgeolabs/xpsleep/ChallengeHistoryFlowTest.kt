package com.seemantgeolabs.xpsleep

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class ChallengeHistoryFlowTest : TrackingFixture() {
    private val start = LocalDate.of(2023, 5, 1)
    private val week = SleepGoal(GoalMetric.DURATION, 480, start.toEpochDay(), 7)

    private fun add(index: Int, minutes: Int = 420, nap: Boolean = false): Session {
        val end = start.plusDays(index.toLong()).at(if (nap) 900 else 480, ZoneOffset.UTC)
        val entry = Session(Night(end - minutes * MINUTE, end, zone = "UTC", nap = nap))
        store.save(entry)
        return entry
    }

    @Test fun aPastChallengeSeparatesOverlapsFromMissingDaysAndRecountsAfterAnExclusion() {
        repeat(5) { add(it) }
        add(1, 90, nap = true)
        val overlap = add(4, 180)
        val before = store.open().history
        shortcut("trends")
        waitFor("Sleep challenge")
        tap("Sleep challenge")
        tap("7 days")
        tap("First sleep day")
        chooseDate(start)
        waitFor("May 1, 2023 – May 7, 2023")
        ui.activityRule.scenario.recreate()
        waitFor("May 1, 2023 – May 7, 2023")
        tap("Start challenge")
        waitFor("Too few recorded days")
        assertEquals(week, store.open().prefs.personalGoal)
        waitFor("4 of 7")
        waitFor("1 of 4")
        tap("Day by day")
        waitFor("Overlap")
        ui.onAllNodesWithText("No entry").assertCountEquals(2)
        ui.onAllNodesWithText("1 h short").assertCountEquals(3)
        ui.onNodeWithText("30 min over").assertExists()
        tap("Review overlaps")
        waitFor("Overlapping entries")
        assertEquals(before, store.open().history)
        store.save(overlap.copy(night = overlap.night.copy(excluded = true)), overlap)
        back()
        waitFor("Below target")
        waitFor("5 of 7")
        waitFor("1 of 5")
        waitFor("42 min short")
        ui.onNodeWithText("Review overlaps").assertDoesNotExist()
        ui.onNodeWithText("Overlap").assertDoesNotExist()
        assertEquals(Preferences(personalGoal = week), store.open().prefs)
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun aWaitingChallengeHasNoDailyAverageOrInventedReadings() {
        val today = LocalDate.now()
        val goal = SleepGoal(GoalMetric.BEDTIME, 1380, today.toEpochDay(), 7)
        val history = store.open().history
        val progress = GoalProgress(goal, history, today)
        store.configure { it.copy(personalGoal = goal) }
        waitFor("Sleep challenge")
        tap("Sleep challenge")
        waitFor("Day by day")
        tap("Day by day")
        if (progress.recorded == 0) {
            waitFor("Waiting for your first entry")
            waitFor("No entry")
            ui.onNodeWithText("Daily average").assertDoesNotExist()
            ui.onNodeWithText("Total balance").assertDoesNotExist()
        } else {
            waitFor("Day 1 of 7")
            waitFor("Daily average")
            ui.onNodeWithText("No entry").assertDoesNotExist()
        }
        assertEquals(history, store.open().history)
        assertEquals(goal, store.open().prefs.personalGoal)
    }

    @Test fun bedtimeConflictsNeedReviewBeforeTheyCanCompleteTheChallenge() {
        repeat(5) { add(it, 480) }
        val conflict = add(3, 180)
        val goal = week.copy(metric = GoalMetric.BEDTIME, target = 0)
        store.configure { it.copy(personalGoal = goal) }
        waitFor("Sleep challenge")
        tap("Sleep challenge")
        waitFor("Too few recorded days")
        waitFor("4 of 7")
        tap("Day by day")
        waitFor("Overlap")
        ui.onAllNodesWithText("No entry").assertCountEquals(2)
        ui.activityRule.scenario.recreate()
        waitFor("Review overlaps")
        tap("Review overlaps")
        waitFor("Overlapping entries")
        store.save(conflict.copy(night = conflict.night.copy(excluded = true)), conflict)
        back()
        waitFor("You reached your target")
        waitFor("5 of 7")
        waitFor("5 of 5")
        ui.onNodeWithText("Review overlaps").assertDoesNotExist()
        assertEquals(goal, store.open().prefs.personalGoal)
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun aCurrentChallengeWithOnlyConflictsShowsTheReviewActionAndNoAverage() {
        val today = LocalDate.now()
        val end = today.at(480, ZoneOffset.UTC)
        val entries = listOf(240, 360).map { Session(Night(end - it * MINUTE, end, zone = "UTC")) }
        entries.forEach { store.save(it) }
        val goal = SleepGoal(GoalMetric.BEDTIME, 120, today.toEpochDay(), 7)
        store.configure { it.copy(personalGoal = goal) }
        waitFor("Sleep challenge")
        tap("Sleep challenge")
        waitFor("Check overlapping entries")
        waitFor("Review overlaps")
        waitFor("0 of 7")
        tap("Day by day")
        waitFor("Overlap")
        ui.onNodeWithText("No entry").assertDoesNotExist()
        ui.onNodeWithText("Daily average").assertDoesNotExist()
        ui.onNodeWithText("Total balance").assertDoesNotExist()
        assertTrue(entries.all { it == store.session(it.night.id) })
    }
}
