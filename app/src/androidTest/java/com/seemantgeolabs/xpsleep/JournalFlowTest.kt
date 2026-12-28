package com.seemantgeolabs.xpsleep

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.SleepStore
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class JournalFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = SleepStore.get(context)
    private val created = mutableListOf<String>()

    @Before fun before() {
        require(store.open().active == null)
        waitFor("Start sleep tracking")
    }

    @After fun after() {
        created.forEach(store::delete)
    }

    private fun save(session: Session) {
        store.save(session)
        created += session.night.id
    }

    private fun waitFor(text: String) {
        ui.waitUntil(15_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()
    private fun back() = ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }

    @Test fun overlappingEntriesCanBeReviewedAndKeptWithoutDoubleCounting() {
        val at = LocalDate.now().minusDays(2).at(1037)
        val first = Night(at, at + 20 * MINUTE, tags = listOf("Evening rest"))
        val second = Night(at + 10 * MINUTE, at + 25 * MINUTE, tags = listOf("Duplicate rest"))
        save(Session(first))
        save(Session(second))
        ui.onNodeWithText("Trends").performClick()
        waitFor("Review overlaps")
        tap("Review overlaps")
        waitFor("Overlapping entries")
        ui.onNodeWithText("Evening rest").assertExists()
        ui.onNodeWithText("Duplicate rest").performClick()
        waitFor("Edit times, notes and tags")
        ui.onNode(hasText("Trends skip the affected days", substring = true)).assertExists()
        tap("Edit times, notes and tags")
        tap("Include in trends")
        ui.onNode(hasText("Trends skip the affected days", substring = true)).assertDoesNotExist()
        tap("Save changes")
        waitFor("Excluded from trends. You can change this when editing the entry.")
        back()
        waitFor("Overlapping entries")
        ui.onNodeWithText("Duplicate rest").assertDoesNotExist()
        assertEquals(first, store.session(first.id)?.night)
        assertEquals(second.copy(excluded = true), store.session(second.id)?.night)
        assertTrue(first.id !in overlappingIds(store.state.value.history))
    }

    @Test fun sensorChartShowsMissingSignalsAndLeavesGapsSelectable() {
        val at = LocalDate.now().minusDays(31).at(120)
        val samples = listOf(
            Sample(at, 30, Phase.QUIET, movement = 0, bpm = 66),
            Sample(at + 90_000, 30, Phase.QUIET, movement = 2),
        )
        val session = Analysis.finish(Running(at, Preferences()), at + 2 * MINUTE, samples, emptyList())
        save(session)
        ui.runOnUiThread { ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("page", "detail").putExtra("id", session.night.id)) }
        waitFor("Sensor readings")
        ui.onNodeWithText("No readings: Light.").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Readings in 2 of 2 intervals.").assertExists()
        ui.onNodeWithText("No saved intervals for 1 min.").assertExists()
        tap("Pulse")
        waitFor("Readings in 1 of 2 intervals.")
        val slider = ui.onNodeWithContentDescription("Reading time")
        slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(60_000f) }
        waitFor("No reading")
        ui.activityRule.scenario.recreate()
        waitFor("Readings in 1 of 2 intervals.")
        ui.onNodeWithText("No reading").assertExists()
        tap("Motion")
        waitFor("Readings in 2 of 2 intervals.")
        ui.onNodeWithText("No reading").assertDoesNotExist()
    }

    @Test fun oxygenAndBreathComparisonsShareOneTimeAndCanVisitTheExtremes() {
        val at = LocalDate.now().minusDays(31).at(119)
        val samples = listOf(
            Sample(at, 30, Phase.QUIET, oxygen = 98, breaths = 14),
            Sample(at + 30_000, 30, Phase.QUIET, oxygen = 96),
            Sample(at + 90_000, 30, Phase.QUIET, oxygen = 97, breaths = 18),
        )
        val session = Analysis.finish(Running(at, Preferences(motion = false, light = false)),
            at + 2 * MINUTE, samples, emptyList())
        save(session)
        ui.runOnUiThread { ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("page", "detail").putExtra("id", session.night.id)) }
        waitFor("Sensor readings")
        tap("Compare readings")
        ui.onNodeWithText("Add breaths").performClick()
        waitFor("Oxygen median · 97.0%")
        waitFor("Breaths median · 16.0 / min")
        ui.onNodeWithText("Both readings in 2 intervals.", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Previous reading").assertIsNotEnabled()
        tap("Lowest oxygen")
        waitFor("No reading")
        waitFor("96.0%")
        ui.activityRule.scenario.recreate()
        waitFor("No reading")
        waitFor("Compare with breaths")
        ui.onNodeWithContentDescription("Next reading").performScrollTo().performClick()
        waitFor("97.0%")
        waitFor("18.0 / min")
        ui.onNodeWithContentDescription("Next reading").assertIsNotEnabled()
        tap("Lowest breaths")
        waitFor("14.0 / min")
        waitFor("98.0%")
        ui.onNode(hasText("Breaths") and hasClickAction()).performScrollTo().performClick()
        waitFor("Compare with oxygen")
        tap("Highest breaths")
        waitFor("18.0 / min")
        ui.onNodeWithContentDescription("Previous reading").performScrollTo().performClick()
        waitFor("14.0 / min")
        ui.onNodeWithContentDescription("Remove comparison").performScrollTo().performClick()
        waitFor("Compare readings")
        ui.onNodeWithText("Oxygen median · 97.0%").assertDoesNotExist()
        assertEquals(session, store.session(session.night.id))
    }

    @Test fun aZoomedChartCanVisitEventsInPausesAndGapsWithoutBorrowingValues() {
        val start = LocalDate.now().minusDays(72).at(200)
        val pause = start + 30 * MINUTE
        val end = start + 2 * HOUR
        val samples = listOf(
            Sample(start, 30, Phase.QUIET, movement = 2),
            Sample(start + 15 * MINUTE, 30, Phase.UNKNOWN, movement = 7, sparse = setOf(SignalMetric.MOVE)),
            Sample(pause, 30, Phase.PAUSED),
            Sample(end - MINUTE, 60, Phase.AWAKE, movement = 90, awakeCause = AwakeCause.MOTION),
        )
        val events = listOf(
            Event(pause, EventType.PAUSE), Event(pause + MINUTE, EventType.NOTE, "A noise"),
            Event(end - 5000, EventType.ALARM),
        )
        val session = Analysis.finish(Running(start, Preferences()), end, samples, events)
        save(session)
        ui.runOnUiThread { ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("page", "detail").putExtra("id", session.night.id)) }
        waitFor("Sensor readings")
        ui.onNodeWithText("Too few readings in 1 interval to use this signal for sleep estimates.").assertExists()
        tap("15 min")
        fun press(label: String) = ui.onNodeWithContentDescription(label).performScrollTo().performClick()
        ui.onNodeWithContentDescription("Earlier readings").assertIsNotEnabled()
        press("Later readings")
        waitFor("7.0 / 100")
        waitFor("Too few readings for an activity estimate from: Motion.")
        press("Later event")
        waitFor("Event · Pause")
        waitFor("Paused")
        waitFor("No reading")
        ui.activityRule.scenario.recreate()
        waitFor("Event · Pause")
        ui.onNodeWithText("15 min").assertIsSelected()
        press("Later event")
        waitFor("No saved interval")
        waitFor("Event · Marker")
        press("Later event")
        waitFor("Event · Alarm")
        waitFor("90.0 / 100")
        waitFor("Awake · Strong movement")
        ui.onNodeWithContentDescription("Later readings").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Later event").assertIsNotEnabled()
        press("Earlier event")
        waitFor("Event · Marker")
        tap("Full session")
        ui.onNodeWithContentDescription("Earlier readings").assertDoesNotExist()
        waitFor("Event · Marker")
        assertEquals(session, store.session(session.night.id))
    }

    @Test fun tagFilterKeepsTheWholeWakeDateAndMilestonesFollowTheEntireJournal() {
        val date = LocalDate.now().minusDays(48)
        val night = Night(date.at(30), date.at(420), note = "Main sleep")
        val nap = Night(date.at(798), date.at(838), nap = true, tags = listOf("Sunlit deck"))
        save(Session(night))
        save(Session(nap))
        ui.onNodeWithText("Trends").performClick()
        tap("30 days")
        ui.onNodeWithContentDescription("Filter trends by tag").performClick()
        ui.onNodeWithText("Find a tag").performTextInput("#sunlit")
        ui.onNodeWithText("Sunlit deck").performClick()
        waitFor("No results for this period")
        ui.onNodeWithContentDescription("Earlier").performClick()
        waitFor("View 2 entries")
        ui.activityRule.scenario.recreate()
        waitFor("View 2 entries")
        ui.onNodeWithText("Sunlit deck").assertExists()
        assertTrue(ui.onAllNodesWithText("7 h 10 min").fetchSemanticsNodes().isNotEmpty())
        tap("Sleep balance")
        waitFor("Net difference")
        tap("All-time milestones")
        waitFor("Longest streaks")
        ui.onNodeWithText("Dream journal days").performScrollTo().assertIsDisplayed()
        tap("Sunlit deck")
        ui.onNodeWithContentDescription("Clear tag filter").assertDoesNotExist()
        ui.onNodeWithText("Tags and sleep").assertExists()
    }

    @Test fun restartingMovesOnlyTheChallengeAndCanBeCancelled() {
        val original = store.open().prefs
        val today = LocalDate.now()
        val goal = SleepGoal(GoalMetric.DURATION, 390, today.minusDays(10).toEpochDay(), 7, "Read before bed")
        val initial = original.copy(personalGoal = goal)
        val records = store.open().history
        try {
            store.configure { initial }
            waitFor("Sleep challenge")
            tap("Sleep challenge")
            waitFor(goal.reason)
            tap("Restart challenge")
            ui.onNodeWithText("Cancel").performClick()
            assertEquals(initial, store.open().prefs)
            tap("Restart challenge")
            ui.activityRule.scenario.recreate()
            waitFor("Restart tomorrow?")
            ui.onNodeWithText("Restart").performClick()
            ui.waitUntil(5000) { store.open().prefs.personalGoal == goal.restart(today) }
            ui.onNodeWithText("Restart challenge").assertDoesNotExist()
            assertEquals(initial.copy(personalGoal = goal.restart(today)), store.open().prefs)
            assertEquals(records, store.open().history)
        } finally {
            store.configure { original }
        }
    }
}
