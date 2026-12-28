package com.seemantgeolabs.xpsleep

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Recovery
import com.seemantgeolabs.xpsleep.data.recover
import com.seemantgeolabs.xpsleep.platform.read
import com.seemantgeolabs.xpsleep.platform.timebase
import com.seemantgeolabs.xpsleep.sensors.granted
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FinishLimitFlowTest : TrackingFixture() {
    private val metadata = Preferences(endRule = EndRule(60), noise = true, clips = true)

    private fun interrupted(): Running {
        val run = Running(now() - 2 * HOUR, metadata, clock = context.timebase())
        store.begin(run)
        store.append(run, Sample(run.start, 300, Phase.QUIET, movement = 1), listOf(
            Event(run.start, EventType.START), Event(run.start + 8 * MINUTE, EventType.NOTE, "Reading")))
        return run
    }

    @Test fun savingAnExpiredSessionNeverAsksForMicrophoneAccessAndKeepsTheReviewAfterRotation() {
        assertFalse(context.granted(Manifest.permission.RECORD_AUDIO))
        val run = interrupted()
        waitFor("Save at time limit")
        ui.activityRule.scenario.recreate()
        waitFor("Save at time limit")
        ui.onNodeWithText("Resume tracking").assertDoesNotExist()
        tap("Save at time limit")
        waitFor("Sleep report")
        val entry = requireNotNull(store.session(run.id))
        assertEquals(run.finishLimit, entry.night.end)
        assertEquals(300, entry.night.sleepSec)
        assertEquals(3300, entry.night.unknownSec)
        assertEquals("Reading", entry.events.single { it.type == EventType.NOTE }.note)
        assertEquals(listOf(EventType.START, EventType.NOTE, EventType.GAP, EventType.STOP), entry.events.map { it.type })
        assertFalse(context.granted(Manifest.permission.RECORD_AUDIO))
        assertNull(TrackingService.live.value.running)
        assertNull(store.checkpoint())
    }

    @Test fun theShorterRecoveryOptionKeepsTheLastNoteWithoutExtendingTheGapToTheTimeLimit() {
        val run = interrupted()
        waitFor("Save to last checkpoint")
        tap("Save to last checkpoint")
        waitFor("Sleep report")
        val entry = requireNotNull(store.session(run.id))
        assertEquals(run.start + 8 * MINUTE, entry.night.end)
        assertEquals(300, entry.night.sleepSec)
        assertEquals(180, entry.night.unknownSec)
        assertEquals("Reading", entry.events.last().note)
        assertNull(TrackingService.live.value.running)
    }

    @Test fun automaticRecoveryAfterTheLimitKeepsTheSameJournalAsTheExplicitChoice() {
        val run = interrupted()
        val expected = requireNotNull(store.checkpoint())
        TrackingService.start(context)
        waitFor("Sleep report")
        assertEquals(expected.recover(now(), Recovery.LIMIT), store.session(run.id))
        assertNull(store.checkpoint())
        assertNull(TrackingService.live.value.running)
    }

    @Test fun aResumeTapDeliveredAfterTheLimitCannotStartAPermissionRequest() {
        // The wall clock moved back twenty minutes on the same boot.
        val clock = context.timebase()
        val run = Running(now() - 45 * MINUTE, metadata, clock = clock.copy(origin = clock.origin + 20 * MINUTE))
        store.begin(run)
        waitFor("Save at time limit")
        ui.runOnIdle {
            val model = ViewModelProvider(ui.activity)[SleepModel::class.java]
            model.requestStart(resume = run)
            assertNull(model.startRequest)
            assertFalse(model.requestingPermissions)
        }
        assertEquals(run, store.checkpoint()?.run)
        assertNull(TrackingService.live.value.running)
        tap("Save at time limit")
        waitFor("Sleep report")
        assertEquals(run.finishLimit, requireNotNull(store.session(run.id)).night.end)
    }

    @Test fun updatingTheSameCheckpointInvalidatesTheOldDiscardPromptAfterRotation() {
        val run = interrupted()
        waitFor("Save at time limit")
        tap("Discard session")
        val scenario = ui.activityRule.scenario
        scenario.recreate()
        waitFor("Discard session?")
        val changed = run.copy(tags = listOf("Reading"))
        scenario.moveToState(Lifecycle.State.CREATED)
        try {
            store.append(changed)
            scenario.recreate()
        } finally {
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
        waitFor("Save at time limit")
        ui.onNodeWithText("Discard session?").assertDoesNotExist()
        for (choice in Recovery.entries) {
            assertThrows(IllegalArgumentException::class.java) { store.recover(run, choice) }
            assertEquals(changed, store.checkpoint()?.run)
        }
        tap("Save at time limit")
        waitFor("Sleep report")
        assertEquals(changed.tags, requireNotNull(store.session(run.id)).night.tags)
    }

    /** Start just before the deadline with sensors off. A late command arrives before the next five-second tick. */
    private fun reachLimit(reserve: Boolean = false): Running = runBlocking {
        val prefs = Preferences(endRule = EndRule(60), timerOnly = !reserve, batteryReserve = 30)
        val run = Running(now() - HOUR + 3000, prefs.forSession(false, false, false), clock = context.timebase(),
            tags = listOf("Book"), savingPower = reserve)
        store.begin(run)
        store.append(run, events = listOf(Event(run.start, EventType.START)))
        TrackingService.start(context)
        val live = withTimeout(8000) { TrackingService.live.first { it.running?.id == run.id } }
        val current = requireNotNull(live.running)
        assertFalse(current.needsSensors)
        if (reserve) assertEquals(Battery(28, false), live.battery)
        val time = requireNotNull(current.clock)
        delay(current.finishLimit - time.read() + 50)
        assertTrue(time.read() >= current.finishLimit)
        assertEquals(current.id, TrackingService.live.value.running?.id)
        current
    }

    private fun finished(run: Running): Session? {
        ui.waitUntil(8000) { store.state.value.active == null && TrackingService.live.value.running == null }
        return store.session(run.id)
    }

    @Test fun aQueuedTagChangeCannotRewriteTheNightAfterTheTimerExpires() {
        val run = reachLimit()
        TrackingService.command(context, TrackingService.TAGS, "Late", run)
        val saved = requireNotNull(finished(run))
        assertEquals(run.finishLimit, saved.night.end)
        assertEquals(run.tags, saved.night.tags)
        assertTrue(saved.night.pendingTimer)
        assertEquals(listOf(EventType.START, EventType.STOP), saved.events.map { it.type })
    }

    @Test fun aConfirmedDiscardStillAppliesToTheSameTimerDuringTheFinalTick() {
        val run = reachLimit()
        TrackingService.command(context, TrackingService.DISCARD, run = run)
        assertNull(finished(run))
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun batteryRecoveryAfterTheLimitCannotAttachALaterBatteryReadingOrResumeSensors() {
        require(Build.HARDWARE == "ranchu" && "Updates stopped" !in shell("dumpsys battery"))
        try {
            shell("dumpsys battery unplug")
            shell("dumpsys battery set level 28")
            val run = reachLimit(reserve = true)
            shell("dumpsys battery set level 45")
            val saved = requireNotNull(finished(run))
            assertEquals(run.finishLimit, saved.night.end)
            assertEquals(Battery(28, false), saved.events.single { it.type == EventType.STOP }.battery)
            assertTrue(saved.events.none { it.type == EventType.POWER })
            assertTrue(saved.samples.isEmpty())
            assertFalse(saved.night.hasSleepEstimate)
        } finally {
            shell("dumpsys battery reset")
            assertFalse("Updates stopped" in shell("dumpsys battery"))
        }
    }
}
