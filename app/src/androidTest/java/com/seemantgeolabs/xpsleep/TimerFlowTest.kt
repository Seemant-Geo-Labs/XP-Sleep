package com.seemantgeolabs.xpsleep

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.timebase
import com.seemantgeolabs.xpsleep.sensors.Signals
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimerFlowTest : TrackingFixture() {
    @Test fun timerDoesNotRequestOptionalSensorsAndKeepsChoicesForTheNextNight() {
        val chosen = Preferences(noise = true, clips = true, sonar = true, bleAddress = "10:20:30:40:50:60",
            oximeter = BleSensor("Oximeter", "10:20:30:40:50:61"))
        store.configure { chosen }
        tap("Tracking setup")
        tap("Timer only")
        ui.waitUntil(5000) { store.state.value.prefs.timerOnly }
        ui.onNodeWithText("Test sensors").assertDoesNotExist()
        back()
        waitFor("Start sleep timer")
        assertEquals("Start sleep timer", widgetLabel())
        tap("Start sleep timer")
        waitFor("Pause")
        val live = TrackingService.live.value
        val run = requireNotNull(live.running)
        assertEquals(chosen.copy(timerOnly = true).forSession(false, false, false), run.prefs)
        assertEquals(Signals(), live.signals)
        ui.onNodeWithText("Live readings").assertDoesNotExist()
        tap("Pause")
        waitFor("Resume")
        tap("Resume")
        waitFor("Pause")
        tap("End sleep")
        ui.onNodeWithText("End & save").performClick()
        waitFor("Confirm sleep time")
        val saved = requireNotNull(store.session(run.id))
        assertTrue(saved.samples.isEmpty() && saved.requested.isEmpty())
        assertTrue(saved.night.pendingTimer)
        assertTrue(saved.events.map { it.type }.containsAll(listOf(EventType.PAUSE, EventType.RESUME, EventType.STOP)))
        shortcut("sleep")
        waitFor("Start sleep timer")
        tap("Tracking setup")
        tap("Timer only")
        waitFor("Test sensors")
        assertEquals(chosen, store.state.value.prefs)
        assertEquals("Start sleep tracking", widgetLabel())
    }

    @Test fun interruptedTimerCanBeSavedConfirmedAdjustedAndRevertedWithoutLosingMarkers() {
        val run = Running(now() - 120 * MINUTE, Preferences(timerOnly = true).forSession(false, false, false),
            clock = context.timebase())
        val markers = listOf(Event(run.start, EventType.START), Event(run.start + MINUTE, EventType.PAUSE),
            Event(run.start + 11 * MINUTE, EventType.RESUME), Event(run.start + HOUR, EventType.NOTE, "Kept marker"))
        store.begin(run)
        store.append(run, events = markers)
        waitFor("Save to journal")
        tap("Save to journal")
        waitFor("Confirm sleep time")
        val saved = requireNotNull(store.session(run.id))
        assertTrue(saved.night.pendingTimer)
        assertTrue(saved.night.totalSec in 7200..7259)
        tap("Confirm sleep time")
        ui.onNodeWithContentDescription("One minute more awake").performClick()
        ui.activityRule.scenario.recreate()
        waitFor("11 min")
        ui.onNodeWithText("Confirm").performClick()
        waitFor("Sleep time confirmed by you")
        assertEquals(saved.withTimerEstimate(11), store.session(run.id))
        tap("Adjust sleep time")
        ui.onNodeWithContentDescription("One minute less awake").performClick()
        ui.onNodeWithText("Confirm").performClick()
        ui.waitUntil(5000) { store.session(run.id) == saved.withTimerEstimate(10) }
        tap("Adjust sleep time")
        ui.onNodeWithText("Remove sleep time").performClick()
        waitFor("Confirm sleep time")
        assertEquals(saved, store.session(run.id))
        tap("Edit times, notes and tags")
        ui.onNodeWithText("Notes").performScrollTo().performTextInput("My timer")
        tap("Save changes")
        waitFor("My timer")
        assertEquals(markers, store.session(run.id)?.events)
        shortcut("journal")
        waitFor("Timers")
        ui.onNodeWithText("Timers").performClick()
        ui.onNodeWithText("Timer · 2 h").assertExists()
    }

    @Test fun timerNapUsesJustTheSelectedDurationAndPreservesSmartNapPreferences() {
        val original = NapSettings(30, true, 10)
        store.configure { it.copy(napDefaults = original, timerOnly = true) }
        waitFor("Start sleep timer")
        shortcut("nap")
        waitFor("Nap timer")
        ui.onNodeWithText("Wait for rest").assertDoesNotExist()
        ui.onNodeWithText("Power nap").assertDoesNotExist()
        ui.onNodeWithText("Start nap").performClick()
        waitFor("Pause")
        val run = requireNotNull(store.open().active)
        val due = requireNotNull(clock.book.planned)
        assertFalse(run.powerNap)
        assertEquals(0, due.alarm.smartMin)
        assertEquals(run.start + 30 * MINUTE, due.at)
        assertEquals(original, store.open().prefs.napDefaults)
        tap("Discard session")
        ui.onNodeWithText("Discard").performClick()
        waitFor("Start sleep timer")
        assertNull(clock.book.planned)
    }

    @Test fun lightOnlyCannotAddSettlingTimeOrASmartWindowToANap() {
        val choices = NapSettings(duration = 20, waitForRest = true, smartMin = 10, useDefaults = true)
        store.configure { it.copy(napDefaults = choices, motion = false, alarmDefaults = Alarm(tone = Tone.HARP)) }
        shortcut("nap")
        waitFor("Nap timer")
        ui.onNodeWithText("Wait for rest").assertDoesNotExist()
        ui.onNodeWithText("Power nap").assertDoesNotExist()
        ui.onNodeWithText("Alarm at ", substring = true).assertExists()
        ui.onNodeWithText("Harp").assertExists()
        ui.onNodeWithText("Start nap").performClick()
        waitFor("Pause")
        val active = requireNotNull(store.open().active)
        val due = requireNotNull(clock.book.planned)
        assertTrue(active.prefs.light)
        assertFalse(active.prefs.timerOnly)
        assertFalse(active.powerNap)
        assertEquals(Tone.HARP, due.alarm.tone)
        assertEquals(0, due.alarm.smartMin)
        assertEquals(active.start + choices.duration * MINUTE, due.at)
        assertEquals(choices, store.open().prefs.napDefaults)
        tap("Discard session")
        ui.onNodeWithText("Discard").performClick()
        waitFor("Start sleep tracking")
        assertNull(clock.book.planned)
    }
}
