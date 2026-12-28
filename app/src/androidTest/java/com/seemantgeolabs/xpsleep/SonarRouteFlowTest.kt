package com.seemantgeolabs.xpsleep

import android.Manifest
import android.media.AudioManager
import android.os.Build
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.granted
import com.seemantgeolabs.xpsleep.sensors.sensorAccess
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run the granted variants with host microphone input disabled, at media levels 0 and 1. */
@RunWith(AndroidJUnit4::class)
class SonarRouteFlowTest : TrackingFixture() {
    @Test fun sonarNeedsBothTheMicrophoneAndSpeakerWhileRoomSoundOnlyNeedsTheMicrophone() {
        val audio = context.getSystemService(AudioManager::class.java)
        val allowed = context.granted(Manifest.permission.RECORD_AUDIO)
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (allowed) require(Build.HARDWARE == "ranchu" && volume in 0..1 && !audio.isMicrophoneMute)
        val choice = NapSettings(10, waitForRest = true, smartMin = 5)
        val settings = store.configure { it.copy(motion = false, sonar = true, noise = true, napDefaults = choice) }
        val access = context.sensorAccess(settings)
        val canProbe = allowed && volume > 0
        assertEquals(allowed, access.microphone)
        assertEquals(canProbe, access.supportsActivity(settings))
        assertFalse(access.supportsActivity(settings.copy(sonar = false)))
        tap("Take a nap")
        waitFor("Wait for rest")
        val hint = ui.onNodeWithText("Without sensor access", substring = true)
        if (canProbe) hint.assertDoesNotExist() else hint.assertExists()
        if (allowed) checkVolumeChange(volume)
        ui.onNodeWithText("Cancel").performClick()
        TrackingService.start(context, nap = choice)
        waitFor("Pause")
        val run = requireNotNull(store.open().active)
        assertEquals(!canProbe, run.fixedWithoutSensor)
        assertEquals(run.start + (if (canProbe) 30 else 10) * MINUTE, clock.book.armed?.at)
        if (canProbe) checkMutedDuringTracking() else if (allowed) {
            waitFor("Sonar off · check media volume and speaker")
            ui.waitUntil(15_000) {
                val signals = TrackingService.live.value.signals
                signals.db != null || signals.micStatus.startsWith("No microphone signal")
            }
            assertNull(TrackingService.live.value.signals.echo)
        }
        assertEquals(settings, store.open().prefs)
        assertEquals(volume, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    private fun checkVolumeChange(original: Int) {
        val help = ui.onAllNodesWithText("For sonar, disconnect headphones and check media volume.", substring = true)
        try {
            setVolume(AudioManager.STREAM_MUSIC, 1 - original)
            ui.waitUntil(8000) { help.fetchSemanticsNodes().size == original }
        } finally {
            setVolume(AudioManager.STREAM_MUSIC, original)
        }
        ui.waitUntil(8000) { help.fetchSemanticsNodes().size == 1 - original }
        assertNull(clock.book.armed)
        assertNull(store.open().active)
    }

    private fun checkMutedDuringTracking() {
        val before = requireNotNull(clock.book.armed)
        fun started() = TrackingService.live.value.signals.echoStatus.startsWith("Weak echo")
        ui.waitUntil(15_000) { started() }
        try {
            setVolume(AudioManager.STREAM_MUSIC, 0)
            waitFor("Sonar stopped · audio output changed")
            val readings = TrackingService.live.value.signals
            assertNull(readings.echo)
            assertNull(readings.breaths)
            assertNull(readings.snr)
            assertEquals(before, clock.book.armed)
        } finally {
            setVolume(AudioManager.STREAM_MUSIC, 1)
        }
        tap("Pause")
        waitFor("Resume")
        tap("Resume")
        waitFor("Pause")
        ui.waitUntil(15_000) { started() }
        assertEquals(before, clock.book.armed)
    }
}
