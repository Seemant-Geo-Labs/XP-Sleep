package com.seemantgeolabs.xpsleep

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class ReviewFlowTest : TrackingFixture() {
    private fun open(id: String) {
        ui.runOnUiThread {
            ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("page", "detail").putExtra("id", id))
        }
        waitFor("Edit times, notes and tags")
    }

    @Test fun scoreExplanationAndRestDetailsFollowTheRecordedIntervals() {
        val start = LocalDate.now().minusDays(400).at(0)
        val phases = listOf(Phase.PAUSED, Phase.STILL, Phase.MOVING, Phase.AWAKE, Phase.QUIET, Phase.QUIET)
        val samples = phases.mapIndexed { i, phase -> Sample(start + i * HOUR, 3600, phase, movement = 1) }
        val session = Analysis.finish(Running(start, Preferences()), start + 6 * HOUR, samples, emptyList())
        store.save(session)
        open(session.night.id)
        ui.onNodeWithContentDescription("Explain sleep score").performClick()
        waitFor("Your score · 55 / 100")
        ui.onNodeWithText("35 / 70").assertExists()
        ui.onNodeWithText("20 / 30").assertExists()
        ui.activityRule.scenario.recreate()
        waitFor("Your score · 55 / 100")
        ui.onNodeWithText("Done").performClick()
        tap("Longest stretch of rest")
        waitFor("First rest")
        ui.onNodeWithText("Awake between stretches").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Paused or settling").assertExists()
        store.configure { it.copy(reports = ReportOptions(durationWeight = 0)) }
        waitFor("67 / 100")
        ui.onNodeWithContentDescription("Explain sleep score").performScrollTo().performClick()
        waitFor("No weight")
        ui.onNodeWithText("Done").performClick()
        assertEquals(session, store.session(session.night.id))
    }

    @Test fun recoveringACheckpointDoesNotRestartRestWithMovementAfterAGap() {
        val start = LocalDate.now().minusDays(380).at(0)
        val run = Running(start, Preferences())
        val phases = listOf(Phase.MOVING, Phase.AWAKE, Phase.QUIET, Phase.MOVING, Phase.UNKNOWN,
            Phase.MOVING, Phase.MOVING, Phase.AWAKE, Phase.QUIET, Phase.AWAKE)
        store.begin(run)
        phases.forEachIndexed { index, phase -> store.append(run, Sample(start + index * MINUTE, 60, phase)) }
        waitFor("Save to journal")
        tap("Save to journal")
        waitFor("Sleep report")
        val session = requireNotNull(store.session(run.id))
        assertEquals(3 * 60, session.night.sleepSec)
        assertEquals(1, session.night.awakeCount)
        assertEquals(60, session.night.unknownSec)
        assertEquals(2 * 60, session.night.latencySec)
        assertEquals(phases, session.samples.map { it.phase })
        tap("Longest stretch of rest")
        waitFor("First rest")
        ui.onNodeWithText("2 min · ", substring = true).assertExists()
        ui.onNodeWithText("Each stretch starts with a quiet interval.", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun savingOnlySettlingTimeLeavesTheSleepEstimateBlank() {
        val start = LocalDate.now().minusDays(401).at(0)
        val run = Running(start, Preferences(delayMin = 10))
        val settling = Sample(start, 120, Phase.PAUSED)
        val result = Analysis.finish(run, start + 2 * MINUTE, listOf(settling), emptyList())
        store.save(result)
        open(run.id)
        waitFor("Trends skip this entry because it has no sleep estimate.")
        ui.onAllNodesWithText("Unmeasured").onFirst().assertExists()
        ui.onNodeWithText("Tracking session").assertExists()
        ui.onNodeWithText("Estimated sleep").assertDoesNotExist()
        ui.onNodeWithContentDescription("Explain sleep score").assertDoesNotExist()
        ui.onNodeWithText("Efficiency").assertDoesNotExist()
        ui.onNodeWithText("Awakenings").assertDoesNotExist()
        ui.onNodeWithText("short of your goal.", substring = true).assertDoesNotExist()
        assertEquals(result, store.session(run.id))
    }

    @Test fun anEarlierNightAndExtraReadingsChangeTheMorningComparison() {
        val start = LocalDate.now().minusDays(380).at(0)
        for (i in 1..3) {
            val at = start - i * DAY
            store.save(Session(Night(at, at + 8 * HOUR, snoreSec = 0, noiseDb = -50, avgBpm = 61,
                avgLux = 7, avgOxygen = 97, avgRmssd = 28, avgBreaths = 15)))
        }
        val today = Night(start + HOUR, start + 8 * HOUR, snoreSec = 180, noiseDb = -46,
            avgBpm = 64, avgLux = 3, avgOxygen = 96, avgRmssd = 28, avgBreaths = 12)
        store.save(Session(today))
        open(today.id)
        waitFor("1 h less sleep than usual")
        ui.onNodeWithText("You went to bed at least 30 minutes", substring = true).assertExists()
        tap("1 h less sleep than usual")
        waitFor("Likely snoring · 3 nights")
        for (change in listOf("+3 min", "+3 bpm", "+4 dBFS", "−4 lx", "−1 pp", "−3 / min", "No change")) {
            ui.onAllNodesWithText(change).onFirst().performScrollTo().assertIsDisplayed()
        }
    }
}
