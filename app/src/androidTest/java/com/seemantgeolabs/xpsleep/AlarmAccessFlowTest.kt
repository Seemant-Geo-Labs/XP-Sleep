package com.seemantgeolabs.xpsleep

import android.media.AudioManager
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.alarmAccess
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlarmAccessFlowTest : TrackingFixture() {
    private val minute get() = (now() + 3 * HOUR).local().toLocalTime().minutes()

    @Test fun aMissingFileCanBeFixedFromSleepBeforeOrDuringTracking() {
        val missing = Alarm(minute = minute, tone = Tone.LOCAL, audioUri = "content://unavailable/alarm")
        val issue = AlarmIssue.AUDIO_FILE.message
        assertEquals(AlarmIssue.AUDIO_FILE, context.alarmAccess().warning(missing))
        clock.schedule(missing)
        waitFor(issue)
        tap("Start sleep tracking")
        try {
            waitFor("Pause")
            waitFor(issue)
            tap("Review settings")
            waitFor("Alarm check")
            waitFor(issue)
            tap("Audio file · 80%${if (context.alarmAccess().vibrator) " · vibration" else ""}")
            waitFor("Edit alarm")
            tap("Sound and light")
            waitFor("Check this file with Test these settings. If it can’t open, a built-in tone will play.")
            tap("Flute")
            ui.onNodeWithText("Save alarm").performClick()
            waitFor("Alarm check")
            ui.waitUntil(5000) { clock.book.planned?.alarm?.tone == Tone.FLUTE }
            assertEquals("", clock.book.planned?.alarm?.audioUri)
            ui.onNodeWithText(issue).assertDoesNotExist()
            back()
            waitFor("Pause")
            ui.onNodeWithText(issue).assertDoesNotExist()
        } finally {
            if (TrackingService.live.value.running != null) TrackingService.command(context, TrackingService.DISCARD)
        }
        waitFor("Start sleep tracking")
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun lockScreenTestCanBeScheduledAndCanceledWithoutAffectingTheNextWakeUp() {
        val regular = Alarm(minute = minute, days = 127)
        clock.schedule(regular)
        val due = requireNotNull(clock.book.planned)
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Alarm check")
        for (label in listOf("Exact alarms", "Alarm notifications", "Full-screen alarms", "Alarm volume",
            "Do Not Disturb", "Battery limits", "Test alarm now")) ui.onNodeWithText(label).assertExists()
        val start = now()
        tap("Schedule a 1-minute test")
        ui.waitUntil(5000) { clock.book.planned?.alarm?.kind == AlarmKind.TEST }
        val test = requireNotNull(clock.book.planned)
        assertTrue(test.at in start + MINUTE..now() + MINUTE)
        assertEquals(0, test.alarm.snoozes)
        shortcut("alarms")
        waitFor("Cancel")
        ui.onNodeWithText("Cancel").performClick()
        ui.waitUntil(5000) { clock.book.planned == due && clock.book.alarms == listOf(regular) }
        assertTrue(clock.book.ringing.isEmpty())
    }

    @Test fun theVolumeShownOnAlarmCheckTracksTheSystemPanelAndSurvivesRotation() {
        val audio = context.getSystemService(AudioManager::class.java)
        val original = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val other = if (original == 1) 2 else 1
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Alarm check")
        waitFor("$original of $max")
        try {
            setAlarmVolume(other)
            waitFor("$other of $max")
            ui.activityRule.scenario.recreate()
            waitFor("$other of $max")
        } finally {
            setAlarmVolume(original)
        }
        waitFor("$original of $max")
        assertEquals(original, audio.getStreamVolume(AudioManager.STREAM_ALARM))
    }

    private fun setAlarmVolume(level: Int) {
        val audio = context.getSystemService(AudioManager::class.java)
        val stream = AudioManager.STREAM_ALARM
        for (cmd in listOf("cmd audio set-volume $stream $level", "cmd media_session volume --stream $stream --set $level")) {
            ParcelFileDescriptor.AutoCloseInputStream(instrument.uiAutomation.executeShellCommand(cmd)).use { it.readBytes() }
            if (audio.getStreamVolume(stream) == level) return
        }
        fail("Android refused to change the test alarm volume to $level.")
    }
}
