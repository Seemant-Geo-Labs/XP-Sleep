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
class WeeklyPatternsFlowTest : TrackingFixture() {
    private val end = LocalDate.of(2024, 1, 3)
    private val recent = (0..2).map(::entry)
    private val earlier = (7..13).map(::entry)

    private fun entry(daysAgo: Int): Night {
        val at = end.minusDays(daysAgo.toLong()).at(420, ZoneOffset.UTC)
        return Night(at - 8 * HOUR, at, zone = "UTC", rating = 3.0, snoreSec = 60, noiseDb = -51,
            wakeHistory = WakeHistory(1, 0, 0, 0), latencySec = 0, tags = listOf("Forest"))
    }

    private fun open() {
        for (night in earlier + recent) store.save(Session(night))
        ui.onNodeWithText("Trends").performClick()
        ui.onAllNodes(hasText(" – ", substring = true) and hasClickAction()).onFirst().performScrollTo().performClick()
        chooseDate(end)
        waitFor("Back to today")
        waitFor("Same daily average")
    }

    private fun update(change: (Night) -> Night) {
        for (night in recent) store.save(Session(change(night)), requireNotNull(store.session(night.id)))
        ui.waitForIdle()
    }

    private fun observation(text: String) {
        val nodes = ui.onAllNodesWithText(text, substring = true)
        ui.waitUntil("Weekly observation: $text", 8000) { nodes.fetchSemanticsNodes().size == 1 }
        nodes.onFirst().performScrollTo().assertIsDisplayed()
    }

    @Test fun weeklySuggestionsFollowTheSelectedDatesAndExplainEachChange() {
        open()
        tap("Weekly review")
        observation("stayed within 30 minutes")
        update { it.copy(rating = 2.5) }
        observation("0.5 points lower")
        update { it.copy(rating = 4.0) }
        observation("1.0 points higher")
        update { it.copy(wakeHistory = WakeHistory(1, 1, 5, 0)) }
        observation("5 min more snooze time")
        ui.onNodeWithText("Review alarms").assertExists()
        update { it.copy(sleepSec = 465 * 60, latencySec = 900) }
        observation("Settling took 15 min longer")
        ui.onNodeWithText("Try guided breathing").assertExists()
        update { it.copy(sleepSec = 450 * 60) }
        observation("recorded at least 30 minutes less")
        ui.onNodeWithText("Open sleep challenge").assertExists()
        update { it.copy(end = it.end - 30 * MINUTE, sleepSec = 450 * 60) }
        observation("You woke 30 min earlier")
        ui.onNodeWithText("Review sleep schedule").assertExists()
        update { it.copy(start = it.start - 30 * MINUTE, sleepSec = 510 * 60) }
        observation("recorded at least 30 minutes more")
        update { it.copy(sleepSec = 450 * 60, unknownSec = 900) }
        observation("Check gaps before comparing sleep times")
        ui.onNodeWithText("Open sleep challenge").assertDoesNotExist()
        tap("Check tracking setup")
        waitFor("Phone motion")
        for (night in earlier) assertEquals(night, store.session(night.id)?.night)
    }

    @Test fun comparisonsUsePercentagePointsAndDoNotFillInMissingRatings() {
        open()
        tap("Previous 7 days")
        observation("You logged 7 days then and 3 this period.")
        waitFor("0 pp")
        waitFor("pp = percentage points")
        update { it.copy(sleepSec = 420 * 60, rating = 4.0) }
        waitFor("1 h less per day")
        waitFor("-12 pp")
        waitFor("+1.0")
        update { it.copy(start = it.start - HOUR, sleepSec = 540 * 60, rating = 0.0) }
        waitFor("1 h more per day")
        waitFor("+1 h")
        ui.onNodeWithText("Morning rating").assertDoesNotExist()
        tap("By day of the week")
        observation("Daily totals include naps.")
        for (name in listOf("Monday", "Tuesday", "Wednesday")) waitFor("$name · 1")
        update { if (it.id == recent.first().id) it.copy(sleepSec = 300 * 60) else it }
        val wednesday = ui.onNodeWithText("Wednesday · 1").performScrollTo().assertIsDisplayed()
        val row = wednesday.fetchSemanticsNode().boundsInRoot
        // The chart cursor also shows the selected night's duration.
        val inRow = SemanticsMatcher("in the Wednesday row") { it.boundsInRoot.center.y in row.top..row.bottom }
        ui.onNode(hasText("5 h") and inRow).assertIsDisplayed()
        ui.activityRule.scenario.recreate()
        waitFor("Wednesday · 1")
        waitFor("1 h less per day")
    }

    @Test fun changingTheWeeklyAudioMeasureKeepsThePlacementWarningUntilLeavingAudio() {
        open()
        tap("Weekly review")
        fun select(label: String) {
            ui.onNodeWithContentDescription("Change weekly measure").performScrollTo().performClick()
            ui.onNode(hasText(label) and hasAnyAncestor(isPopup())).performScrollTo().performClick()
        }
        val message = "Microphone placement and recording time can change these values."
        for (label in listOf("Likely snoring", "Sound level")) {
            select(label)
            waitFor(message)
        }
        select("Bedtime")
        waitFor("Same time")
        ui.onNodeWithText(message).assertDoesNotExist()
    }
}
