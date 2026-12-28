package com.seemantgeolabs.xpsleep

import android.app.AlarmManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.ScheduledStart
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.platform.timebase
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GoalAlarmFlowTest : TrackingFixture() {
    private val system get() = context.getSystemService(AlarmManager::class.java)

    @Test fun reviewRetainsTagsAndExtraRestAndSetsOneRealAlarmAtSessionStart() {
        val settings = store.configure { it.copy(goalMin = 435, delayMin = 10, alarmDefaults = Alarm(tone = Tone.HARP)) }
        tap("Add tags")
        tap("Reading")
        ui.onNodeWithText("Done").performClick()
        tap("Sleep goal alarm")
        waitFor("If you start now")
        ui.onNodeWithText("7 h 15 min").assertExists()
        ui.onNodeWithText("10 min").assertExists()
        ui.onNodeWithText("Harp").assertExists()
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(15f) }
        ui.activityRule.scenario.recreate()
        waitFor("15 min")
        assertNull(clock.book.planned)
        assertNull(store.state.value.active)
        ui.onNodeWithText("Start & set alarm").performClick()
        waitFor("Pause")
        val active = requireNotNull(TrackingService.live.value.running)
        val alarm = clock.book.alarms.single()
        assertEquals(listOf("Reading"), active.tags)
        assertEquals(0, active.napMin)
        assertNull(active.napAlarmId)
        assertEquals(alarm.id, active.goalAlarmId)
        assertEquals(active.start + 10 * MINUTE, active.delayUntil)
        assertEquals(settings.goalAlarm(15).toAlarm(active.start, settings).copy(id = alarm.id), alarm)
        assertEquals(active.start + 480 * MINUTE, alarm.fixed)
        assertEquals(alarm.fixed, system.nextAlarmClock?.triggerTime)
        tap("End sleep")
        ui.onNodeWithText("Your sleep goal alarm stays set", substring = true).assertExists()
        ui.onNodeWithText("End & save").performClick()
        waitFor("Sleep report")
        assertFalse(requireNotNull(store.session(active.id)).night.nap)
        assertEquals(alarm, clock.book.alarms.single())
        assertEquals(alarm.fixed, system.nextAlarmClock?.triggerTime)
        shortcut("sleep")
        waitFor("Sleep goal alarm")
        tap("Sleep goal alarm")
        waitFor("Add alarm")
        ui.onNodeWithText("Smart wake-up · 20 min").assertDoesNotExist()
        tap("Next 7 days")
        waitFor("Times follow your phone’s time zone. Tap a repeating alarm to change just that date.")
        ui.onNodeWithText("Smart wake-up from ", substring = true).assertDoesNotExist()
        ui.onAllNodesWithText(" · Sleep goal", substring = true).assertCountEquals(2)
        tap("Next 7 days")
        tap("Cancel")
        ui.onNodeWithText("Keep alarm").performClick()
        assertEquals(alarm.fixed, system.nextAlarmClock?.triggerTime)
        tap("Cancel")
        ui.onNodeWithText("Cancel alarm").performClick()
        ui.waitUntil(5000) { clock.book.alarms.isEmpty() }
        assertNull(system.nextAlarmClock)
    }

    @Test fun timerOnlyKeepsAnEarlierAlarmAndCancellingTheGoalKeepsTheTimer() {
        val other = Alarm(kind = AlarmKind.TEST, fixed = now() + 45 * MINUTE, smartMin = 0)
        clock.schedule(other)
        store.configure { it.copy(timerOnly = true, delayMin = 30) }
        shortcut("alarms")
        waitFor("Sleep goal alarm")
        tap("Sleep goal alarm")
        waitFor("Timer only. Sensors and smart wake-up are off.")
        ui.onNodeWithText("Another alarm is set for", substring = true).assertExists()
        ui.onNodeWithText("Smart wake-up").assertDoesNotExist()
        ui.onNodeWithText("Start & set alarm").performClick()
        waitFor("Pause")
        val active = requireNotNull(TrackingService.live.value.running)
        assertTrue(active.prefs.timerOnly)
        val goal = clock.book.alarms.single { it.kind == AlarmKind.GOAL }
        assertEquals(active.start + 8 * HOUR, goal.fixed)
        assertEquals(0, goal.smartMin)
        assertEquals(other.fixed, system.nextAlarmClock?.triggerTime)
        clock.remove(other.id)
        assertEquals(goal.fixed, system.nextAlarmClock?.triggerTime)
        shortcut("alarms")
        waitFor("Cancel")
        tap("Cancel")
        ui.onNodeWithText("Cancel alarm").performClick()
        ui.waitUntil(5000) { clock.book.planned == null }
        assertEquals(active.id, TrackingService.live.value.running?.id)
    }

    @Test fun wakingUpOrDiscardingDoesNotGiveTheGoalAlarmToTheNextSession() {
        val prefs = store.configure { it.copy(endRule = EndRule(60)) }
        tap("Sleep goal alarm")
        ui.onNodeWithText("Tracking will end after 1 h, before the alarm.").assertExists()
        ui.onNodeWithText("Start & set alarm").performClick()
        waitFor("Pause")
        val alarm = clock.book.alarms.single()
        val first = requireNotNull(store.state.value.active)
        TrackingService.start(context, goal = prefs.goalAlarm(20))
        waitFor("Tracking already started. No new alarm was set.")
        assertEquals(first.id, store.state.value.active?.id)
        assertEquals(listOf(alarm), clock.book.alarms)
        tap("Discard session")
        ui.onNodeWithText("Your sleep goal alarm stays set", substring = true).assertExists()
        ui.onNodeWithText("Discard").performClick()
        waitFor("Start sleep tracking")
        assertEquals(alarm.fixed, system.nextAlarmClock?.triggerTime)
        TrackingService.start(context)
        waitFor("Pause")
        val second = requireNotNull(store.state.value.active)
        assertNotEquals(first.id, second.id)
        assertNull(second.goalAlarmId)
        assertFalse(second.canEvaluate(alarm))
        assertEquals(listOf(alarm), clock.book.alarms)
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun anExpiredCheckpointSavesAtTheConfiguredLimitAndLeavesTheGoalArmed() {
        val settings = store.configure { it.copy(timerOnly = true, endRule = EndRule(60)) }
        val start = now() - 2 * HOUR
        val alarm = settings.goalAlarm().toAlarm(start, settings)
        val run = Running(start, settings.forSession(false, false, false), clock = context.timebase(), goalAlarmId = alarm.id)
        store.begin(run, alarm, settings)
        waitFor("Save at time limit")
        ui.onNodeWithText("The timer reached its 1 h limit.", substring = true).assertExists()
        ui.onNodeWithText("Resume tracking").assertDoesNotExist()
        ui.onNodeWithText("Save to last checkpoint").assertDoesNotExist()
        tap("Save at time limit")
        waitFor("Confirm sleep time")
        val saved = requireNotNull(store.session(run.id)).night
        assertEquals(start + HOUR, saved.end)
        assertTrue(saved.pendingTimer)
        assertNull(store.state.value.active)
        assertEquals(alarm.fixed, system.nextAlarmClock?.triggerTime)
        assertEquals(listOf(alarm), clock.book.alarms)
    }

    @Test fun repeatedCountdownOrStalePreferencesRollBackTheActiveRecordAndNapChoices() {
        val settings = store.state.value.prefs
        val start = now()
        val first = settings.goalAlarm().toAlarm(start, settings)
        val second = settings.goalAlarm(20).toAlarm(start, settings)
        clock.schedule(first)
        val run = Running(start, settings, goalAlarmId = second.id)
        assertThrows(IllegalArgumentException::class.java) { store.begin(run, first, settings) }
        assertThrows(IllegalArgumentException::class.java) { store.begin(run, second, settings.copy(timerOnly = true)) }
        assertThrows(IllegalArgumentException::class.java) { store.begin(run, second, settings) }
        assertNull(store.checkpoint())
        assertEquals(first.fixed, system.nextAlarmClock?.triggerTime)
        assertEquals(listOf(first), clock.book.alarms)
        val nap = NapSettings(50, true)
        val expired = nap.toAlarm(start - 2 * HOUR, settings)
        assertThrows(IllegalArgumentException::class.java) {
            store.begin(Running(start, settings, napMin = 50, napAlarmId = expired.id), expired, settings, nap)
        }
        SleepStore(context).use { cold ->
            assertNull(cold.trackingState().active)
            assertEquals(settings, cold.trackingState().prefs)
        }
        assertEquals(settings, store.open().prefs)
        assertNull(store.state.value.active)
        assertEquals(listOf(first), clock.book.alarms)
    }

    @Test fun selectionOfOnlyRoomSensorsMakesTheGoalAFixedAlarm() {
        store.configure { it.copy(motion = false) }
        tap("Sleep goal alarm")
        waitFor("Smart wake-up needs motion, sonar or a heart rate sensor.")
        ui.onNodeWithText("Smart wake-up").assertDoesNotExist()
        ui.onNodeWithText("Start & set alarm").performClick()
        waitFor("Pause")
        val run = requireNotNull(store.state.value.active)
        val goal = clock.book.alarms.single()
        assertEquals(0, goal.smartMin)
        assertEquals(run.start + 8 * HOUR, goal.fixed)
    }

    @Test fun decliningASingleFixedWakeTimeLeavesTheUsualTrackingActionAlone() {
        tap("Sleep goal alarm")
        tap("Smart wake-up")
        ui.onNodeWithText("Wake at ", substring = true).assertExists()
        ui.onNodeWithText("Cancel").performClick()
        assertNull(store.state.value.active)
        assertNull(clock.book.planned)
        tap("Start sleep tracking")
        waitFor("Pause")
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun staleSettingsCannotSilentlyChangeASessionWhilePermissionsAreBeingGranted() {
        val original = store.state.value.prefs.goalAlarm()
        store.configure { it.copy(goalMin = 390) }
        TrackingService.start(context, goal = original)
        ui.waitUntil(10_000) { TrackingService.live.value.error?.contains("Review the alarm again") == true }
        assertNull(clock.book.planned)
        assertNull(store.state.value.active)
        assertThrows(IllegalArgumentException::class.java) { TrackingService.start(context, NapSettings(), goal = original) }
        val bedtime = ScheduledStart.Bedtime(now(), store.open().prefs.bedtimeStart())
        val smart = ScheduledStart.Smart(now(), Alarm())
        for (request in listOf(bedtime, smart)) {
            assertThrows(IllegalArgumentException::class.java) { TrackingService.start(context, scheduled = request, goal = original) }
            assertThrows(IllegalArgumentException::class.java) { TrackingService.start(context, NapSettings(), scheduled = request) }
            assertThrows(IllegalArgumentException::class.java) { TrackingService.start(context, tags = listOf("Rest"), scheduled = request) }
            assertThrows(IllegalArgumentException::class.java) { TrackingService.start(context, review = byteArrayOf(), scheduled = request) }
        }
    }

    @Test fun permissionResultsCannotStartSensorsAfterATimerRequestOrResumeTheWrongSession() {
        store.configure { it.copy(timerOnly = true) }
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[SleepModel::class.java] }
        ui.runOnIdle {
            model.requestStart()
            val reviewed = requireNotNull(model.startRequest)
            assertTrue(reviewed.prefs.timerOnly)
            store.configure { it.copy(timerOnly = false) }
            model.begin(reviewed)
            model.begin(reviewed)
            assertNull(model.startRequest)
        }
        ui.waitForIdle()
        assertNull(TrackingService.live.value.running)
        assertNull(store.checkpoint())
        val version = store.state.value.startVersion()
        val run = Running(now() - HOUR, Preferences())
        store.begin(run)
        ui.runOnIdle {
            model.requestStart(resume = run.copy(id = newId()))
            assertNull(model.startRequest)
        }
        assertFalse(version.contentEquals(store.state.value.startVersion()))
        TrackingService.start(context, review = version)
        ui.waitUntil(10_000) { TrackingService.live.value.error?.contains("tracking setup changed") == true }
        assertEquals(run, store.state.value.active)
        assertNull(TrackingService.live.value.running)
        assertNull(clock.book.planned)
    }
}
