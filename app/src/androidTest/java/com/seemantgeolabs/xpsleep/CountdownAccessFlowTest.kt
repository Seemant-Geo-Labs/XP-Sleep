package com.seemantgeolabs.xpsleep

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.granted
import com.seemantgeolabs.xpsleep.sensors.sensorAccess
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run once without microphone access, then with an isolated emulator audio input. */
@RunWith(AndroidJUnit4::class)
class CountdownAccessFlowTest : TrackingFixture() {
    private val choice = NapSettings(duration = 20, waitForRest = true, smartMin = 10, useDefaults = true)
    private val available get() = context.granted(Manifest.permission.RECORD_AUDIO)
    private val review = "Without sensor access, the alarm will ring at "
    private val fallback = "No activity sensor was available at the start. This alarm uses a fixed time."

    private fun sonar(motion: Boolean = false): Preferences {
        if (available) {
            require(Build.HARDWARE == "ranchu")
            val audio = context.getSystemService(AudioManager::class.java)
            require(audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 1)
        }
        return store.configure { it.copy(motion = motion, sonar = true, delayMin = 15, napDefaults = choice,
            alarmDefaults = Alarm(tone = Tone.HARP, smartMin = 30)) }
    }

    private fun assertFallback(expected: Boolean) {
        if (expected) waitFor(fallback) else ui.onNodeWithText(fallback).assertDoesNotExist()
        val run = requireNotNull(TrackingService.live.value.running)
        assertEquals(expected, run.fixedWithoutSensor)
        assertEquals(run, store.checkpoint()?.run)
        val due = requireNotNull(clock.book.armed)
        assertEquals(due.at, context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime)
        assertEquals(due.at, due.alarm.fixed)
        assertEquals(Tone.HARP, due.alarm.tone)
    }

    private fun reviewAccess() {
        val hint = ui.onNodeWithText(review, substring = true)
        if (available) hint.assertDoesNotExist() else hint.assertExists()
        ui.onNodeWithText("Cancel").performClick()
        waitFor("Start sleep tracking")
        assertNull(store.open().active)
        assertNull(clock.book.planned)
    }

    @Test fun aSonarNapUsesTheSelectedDurationWhenAndroidDeniesTheOnlyActivitySource() {
        val settings = sonar()
        tap("Take a nap")
        waitFor("Wait for rest")
        reviewAccess()
        TrackingService.start(context, nap = choice)
        waitFor("Pause")
        assertFallback(!available)
        val run = requireNotNull(store.open().active)
        val alarm = clock.book.alarms.single()
        assertEquals(alarm.id, run.napAlarmId)
        assertEquals(available, run.powerNap)
        assertEquals(if (available) 10 else 0, alarm.smartMin)
        assertEquals(run.start + (if (available) 45 else 20) * MINUTE, alarm.fixed)
        assertEquals(settings, store.open().prefs)
        if (!available) waitFor("Microphone off for this session")
        tap("Pause")
        waitFor("Resume")
        tap("Resume")
        waitFor("Pause")
        assertEquals(alarm, clock.book.armed?.alarm)
        assertFallback(!available)
    }

    @Test fun aSonarGoalKeepsSettlingAndExtraRestWhenOnlySmartWakeUpNeedsAccess() {
        val settings = sonar()
        tap("Sleep goal alarm")
        waitFor("Smart wake-up")
        reviewAccess()
        val goal = settings.goalAlarm(10)
        TrackingService.start(context, goal = goal)
        waitFor("Pause")
        assertFallback(!available)
        val run = requireNotNull(store.open().active)
        val alarm = clock.book.alarms.single()
        assertEquals(alarm.id, run.goalAlarmId)
        assertEquals(available, alarm.options.goalFirst)
        assertEquals(if (available) 30 else 0, alarm.smartMin)
        assertEquals(run.start + (if (available) 535 else 505) * MINUTE, alarm.fixed)
        assertEquals(run.start + 15 * MINUTE, run.delayUntil)
        assertEquals(settings, store.open().prefs)
    }

    @Test fun anAvailableMotionSensorKeepsTheNapWindowWhenMicrophoneAccessIsOff() {
        sonar(motion = true)
        tap("Take a nap")
        waitFor("Wait for rest")
        ui.onNodeWithText(review, substring = true).assertDoesNotExist()
        ui.onNodeWithText("Cancel").performClick()
        TrackingService.start(context, nap = choice)
        waitFor("Pause")
        assertFallback(false)
        val run = requireNotNull(store.open().active)
        assertTrue(run.powerNap)
        assertEquals(choice.deadline(run.start), clock.book.armed?.at)
    }

    /** Return a denial through Android's result callback without changing the emulator's saved permission decisions. */
    @Test fun confirmingTheNapCompletesTheReviewAndArmsExactlyOneAlarmAfterThePermissionResult() {
        val settings = sonar()
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[SleepModel::class.java] }
        val response = Intent()
            .putExtra("android.content.pm.extra.REQUEST_PERMISSIONS_NAMES", arrayOf(Manifest.permission.RECORD_AUDIO))
            .putExtra("android.content.pm.extra.REQUEST_PERMISSIONS_RESULTS", intArrayOf(PackageManager.PERMISSION_DENIED))
        val request = IntentFilter("android.content.pm.action.REQUEST_PERMISSIONS")
        val monitor = instrument.addMonitor(request, Instrumentation.ActivityResult(Activity.RESULT_OK, response), true)
        try {
            tap("Take a nap")
            waitFor("Start nap")
            ui.onNodeWithText("Start nap").performClick()
            waitFor("Pause")
            assertEquals(if (available) 0 else 1, monitor.hits)
            assertNull(model.startRequest)
            assertFalse(model.requestingPermissions)
            assertFallback(!available)
            val run = requireNotNull(store.checkpoint()).run
            val alarm = clock.book.alarms.single()
            assertEquals(run.napAlarmId, alarm.id)
            assertEquals(if (available) choice.deadline(run.start) else choice.durationEnd(run.start), alarm.fixed)
            assertEquals(settings, store.open().prefs)
            ui.activityRule.scenario.recreate()
            waitFor("Pause")
            assertEquals(alarm, clock.book.alarms.single())
            assertFallback(!available)
        } finally {
            instrument.removeMonitor(monitor)
        }
    }

    @Test fun aPrimarySensorNeedsBluetoothAccessToExtendTheNapWhenOnlyRoomLightIsAvailable() {
        val settings = store.configure { it.copy(motion = false, bleAddress = "11:22:33:44:55:66",
            alarmDefaults = Alarm(tone = Tone.HARP)) }
        val bluetooth = context.sensorAccess(settings).bluetooth
        tap("Take a nap")
        waitFor("Wait for rest")
        ui.onNodeWithText(review, substring = true).assertDoesNotExist()
        tap("Wait for rest")
        val hint = ui.onNodeWithText(review, substring = true)
        if (bluetooth) hint.assertDoesNotExist() else hint.assertExists()
        ui.onNodeWithText("Cancel").performClick()
        TrackingService.start(context, nap = choice)
        waitFor("Pause")
        assertFallback(!bluetooth)
        val run = requireNotNull(store.open().active)
        assertEquals(run.start + (if (bluetooth) 45 else 20) * MINUTE, clock.book.armed?.at)
        assertEquals(bluetooth, run.powerNap)
        assertEquals(settings.copy(napDefaults = choice), store.open().prefs)
    }
}
