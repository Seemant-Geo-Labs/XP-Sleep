package com.seemantgeolabs.xpsleep

import android.app.AlarmManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.TRACK_ID
import com.seemantgeolabs.xpsleep.platform.timebase
import com.seemantgeolabs.xpsleep.tracking.ResumeTimer
import com.seemantgeolabs.xpsleep.tracking.Tracker
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimedPauseFlowTest : TrackingFixture() {
    private val active get() = requireNotNull(TrackingService.live.value.running)
    private val events get() = requireNotNull(store.checkpoint()).events
    private val system get() = context.getSystemService(AlarmManager::class.java)

    private fun alarmFor(run: Running): PendingIntent {
        val intent = Intent(context, TrackingService::class.java).setAction(ResumeTimer.CHECK)
            .addCategory("${run.id}:${run.pauseRevision}")
        return requireNotNull(PendingIntent.getService(context, ResumeTimer.CHECK.hashCode(), intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE))
    }

    private fun barrier(text: String) {
        TrackingService.command(context, TrackingService.MARK, text)
        ui.waitUntil(5000) { events.any { it.note == text } }
    }

    @Test fun selectingABreakLeavesTheAlarmArmedAndIgnoresEarlyAndOldActions() {
        val goal = store.open().prefs.goalAlarm()
        TrackingService.start(context, goal = goal)
        waitFor("Pause for")
        val before = active
        val planned = requireNotNull(clock.book.planned)
        val originalPause = context.awaitAction(TRACK_ID, "Pause")
        tap("Pause for")
        ui.onNode(hasText("15 min") and hasAnyAncestor(isPopup())).performClick()
        waitFor("Resume")
        val paused = active
        val deadline = requireNotNull(paused.resumeAt)
        assertTrue(paused.paused)
        assertEquals(before.pauseRevision + 1, paused.pauseRevision)
        assertEquals(events.single { it.type == EventType.PAUSE }.at + 15 * MINUTE, deadline)
        val timer = alarmFor(paused)
        val notice = runBlocking { context.awaitNotice(TRACK_ID, deadline) }
        assertTrue(notice.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        val resume = notice.actions.single { it.title == "Resume" }.actionIntent
        assertEquals(planned.at, system.nextAlarmClock.triggerTime)
        originalPause.send()
        timer.send()
        TrackingService.command(context, TrackingService.PAUSE, "5", paused)
        barrier("Still paused")
        assertEquals(paused, active)
        ui.activityRule.scenario.recreate()
        waitFor("Resume")
        ui.onNodeWithText("Resumes in", substring = true).assertExists()
        ui.onNodeWithText("Pause for").assertDoesNotExist()
        tap("Resume")
        waitFor("Pause for")
        resume.send()
        timer.send()
        TrackingService.command(context, TrackingService.PAUSE, "2")
        TrackingService.command(context, TrackingService.PAUSE, "bad")
        barrier("Resumed manually")
        assertFalse(active.paused)
        assertNull(active.resumeAt)
        assertEquals(2, active.pauseRevision)
        val running = runBlocking { context.awaitNotice(TRACK_ID, active.start) }
        assertFalse(running.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        tap("Pause")
        waitFor("Resume")
        timer.send()
        barrier("Second pause")
        assertTrue(active.paused)
        assertNull(active.resumeAt)
        assertEquals(planned, clock.book.planned)
        assertEquals(planned.at, system.nextAlarmClock.triggerTime)
        assertEquals(listOf(EventType.PAUSE, EventType.RESUME, EventType.PAUSE),
            events.map { it.type }.filter { it == EventType.PAUSE || it == EventType.RESUME })
    }

    private fun paused(deadline: Long, timer: Boolean = false): Running {
        val start = deadline - 6 * MINUTE
        val settings = Preferences(timerOnly = timer).forSession(false, false, false)
        val run = Running(start, settings, clock = context.timebase())
        val saved = requireNotNull(run.changePause(start + MINUTE, 5, 0))
        val reading = if (timer) null else Sample(start, 60, Phase.QUIET, movement = 0)
        store.begin(saved)
        store.append(saved, reading, listOf(Event(start, EventType.START), Event(start + MINUTE, EventType.PAUSE)))
        return saved
    }

    @Test fun aRecoveredBreakEndsAtItsDeadlineAndPublishesFreshNotificationControls() {
        val deadline = now() + 13_000
        val saved = paused(deadline)
        waitFor("Resume tracking")
        tap("Resume tracking")
        waitFor("Resume")
        assertEquals(saved.id, active.id)
        assertNull(TrackingService.live.value.signals.movement)
        val resume = context.awaitAction(TRACK_ID, "Resume")
        val timer = alarmFor(active)
        assertTrue(now() < deadline)
        assertNull(system.nextAlarmClock)
        ui.waitUntil(20_000) { TrackingService.live.value.running?.paused == false }
        assertTrue(now() in deadline..deadline + 5000)
        assertEquals(saved.id, active.id)
        assertTrue(active.needsSensors)
        assertNull(active.resumeAt)
        waitFor("Pause for")
        timer.send()
        resume.send()
        barrier("Stale controls")
        assertEquals(2, active.pauseRevision)
        assertEquals(deadline, events.single { it.type == EventType.RESUME }.at)
        val paused = requireNotNull(store.checkpoint()).samples.single { it.phase == Phase.PAUSED }
        assertEquals(300, paused.seconds)
        assertEquals(deadline - 5 * MINUTE, paused.at)
        assertNull(clock.book.planned)
    }

    @Test fun savingAnInterruptedTimerEndsItsPauseOnceWithoutRestartingTracking() {
        val deadline = now() - 2 * MINUTE
        val saved = paused(deadline, timer = true)
        waitFor("The timed pause has ended.")
        tap("Save to journal")
        ui.waitUntil(8000) { store.open().active == null }
        val session = requireNotNull(store.session(saved.id))
        assertTrue(session.night.pendingTimer)
        assertTrue(session.night.end >= deadline + 2 * MINUTE)
        assertEquals(300, session.pausedSeconds())
        assertEquals(deadline, session.events.single { it.type == EventType.RESUME }.at)
        assertTrue(session.samples.isEmpty())
        assertNull(TrackingService.live.value.running)
        assertNull(system.nextAlarmClock)
    }

    @Test fun directSaveIncludesTheScheduledBreakAndStopsBeforeAnUnobservedDelay() {
        val deadline = now() - 10 * MINUTE
        val saved = paused(deadline)
        store.append(saved, events = listOf(Event(deadline - 3 * MINUTE, EventType.NOTE, "During break")))
        waitFor("The timed pause has ended.")
        tap("Save to journal")
        ui.waitUntil(8000) { store.open().active == null }
        val entry = requireNotNull(store.session(saved.id))
        assertEquals(deadline, entry.night.end)
        assertEquals(300, entry.pausedSeconds())
        assertEquals(60, entry.night.sleepSec)
        assertEquals(0, entry.night.unknownSec)
        assertEquals(Sample(deadline - 5 * MINUTE, 300, Phase.PAUSED), entry.samples.last())
        assertEquals("During break", entry.events.single { it.type == EventType.NOTE }.note)
        assertNull(TrackingService.live.value.running)
    }

    @Test fun expiredTrackingHonorsTheFinishLimitEvenWithANoteDuringTheLastPause() {
        val start = now() - 80 * MINUTE
        val prefs = Preferences(endRule = EndRule(limitMin = 60))
        val run = Running(start, prefs, clock = context.timebase())
        val at = start + 56 * MINUTE
        val saved = requireNotNull(run.changePause(at, 5, 0))
        store.begin(saved)
        store.append(saved, Sample(start, 56 * 60, Phase.QUIET, movement = 0),
            listOf(Event(at, EventType.PAUSE), Event(at + 2 * MINUTE, EventType.NOTE)))
        waitFor("Resume tracking")
        tap("Resume tracking")
        ui.waitUntil(8000) { store.open().active == null }
        val session = requireNotNull(store.session(run.id))
        assertEquals(start + HOUR, session.night.end)
        assertEquals(240, session.pausedSeconds())
        assertEquals(0, session.night.unknownSec)
        assertEquals(Sample(at, 240, Phase.PAUSED), session.samples.last())
        assertTrue(session.events.none { it.type == EventType.RESUME })
        assertNull(TrackingService.live.value.running)
    }

    @Test fun resumeAfterTheDeadlineKeepsTheGapAndHonorsBatteryReserve() = runBlocking {
        val deadline = now() - 10 * MINUTE
        paused(deadline)
        val cp = requireNotNull(store.checkpoint())
        Tracker(context, this, cp, false).use { engine ->
            engine.start(true, Battery(4, false))
            assertTrue(engine.checkPause(engine.time()))
            assertTrue(engine.run.savingPower)
            assertFalse(engine.run.paused)
            assertFalse(engine.run.needsSensors)
            assertEquals("", engine.tick(engine.time()).signals.motionStatus)
            engine.updateBattery(Battery(50, true))
            assertTrue(engine.run.needsSensors)
            val session = requireNotNull(engine.finish(false, engine.time()))
            assertEquals(300, session.pausedSeconds())
            assertEquals(60, session.night.sleepSec)
            assertTrue(session.night.unknownSec >= 600)
        }
    }

    @Test fun changingModesKeepsTheGestureChoiceButATimerOnlyRecordsPauseMarkers() {
        tap("Tracking setup")
        tap("Flip to pause")
        ui.waitUntil(5000) { store.open().prefs.flipPause }
        tap("Phone motion")
        waitFor("Turn on Phone motion to use this gesture.")
        assertTrue(store.open().prefs.flipPause)
        ui.onNodeWithText("Flip to pause").assertIsNotEnabled().assertIsOff()
        tap("Phone motion")
        ui.waitUntil(5000) { store.open().prefs.motion }
        ui.onNodeWithText("Flip to pause").assertIsEnabled().assertIsOn()
        tap("Timer only")
        ui.waitUntil(5000) { store.open().prefs.timerOnly }
        ui.onNodeWithText("Flip to pause").assertDoesNotExist()
        back()
        waitFor("Start sleep timer")
        tap("Start sleep timer")
        waitFor("Pause for")
        assertFalse(active.prefs.flipPause)
        assertTrue(store.open().prefs.flipPause)
        tap("Pause for")
        ui.onNode(hasText("5 min") and hasAnyAncestor(isPopup())).performClick()
        waitFor("Resume")
        assertTrue(active.paused)
        assertNotNull(active.resumeAt)
        tap("Resume")
        waitFor("Pause for")
        assertFalse(active.needsSensors)
        assertTrue(requireNotNull(store.checkpoint()).samples.isEmpty())
        assertEquals(1, events.count { it.type == EventType.PAUSE })
        assertEquals(1, events.count { it.type == EventType.RESUME })
    }
}
