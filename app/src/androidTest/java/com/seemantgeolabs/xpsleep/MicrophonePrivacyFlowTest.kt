package com.seemantgeolabs.xpsleep

import android.Manifest
import android.app.AlarmManager
import android.media.AudioManager
import android.os.Build
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.SessionSensors
import com.seemantgeolabs.xpsleep.sensors.granted
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Use the Android 16 emulator with host input off for the two system privacy switch cases. */
@RunWith(AndroidJUnit4::class)
class MicrophonePrivacyFlowTest : TrackingFixture() {
    private val audio get() = context.getSystemService(AudioManager::class.java)
    private val signals get() = TrackingService.live.value.signals
    private val granted get() = context.granted(Manifest.permission.RECORD_AUDIO)
    private val nap = NapSettings(20, waitForRest = true, smartMin = 5)
    private val blocked = "Android silenced the microphone. Check microphone access."

    private fun configure(): Preferences {
        if (granted) {
            require(Build.HARDWARE == "ranchu" && Build.VERSION.SDK_INT >= 36)
            require(audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 1)
            require(audio.activeRecordingConfigurations.isEmpty())
        }
        return store.configure { it.copy(motion = false, sonar = true, noise = true, napDefaults = nap) }
    }

    private fun silenced(block: () -> Unit) {
        fun status() = shell("dumpsys audio").lineSequence().first { "mic mute FromSwitch" in it }.trim()
        val initial = status()
        require("true" !in initial)
        try {
            shell("input keyevent KEYCODE_MUTE")
            ui.waitUntil(5000) { "from system=true" in status() }
            block()
        } finally {
            if (status() != initial) shell("input keyevent KEYCODE_MUTE")
            ui.waitUntil(5000) { status() == initial }
        }
    }

    private fun stopped() {
        ui.waitUntil("Android silenced this recording", 15_000) { signals.micStatus == blocked }
        ui.waitUntil("Recorder released", 5000) { audio.activeRecordingConfigurations.isEmpty() }
        assertEquals("Sonar stopped · microphone unavailable", signals.echoStatus)
        assertNull(signals.echo)
        assertNull(signals.breaths)
        assertNull(signals.snr)
        assertNull(signals.db)
        assertEquals(0, TrackingService.live.value.clipCount)
    }

    private fun resume(due: Due) {
        waitFor("Pause")
        waitFor(blocked)
        tap("Pause")
        waitFor("Resume")
        tap("Resume")
        waitFor("Pause")
        ui.waitUntil(15_000) { signals.echoStatus.startsWith("Weak echo") }
        assertEquals(due, clock.book.armed)
        assertEquals(due.at, context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime)
    }

    @Test fun aBlockedInputCannotExtendANapAndReviewAloneNeverStartsRecording() {
        val selected = configure()
        tap("Take a nap")
        waitFor("Wait for rest")
        assertTrue(audio.activeRecordingConfigurations.isEmpty())
        ui.onNodeWithText("Cancel").performClick()
        if (granted) silenced {
            TrackingService.start(context, nap = nap)
            stopped()
        } else {
            val sensors = SessionSensors(context)
            assertFalse(sensors.checkSonar())
            assertNull(sensors.takeInput())
            TrackingService.start(context, nap = nap)
            waitFor("Microphone off for this session")
        }
        val run = requireNotNull(store.checkpoint()).run
        val due = requireNotNull(clock.book.armed)
        assertTrue(run.fixedWithoutSensor)
        assertFalse(run.powerNap)
        assertEquals(0, due.alarm.smartMin)
        assertEquals(run.start + 20 * MINUTE, due.at)
        assertEquals(selected, store.open().prefs)
        if (granted) resume(due)
    }

    @Test fun blockingTheMicrophoneMidNapClearsBothChannelsAndKeepsTheAlarm() {
        val selected = configure()
        TrackingService.start(context, nap = nap)
        waitFor("Pause")
        val run = requireNotNull(store.checkpoint()).run
        val due = requireNotNull(clock.book.armed)
        if (granted) {
            assertTrue(run.powerNap)
            assertEquals(run.start + 40 * MINUTE, due.at)
            ui.waitUntil(15_000) { signals.echoStatus.startsWith("Weak echo") }
            assertTrue(audio.activeRecordingConfigurations.isNotEmpty())
            silenced {
                stopped()
                assertEquals(due, clock.book.armed)
            }
            resume(due)
        } else {
            waitFor("Microphone off for this session")
            tap("Pause")
            waitFor("Resume")
            tap("Resume")
            waitFor("Microphone off for this session")
            assertTrue(audio.activeRecordingConfigurations.isEmpty())
        }
        assertEquals(due, clock.book.armed)
        assertEquals(selected, store.open().prefs)
    }

    @Test fun aRejectedGoalReleasesTheRecorderAndLeavesTheExistingAlarmAlone() {
        val selected = configure()
        val first = selected.goalAlarm().toAlarm(now(), selected)
        clock.schedule(first)
        val due = requireNotNull(clock.book.armed)
        TrackingService.start(context, goal = selected.goalAlarm(5))
        ui.waitUntil(15_000) { TrackingService.live.value.error?.contains("already set") == true }
        ui.waitUntil(5000) { audio.activeRecordingConfigurations.isEmpty() }
        assertNull(store.checkpoint())
        assertEquals(due, clock.book.armed)
        assertEquals(listOf(first), clock.book.alarms)
        assertEquals(selected, store.open().prefs)
    }

    @Test fun repeatedChecksShareOneRecorderUntilTheTrackingWorkerTakesIt() {
        configure()
        val sensors = SessionSensors(context)
        try {
            repeat(2) {
                assertEquals(granted, sensors.checkSonar())
                assertEquals(if (granted) 1 else 0, audio.activeRecordingConfigurations.size)
            }
            sensors.takeInput().use { input ->
                assertEquals(granted, input != null)
                assertNull(sensors.takeInput())
                if (granted) assertEquals(Sonar.RATE, requireNotNull(input).record.sampleRate)
            }
        } finally {
            sensors.takeInput()?.close()
        }
        ui.waitUntil(5000) { audio.activeRecordingConfigurations.isEmpty() }
        assertNull(store.checkpoint())
        assertNull(clock.book.armed)
    }
}
