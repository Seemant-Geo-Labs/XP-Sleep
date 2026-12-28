package com.seemantgeolabs.xpsleep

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
class TrendComparisonFlowTest : TrackingFixture() {
    private val end = LocalDate.now().minusDays(42)
    private val evenings = listOf("Evening walk")

    private fun night(ago: Long, minutes: Int, pulse: Int?, rating: Double?, tags: List<String> = emptyList()): Night {
        val wake = end.minusDays(ago).at(450)
        val entry = Night(wake - minutes * MINUTE, wake, avgBpm = pulse, tags = tags).rated(rating)
        store.save(Session(entry))
        return entry
    }

    private fun period() {
        ui.onNodeWithText("Trends").performClick()
        repeat(6) { press("Earlier") }
        waitFor("Compare trends")
    }

    private fun date(ago: Long) = end.minusDays(ago).format(stamp("EEE, MMM d"))
    private fun press(label: String) = ui.onNodeWithContentDescription(label).performScrollTo().performClick()

    private fun choose(picker: String, name: String) {
        press(picker)
        ui.onNode(hasText(name) and hasClickAction() and hasAnyAncestor(isPopup())).performScrollTo().performClick()
    }

    @Test fun theCursorUsesTheMainNightForWakeMeasuresAndOpensEachEntrySeparately() {
        val wake = end.at(420)
        val main = Night(wake - 8 * HOUR, wake, sleepSec = 26_400, unknownSec = 600, latencySec = 300,
            wakeHistory = WakeHistory(2, 1, 5, 90), note = "Early wake")
        val nap = Night(end.at(850), end.at(875), nap = true, note = "Afternoon rest")
        store.save(Session(main))
        store.save(Session(nap))
        period()
        val cursor = ui.onNodeWithContentDescription("Sleep day")
        cursor.assert(hasStateDescription("${date(0)}: 7 h 45 min"))
        fun measure(metric: TrendMetric, message: String) {
            choose("Change measure", metric.label)
            ui.onNodeWithText(message, substring = true).performScrollTo().assertIsDisplayed()
        }
        measure(TrendMetric.EARLY, "How early the first smart alarm rang.")
        cursor.assert(hasStateDescription("${date(0)}: 1 min"))
        measure(TrendMetric.REQUESTED, "This is how much snooze time you asked for.")
        cursor.assert(hasStateDescription("${date(0)}: 5 min"))
        measure(TrendMetric.MIDPOINT, "Halfway between the recorded start and end of the night.")
        measure(TrendMetric.ONSET, "When the first quiet or very still period began.")
        measure(TrendMetric.AWAKE, "Includes settling time and pauses. Excludes unmeasured time.")
        cursor.assert(hasStateDescription("${date(0)}: 30 min"))
        tap("View 2 entries")
        waitFor("Nap · 25 min")
        ui.onNodeWithText("Night · 7 h 20 min").assertExists()
        ui.onNodeWithText("Close").performClick()
        for ((label, entry) in listOf("Nap · 25 min" to nap, "Night · 7 h 20 min" to main)) {
            tap("View 2 entries")
            ui.onNodeWithText(label).performClick()
            waitFor(entry.note)
            back()
            waitFor("View 2 entries")
            cursor.assert(hasStateDescription("${date(0)}: 30 min"))
        }
        assertEquals(Session(main), store.session(main.id))
        assertEquals(Session(nap), store.session(nap.id))
    }

    @Test fun rollingLinesTrackTheCursorAndKeepTheOriginalReportAndDailyPair() {
        repeat(7) { day -> night(day.toLong(), 400 + day * 10, if (day < 4) 60 + 2 * day else null, null) }
        val before = store.open().history
        period()
        ui.onNodeWithText("7-day average").assertDoesNotExist()
        tap("14 days")
        tap("7-day average")
        waitFor("7-day average · 7 days")
        waitFor("7 h 10 min")
        tap("Compare trends")
        tap("Add heart rate")
        waitFor("7-day average · 4 days")
        waitFor("63 bpm")
        waitFor("60 bpm")
        waitFor("6 h 40 min")
        ui.activityRule.scenario.recreate()
        waitFor("7-day average · 7 days")
        press("Earlier day with both readings")
        waitFor("7-day average · 6 days")
        waitFor("7-day average: Needs 4 days with readings.")
        waitFor("62 bpm")
        tap("Open sleep report")
        waitFor("Sleep report")
        waitFor(end.minusDays(1).format(stamp("EEEE, MMMM d")))
        back()
        waitFor("7-day average · 6 days")
        tap("Daily only")
        ui.onNodeWithText("7-day average · 6 days").assertDoesNotExist()
        waitFor("62 bpm")
        assertEquals(before, store.open().history)
    }

