package com.seemantgeolabs.xpsleep

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.ui.stamp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class WindowFlowTest : TrackingFixture() {
    private val date = LocalDate.now().minusDays(43)

    private fun history(): Session {
        for (i in 1L..5L) {
            val d = date.minusDays(i)
            store.save(Session(Night(d.at(15), d.at(445), tags = listOf("Clifftop"))))
        }
        val start = date.at(15)
        val samples = List(430) { i ->
            Sample(start + i * MINUTE, 60, Phase.QUIET, movement = 3, bpm = 65, rmssd = if (i < 300) 26 else 40)
        }
        val run = Running(start, Preferences(), tags = listOf("Clifftop"))
        val session = Analysis.finish(run, start + 430 * MINUTE, samples, emptyList())
        store.save(session)
        store.save(Session(Night(date.at(825), date.at(850), nap = true)))
        return session
    }

    private fun showTrends() {
        ui.onNodeWithText("Trends").performClick()
        tap("90 days")
        ui.onNodeWithContentDescription("Filter trends by tag").performClick()
        ui.onNodeWithText("Find a tag").performTextInput("#cliff")
        ui.onNode(hasText("Clifftop") and hasClickAction()).performClick()
        waitFor("View 2 entries")
    }

    @Test fun choosingASleepDayRegroupsNapsAndLeavesTimestampsAndAlarmsAlone() {
        val session = history()
        val records = store.state.value.history
        val alarm = Alarm(days = 127, repeat = RepeatRule(resumeDay = LocalDate.now().plusDays(3).toEpochDay()))
        clock.schedule(alarm)
        val planned = clock.book.planned
        fun setting() = store.state.value.prefs.reports.sleepDay
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Score and trends")
        tap("Noon")
        ui.waitUntil(5000) { setting() == SleepDay(720, true) }
        tap("Start date")
        ui.waitUntil(5000) { setting() == SleepDay(720) }
        ui.activityRule.scenario.recreate()
        waitFor("Label each sleep day by")
        ui.onNodeWithText("Start date").assertIsSelected()
        back()
        ui.onNodeWithText("Trends").performClick()
        // Pin a past range. Before noon, following today would move the range along with the cutoff.
        tap("30 days")
        ui.onNodeWithContentDescription("Earlier").performScrollTo().performClick()
        waitFor("Back to today")
        ui.onNodeWithContentDescription("Filter trends by tag").performClick()
        ui.onNodeWithText("Find a tag").performTextInput("cliff")
        ui.onNode(hasText("Clifftop") and hasClickAction()).performClick()
        waitFor("Open sleep report")
        val format = stamp("EEE, MMM d")
        ui.onNodeWithContentDescription("Sleep day")
            .assert(hasStateDescription("${date.minusDays(1).format(format)}: 7 h 10 min"))
        ui.onNodeWithText("Sleep days start at", substring = true).assertExists()
        tap("Open sleep report")
        val day = date.minusDays(1).format(stamp("EEE, MMM d yyyy"))
        waitFor("Sleep day in trends: $day")
        assertEquals(session, store.session(session.night.id))
        assertEquals(records, store.state.value.history)
        assertEquals(planned, clock.book.planned)
        back()
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Score and trends")
        tap("Midnight")
        ui.waitUntil(5000) { setting() == SleepDay() }
        ui.onNodeWithText("Start date").assertDoesNotExist()
        back()
        waitFor("Back to today")
        ui.onNodeWithText("Clifftop").assertExists()
        ui.onNodeWithContentDescription("Sleep day")
            .assert(hasStateDescription("${date.format(format)}: 7 h 35 min"))
        waitFor("View 2 entries")
        assertEquals(records, store.state.value.history)
        assertEquals(planned, clock.book.planned)
    }

    @Test fun sleepWindowsShowNapsAndOpenTheRightReportAfterRecreation() {
        val session = history()
        showTrends()
        tap("Sleep windows")
        waitFor("Overlap with previous night")
        tap("From midnight")
        ui.onNodeWithText("Nap · 25 min in bed").performScrollTo().assertIsDisplayed()
        val earlier = ui.onNodeWithContentDescription("Earlier sleep windows")
        earlier.performScrollTo().performClick()
        ui.onNodeWithText("Nap · 25 min in bed").assertDoesNotExist()
        ui.onNodeWithContentDescription("Later sleep windows").performScrollTo().performClick()
        val missing = date.plusDays(1).format(stamp("EEE, MMM d"))
        ui.onNodeWithContentDescription("Sleep windows for $missing.", substring = true).performScrollTo().performClick()
        waitFor("No matching entries on this date.")
        ui.activityRule.scenario.recreate()
        waitFor("No matching entries on this date.")
        ui.onNodeWithText("From midnight").assertIsSelected()
        val current = date.format(stamp("EEE, MMM d"))
        ui.onNodeWithContentDescription("Sleep windows for $current.", substring = true).performScrollTo().performClick()
        waitFor("Night · 7 h 10 min in bed")
        tap("Night · 7 h 10 min in bed")
        waitFor("Quiet HRV change")
        tap("Quiet HRV change")
        waitFor("Up 14 ms")
        ui.onNodeWithText("26 ms").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("40 ms").performScrollTo().assertIsDisplayed()
        assertEquals(session, store.session(session.night.id))
        back()
        waitFor("Nap · 25 min in bed")
    }

    @Test fun dailyTrendsExposeTimingAndHrvOnlyForSupportedDays() {
        history()
        showTrends()
        fun select(metric: String) {
            ui.onNodeWithContentDescription("Change measure").performScrollTo().performClick()
            ui.onNodeWithText(metric).performScrollTo().performClick()
            waitFor(metric)
        }
        select("Quiet HRV change")
        ui.onNodeWithText("14 ms").assertExists()
        ui.onNodeWithText("Last quiet HRV minus first", substring = true).assertExists()
        select("Late quiet HRV")
        ui.onNodeWithText("40 ms").assertExists()
        select("In-bed overlap")
        ui.onAllNodesWithText("100%").onFirst().assertExists()
        select("Timing change")
        ui.onNodeWithText("0 s").assertExists()
        ui.onNodeWithText("The average of the bedtime", substring = true).assertExists()
    }

    @Test fun weeklyReviewUsesTwoDatedPeriodsAndKeepsTheMeasureAcrossRecreation() {
        val end = LocalDate.now().minusDays(42)
        for (i in (0..2) + (7..13)) {
            val morning = end.minusDays(i.toLong()).at(420)
            val recent = i < 7
            val before = morning - if (recent) 7 * HOUR else 8 * HOUR
            store.save(Session(Night(before, morning, tags = listOf("Highlands"),
                avgBpm = if (recent) 59 else 71, avgOxygen = if (i > 0) 97 else null)))
        }
        ui.onNodeWithText("Trends").performClick()
        repeat(6) { ui.onNodeWithContentDescription("Earlier").performScrollTo().performClick() }
        ui.onNodeWithContentDescription("Filter trends by tag").performScrollTo().performClick()
        ui.onNodeWithText("Find a tag").performTextInput("highlands")
        ui.onNode(hasText("Highlands") and hasClickAction()).performClick()
        waitFor("1 h less sleep per day")
        tap("Weekly review")
        waitFor("Both periods use your tag filter.")
        waitFor("Last 7 days · 3 nights")
        waitFor("Previous 60 · 7 nights")
        ui.onNodeWithText("You went to bed 1 h later", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Change weekly measure").performScrollTo().performClick()
        ui.onNodeWithText("Oxygen").assertDoesNotExist()
        ui.onNode(hasText("Heart rate") and hasClickAction()).performScrollTo().performClick()
        waitFor("59 bpm")
        waitFor("71 bpm")
        ui.activityRule.scenario.recreate()
        waitFor("Previous 60 · 7 nights")
        ui.onNodeWithText("71 bpm").performScrollTo().assertIsDisplayed()
        tap("Review sleep schedule")
        waitFor("Bedtime schedule")
        back()
        waitFor("59 bpm")
        ui.onNodeWithText("Back to today").performScrollTo().performClick()
        waitFor("No results for this period")
        waitFor("7 days compared with the previous 60")
        ui.onNodeWithContentDescription("Change weekly measure").assertDoesNotExist()
        ui.onNodeWithText("Review sleep schedule").assertDoesNotExist()
    }
}
