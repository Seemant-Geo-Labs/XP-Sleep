package com.seemantgeolabs.xpsleep

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.ui.stamp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class RatingPatternsFlowTest : TrackingFixture() {
    private val end = LocalDate.now().minusDays(70)
    private val days = List(7) { end.minusDays(6L - it) }
    private val earlier = "Earlier rated night"
    private val later = "Later rated night"

    private fun record(index: Int, minutes: Int, rating: Double?, wake: Int = 450) {
        val at = days[index].at(wake)
        store.save(Session(Night(at - minutes * MINUTE, at).rated(rating)))
    }

    private fun open() {
        ui.onNodeWithText("Trends").performClick()
        repeat(10) { press("Earlier") }
        tap("Morning rating patterns")
    }

    private fun press(label: String) = ui.onNodeWithContentDescription(label).performScrollTo().performClick()

    private fun choose(label: String) = ui.onNode(hasText(label) and isSelectable()).performScrollTo().performClick()

    @Test fun nightlyRatingsWrapAtMidnightAndPreserveTheSelectedObservationAcrossAxesAndRotation() {
        clock.setBedtime(store.configure { it.copy(use24h = true) })
        for (i in days.indices) record(i, 360 + i * 30, i * 0.75)
        val before = store.open().history
        open()
        waitFor("Morning rating · 7 rated nights")
        waitFor("−1.5 stars")
        waitFor("22:30 · 4.5 / 5")
        ui.onNodeWithContentDescription(later).assertIsNotEnabled()
        press(earlier)
        waitFor("23:00 · 3.75 / 5")
        ui.onNodeWithContentDescription("Rated night").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
        waitFor("00:00 · 2.25 / 5")
        choose("Sleep length")
        waitFor("7 h 30 min · 2.25 / 5")
        waitFor("+1.5 stars")
        ui.activityRule.scenario.recreate()
        waitFor("7 h 30 min · 2.25 / 5")
        ui.onNodeWithContentDescription("Morning ratings by sleep length", substring = true)
            .performScrollTo().performTouchInput { click(Offset(1f, height - 2f)) }
        waitFor("6 h · 0.0 / 5")
        ui.onNodeWithContentDescription(earlier).assertIsNotEnabled()
        press(later)
        waitFor("6 h 30 min · 0.75 / 5")
        tap("Open rated night")
        waitFor("Sleep report")
        waitFor(days[1].format(stamp("EEEE, MMMM d")))
        back()
        waitFor("6 h 30 min · 0.75 / 5")
        choose("Wake time")
        waitFor("07:30 · 0.75 / 5")
        ui.onNodeWithText("A trend line needs an hour", substring = true).assertExists()
        choose("Free days")
        waitFor("Morning rating · 2 rated nights")
        ui.onNodeWithText("A trend line needs at least 7", substring = true).assertExists()
        choose("Workdays")
        waitFor("Morning rating · 5 rated nights")
        choose("All days")
        waitFor("Morning rating · 7 rated nights")
        assertEquals(before, store.open().history)
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun absentAndUnsteadyRatingsOfferAReportOrAnExplanation() {
        val options = ReportOptions(freeDays = 127)
        store.configure { it.copy(reports = options) }
        record(0, 400, null)
        open()
        tap("Open latest night in this period")
        waitFor("Sleep report")
        waitFor("No rating")
        back()
        waitFor("Open latest night in this period")
        val old = store.open().history.single { it.id !in previous }
        store.save(Session(old.rated(4.0)), Session(old))
        waitFor("Morning rating · 1 rated night")
        ui.onNodeWithContentDescription("Rated night").assertDoesNotExist()
        for (i in 1..6) record(i, 400 + 15 * i, 4.0)
        waitFor("Morning rating · 7 rated nights")
        ui.onNodeWithText("There’s no consistent direction", substring = true).assertExists()
        choose("Workdays")
        waitFor("No ratings for these days. Choose All days or a longer period.")
        ui.onNodeWithText("Open rated night").assertDoesNotExist()
        choose("Free days")
        waitFor("Morning rating · 7 rated nights")
    }

    @Test fun differentShiftSchedulesRemainVisibleWithoutMisleadingClockSlopes() {
        for (i in days.indices) record(i, 240, 1.0 + 0.5 * i, wake = 120 + 120 * i)
        open()
        choose("Wake time")
        waitFor("Morning rating · 7 rated nights")
        ui.onNodeWithText("These times span half a day", substring = true).assertExists()
        ui.onNodeWithText("Per hour later waking up").assertDoesNotExist()
        press(earlier)
        waitFor(days[5].format(stamp("EEE, MMM d")))
    }
}
