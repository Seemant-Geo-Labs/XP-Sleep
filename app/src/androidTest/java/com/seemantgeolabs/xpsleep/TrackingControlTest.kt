package com.seemantgeolabs.xpsleep

import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Recovery
import com.seemantgeolabs.xpsleep.platform.TRACK_ID
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackingControlTest : TrackingFixture() {
    private val current get() = requireNotNull(TrackingService.live.value.running)
    private val events get() = requireNotNull(store.checkpoint()).events

    /** A processed marker confirms that all preceding service commands reached the serial dispatcher. */
    private fun barrier(text: String) {
        TrackingService.command(context, TrackingService.MARK, text)
        ui.waitUntil(5000) { store.checkpoint()?.events?.any { it.note == text } == true }
    }

    @Test fun markerDraftAndEndConfirmationSurviveRotationOnlyInTheirSession() {
        tap("Start sleep tracking")
        waitFor("Pause")
        val id = current.id
        tap("Add marker")
        ui.onNode(hasSetTextAction()).performTextInput("Read a chapter")
        ui.activityRule.scenario.recreate()
        waitFor("Read a chapter")
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil(5000) { events.count { it.note == "Read a chapter" } == 1 }
        tap("Add marker")
        ui.onNode(hasSetTextAction()).assertTextEquals("What happened?", "")
        ui.onNodeWithText("Cancel").performClick()
        tap("Discard session")
        ui.activityRule.scenario.recreate()
        waitFor("Discard session?")
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(id, current.id)
        tap("End sleep")
        ui.activityRule.scenario.recreate()
        waitFor("End & save")
        ui.onNodeWithText("End & save").performClick()
        waitFor("Sleep report")
        val saved = requireNotNull(store.session(id))
        assertEquals(listOf("Read a chapter"), saved.events.filter { it.type == EventType.NOTE }.map { it.note })
    }

    @Test fun repeatingAPauseOrResumeNotificationCannotToggleTrackingAgain() {
        tap("Start sleep tracking")
        waitFor("Pause")
        val pause = context.awaitAction(TRACK_ID, "Pause")
        val original = current
        pause.send()
        waitFor("Resume")
        val resume = context.awaitAction(TRACK_ID, "Resume")
        assertNotEquals(pause, resume)
        pause.send()
        barrier("First pause")
        assertTrue(current.paused)
        resume.send()
        waitFor("Pause")
        val next = context.awaitAction(TRACK_ID, "Pause")
        assertNotEquals(pause, next)
        resume.send()
        pause.send()
        TrackingService.command(context, TrackingService.PAUSE, run = original)
        barrier("First resume")
        assertFalse(current.paused)
        next.send()
        waitFor("Resume")
        resume.send()
        barrier("Second pause")
        assertTrue(current.paused)
        assertEquals(listOf(EventType.PAUSE, EventType.RESUME, EventType.PAUSE),
            events.map { it.type }.filter { it == EventType.PAUSE || it == EventType.RESUME })
        assertEquals(3, store.checkpoint()?.run?.pauseRevision)
    }

    @Test fun staleActionsCannotEndDiscardPauseOrAnnotateANewSession() {
        tap("Start sleep tracking")
        waitFor("Pause")
        val original = current
        val controls = listOf("Pause", "I’m awake", "End & save").map { context.awaitAction(TRACK_ID, it) }
        tap("Discard session")
        ui.onNodeWithText("Discard").performClick()
        waitFor("Start sleep tracking")
        ui.waitUntil(5000) { store.state.value.active == null }
        TrackingService.start(context)
        waitFor("Pause")
        val active = current
        assertNotEquals(original.id, active.id)
        assertNotEquals(controls.first(), context.awaitAction(TRACK_ID, "Pause"))
        controls.forEach { it.send() }
        TrackingService.command(context, TrackingService.DISCARD, run = original)
        TrackingService.command(context, TrackingService.MARK, "Wrong night", original)
        barrier("New night")
        assertEquals(active.id, current.id)
        assertFalse(current.paused)
        assertFalse(events.any { it.type == EventType.WAKE || it.note == "Wrong night" })
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun aStartJustAfterDiscardKeepsItsOwnSessionAndNotification() {
        TrackingService.start(context)
        waitFor("Pause")
        val original = current
        val oldPause = context.awaitAction(TRACK_ID, "Pause")
        runBlocking {
            // Start at the first instant the UI can offer tracking again, before cleanup returns.
            val restart = launch(Dispatchers.Unconfined) {
                TrackingService.live.first { it.running == null }
                TrackingService.start(context, tags = listOf("Reading"))
            }
            TrackingService.command(context, TrackingService.DISCARD, run = original)
            withTimeout(10_000) { restart.join() }
        }
        ui.waitUntil(10_000) { TrackingService.live.value.running?.tags == listOf("Reading") }
        assertNotEquals(original.id, current.id)
        val note = runBlocking { context.awaitNotice(TRACK_ID, current.start) }
        assertNotEquals(oldPause, note.actions.single { it.title == "Pause" }.actionIntent)
        oldPause.send()
        barrier("New session")
        assertFalse(current.paused)
        assertEquals(current, store.checkpoint()?.run)
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun checkpointDiscardBelongsToTheSessionShownWhenThePromptOpened() {
        val first = Running(now() - HOUR, Preferences())
        store.begin(first)
        waitFor("Save to journal")
        tap("Discard session")
        waitFor("Discard session?")
        store.end(first.id, null)
        val second = first.copy(id = newId())
        store.begin(second)
        ui.activityRule.scenario.recreate()
        waitFor("Save to journal")
        ui.onNodeWithText("Discard session?").assertDoesNotExist()
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[SleepModel::class.java] }
        for (choice in Recovery.entries) {
            ui.runOnIdle { model.recover(first, choice) }
            ui.waitUntil(5000) { model.operation == null }
            assertEquals(second, store.checkpoint()?.run)
        }
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
        tap("Discard session")
        ui.onNodeWithText("Discard").performClick()
        waitFor("Start sleep tracking")
        assertNull(store.checkpoint())
    }
}