    @Test fun rollingLinesExplainIncompleteWindowsMissingDaysAndWidelyScatteredClocks() {
        repeat(4) { i ->
            val wake = end.minusDays(i.toLong()).at(if (i < 2) 400 else 800)
            store.save(Session(Night(wake - 7 * HOUR, wake)))
        }
        period()
        waitFor("Some times vary too much to show an average. Check individual nights in Sleep windows.")
        ui.onNodeWithText("Typical wake time").assertDoesNotExist()
        ui.onNodeWithText("Typical bedtime").assertDoesNotExist()
        ui.onNodeWithText("Midpoint of rest").assertDoesNotExist()
        tap("90 days")
        tap("30-day average")
        waitFor("30-day average: Needs 15 days with readings.")
        tap("7-day average")
        choose("Change measure", "Wake time")
        waitFor("7-day average: Needs 4 days with similar clock times.")
        ui.onNodeWithContentDescription("Sleep day").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(5f) }
        waitFor("7-day average: No reading on this day.")
        tap("30 days")
        ui.onNodeWithText("30-day average").assertDoesNotExist()
        tap("7 days")
        ui.onNodeWithText("Daily only").assertDoesNotExist()
    }

    @Test fun aWindowCannotUseReadingsOutsideTheVisibleDateRange() {
        night(13, 480, 70, null)
        night(5, 430, 60, null)
        night(0, 430, 60, null)
        period()
        tap("14 days")
        tap("7-day average")
        ui.onNodeWithContentDescription("Sleep day").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        waitFor("7-day average: Select a later day for a full 7-day window.")
        waitFor(date(13))
    }

    @Test fun sharedCursorSurvivesRecreationAndMovesBetweenPairedDaysAndReports() {
        night(6, 410, 58, 0.0)
        night(4, 500, null, 5.0)
        val earlier = night(2, 430, 62, 4.5)
        night(0, 450, null, 4.0)
        val before = store.open().history
        period()
        tap("Compare trends")
        tap("Add heart rate")
        waitFor("No reading")
        waitFor("Both readings on 2 days. Use the arrows to move between them.")
        val previousDay = "Earlier day with both readings"
        val nextDay = "Later day with both readings"
        ui.onNodeWithContentDescription(nextDay).assertIsNotEnabled()
        press(previousDay)
        waitFor("62 bpm")
        waitFor(date(2))
        tap("Same-day averages")
        waitFor("7 h")
        waitFor("60 bpm")
        ui.activityRule.scenario.recreate()
        waitFor("Compare with heart rate")
        waitFor("62 bpm")
        tap("Open sleep report")
        waitFor("Sleep report")
        waitFor(earlier.date.format(stamp("EEEE, MMMM d")))
        back()
        waitFor("62 bpm")
        choose("Change measure", "Morning rating")
        waitFor("4.5 / 5")
        press(previousDay)
        waitFor("0.0 / 5")
        waitFor("58 bpm")
        ui.onNodeWithContentDescription(previousDay).assertIsNotEnabled()
        press(nextDay)
        waitFor("62 bpm")
        choose("Change measure", "Heart rate")
        waitFor("Compare with morning rating")
        ui.onNodeWithContentDescription("Sleep day").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        waitFor("No reading")
        waitFor("5.0 / 5")
        press("Remove comparison")
        waitFor("Compare trends")
        ui.onNodeWithText("Same-day averages").assertDoesNotExist()
        assertEquals(before, store.open().history)
    }

    @Test fun sparseComparisonsHandleOneOrNoMatchingDates() {
        night(5, 404, 57, null)
        night(1, 412, null, 4.25)
        period()
        choose("Change measure", "Morning rating")
        tap("Compare trends")
        tap("Add heart rate")
        waitFor("No day has both readings. Try another measure or a longer period.")
        ui.onNodeWithContentDescription("Earlier day with both readings").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Later day with both readings").assertIsNotEnabled()
        tap("Compare with heart rate")
        tap("Add sleep duration")
        waitFor("Both readings on one day. Use the arrows to find it.")
        ui.onNodeWithText("Same-day averages").assertDoesNotExist()
        waitFor("4.25 / 5")
        waitFor("6 h 52 min")
    }

    @Test fun tagDetailsCompareTheMainSleepAndShowCountsForEachMeasure() {
        night(6, 420, 58, 0.0, evenings)
        night(5, 420, 62, 4.5, evenings)
        night(4, 480, 65, 5.0)
        night(3, 480, 75, 4.0)
        night(2, 480, null, null)
        val nap = end.minusDays(2).at(900)
        store.save(Session(Night(nap, nap + HOUR, tags = evenings, nap = true, avgBpm = 98)))
        val before = store.open().history
        period()
        tap("#Evening walk")
        waitFor("With tag · 2 nights")
        waitFor("Without tag · 3 nights")
        waitFor("−1 h")
        val picker = "Change measure for Evening walk"
        choose(picker, "Heart rate")
        waitFor("Without tag · 2 nights")
        waitFor("60 bpm")
        waitFor("70 bpm")
        waitFor("−10.0 bpm")
        ui.activityRule.scenario.recreate()
        waitFor("−10.0 bpm")
        choose(picker, "Bedtime")
        waitFor("1 h later")
        choose(picker, "Morning rating")
        waitFor("2.25 / 5")
        waitFor("−2.25")
        choose(picker, "Efficiency")
        waitFor("0.0 pp")
        waitFor("pp = percentage points")
        tap("#Evening walk")
        ui.onNodeWithText("With tag · 2 nights").assertDoesNotExist()
        tap("Back to today")
        ui.onNodeWithText("#Evening walk").assertDoesNotExist()
        assertEquals(before, store.open().history)
    }
}
