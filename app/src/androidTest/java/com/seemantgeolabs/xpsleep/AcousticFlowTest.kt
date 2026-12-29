package com.seemantgeolabs.xpsleep

import android.Manifest
import android.media.AudioManager
import android.os.Build
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.audio.SoundClassifier
import com.seemantgeolabs.xpsleep.audio.SoundWindow
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.Microphone
import com.seemantgeolabs.xpsleep.sensors.SensorWindow
import com.seemantgeolabs.xpsleep.sensors.Signals
import com.seemantgeolabs.xpsleep.sensors.granted
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the same screens without access, then on an emulator with host audio disabled. */
@RunWith(AndroidJUnit4::class)
class AcousticFlowTest : TrackingFixture() {
    private val allowed get() = context.granted(Manifest.permission.RECORD_AUDIO)
    private val current get() = TrackingService.live.value
    private val files get() = context.filesDir.resolve("clips").list().orEmpty().toSet()
    private val silent = "No microphone signal · check microphone access"
    private val quiet = "Too quiet for sound recognition"

    private fun checkEmulator() {
        require(Build.HARDWARE == "ranchu")
        val audio = context.getSystemService(AudioManager::class.java)
        require(audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 1) { "Run with --quiet-audio." }
    }

    @Test fun consentIsIndependentForEchoesSoundAnalysisAndRecording() {
        tap("Tracking setup")
        if (allowed) {
            tap("Sonar")
            ui.onNodeWithText("Enable").performClick()
            waitFor("Compare frequencies")
            assertFalse(store.open().prefs.noise)
            assertFalse(store.open().prefs.clips)
            tap("Analyze sounds")
            ui.onNodeWithText("Enable").performClick()
            waitFor("Save short clips")
        } else {
            store.configure { it.copy(sonar = true, noise = true) }
            waitFor("Microphone access is off.")
        }
        tap("Turn off phone motion")
        ui.waitUntil(5000) { !store.open().prefs.motion }
        tap("20 kHz")
        ui.waitUntil(5000) { store.open().prefs.carrierHz == 20_000 }
        tap("Save short clips")
        waitFor("Save audio clips?")
        ui.onNodeWithText("Cancel").performClick()
        assertFalse(store.open().prefs.clips)
        if (allowed) {
            tap("Save short clips")
            ui.onNodeWithText("Enable").performClick()
            waitFor("Minimum clip level")
            assertTrue(store.open().prefs.clips)
            val slider = hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(-75f, -75f..-10f, 12))
            ui.onNode(slider).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(-45f) }
            ui.waitUntil(5000) { store.open().prefs.soundDetection.clipDb == -45 }
            tap("30 days")
            ui.waitUntil(5000) { store.open().prefs.clipDays == 30 }
        }
        tap("Analyze sounds")
        ui.waitUntil(5000) { !store.open().prefs.noise }
        val updated = store.open().prefs
        assertTrue(updated.sonar)
        assertFalse(updated.clips || updated.nudge)
        tap("Sonar")
        ui.waitUntil(5000) { !store.open().prefs.usesMic }
        tap("Room light")
        waitFor("Choose a sensor below to test it.")
        ui.onNodeWithText("Test sensors").assertDoesNotExist()
        assertNull(store.checkpoint())
    }

    @Test fun trialAndFrequencyComparisonNeverStoreAnEventOrInventARespirationRate() {
        val before = files
        if (allowed) checkEmulator()
        store.configure { it.copy(motion = false, light = false, sonar = true, noise = true, clips = true) }
        tap("Tracking setup")
        tap("Compare frequencies")
        waitFor("Checking 18 kHz")
        if (allowed) {
            waitFor("Checking 19 kHz")
            waitFor("Checking 20 kHz")
            waitFor("Echo comparison")
            ui.onNodeWithText("No steady echo.", substring = true).assertExists()
            assertEquals(19_000, store.open().prefs.carrierHz)
        } else {
            waitFor("Microphone permission needed")
            stopTest()
            ui.onNodeWithText("Echo comparison").assertDoesNotExist()
        }
        tap("Test sensors")
        waitFor("Breath estimate")
        val hasLevel = if (allowed) {
            ui.waitUntil(15_000) { ui.onAllNodes(hasText(silent) or hasText(quiet)).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Weak echo", substring = true).assertExists()
            ui.onAllNodesWithText(quiet).fetchSemanticsNodes().isNotEmpty()
        } else {
            waitFor("Microphone permission needed")
            ui.waitUntil(5000) { ui.onAllNodesWithText("Stop test · 60 s").fetchSemanticsNodes().isEmpty() }
            false
        }
        stopTest()
        waitFor("Test results")
        waitFor("Breaths · No reading")
        if (hasLevel) ui.onNode(hasText("Sound · -", substring = true) and hasText("dBFS", substring = true)).assertExists()
        else waitFor("Sound · No reading")
        waitFor("Snoring · No reading")
        waitFor("No activity signal. Check phone motion, sonar or your heart rate sensor.")
        assertEquals(before, files)
        assertNull(store.checkpoint())
        assertEquals(previous, store.open().history.map { it.id }.toSet())
    }

    private fun stopTest() {
        ui.onNodeWithText("Stop test", substring = true).performScrollTo().performClick()
        waitFor("Test sensors")
    }

    @Test fun motionSurvivesMissingAudioAndPauseReleasesTheAcousticSession() {
        val before = files
        if (allowed) checkEmulator() else {
            val window = SensorWindow()
            Microphone(context, Preferences(sonar = true), window, ::now) { _, _, _ -> fail("No access") }.use { it.start() }
            assertEquals("Microphone permission needed", window.micStatus)
        }
        val requested = store.configure { it.copy(sonar = true, noise = true) }
        TrackingService.start(context)
        waitFor("Pause")
        val run = requireNotNull(current.running)
        assertEquals(requested, run.prefs)
        val hadLevel = awaitAudio()
        tap("Pause")
        waitFor("Resume")
        assertEquals(Signals(), current.signals)
        assertTrue(requireNotNull(store.checkpoint()).run.paused)
        tap("Resume")
        waitFor("Pause")
        val resumedLevel = awaitAudio()
        tap("End sleep")
        ui.onNodeWithText("End & save").performClick()
        waitFor("Sleep report")
        val saved = requireNotNull(store.session(run.id))
        assertEquals(requested.requestedSignals(), saved.requested)
        assertTrue(saved.samples.any { it.movement != null })
        assertTrue(saved.samples.all { it.echo == null && it.breaths == null && !it.snoreMeasured })
        assertEquals(hadLevel || resumedLevel, saved.samples.any { it.db != null })
        assertTrue(saved.samples.mapNotNull { it.db }.all { it in -120..-76 })
        assertTrue(saved.events.none { it.clip != null })
        assertNull(saved.night.avgBreaths)
        assertNull(saved.night.snoreSec)
        assertEquals(before, files)
    }

    private fun awaitAudio(): Boolean {
        val expected = if (allowed) setOf(silent, quiet) else setOf("Microphone off for this session")
        ui.waitUntil(15_000) { current.signals.micStatus in expected && current.signals.movement != null }
        val values = current.signals
        assertNull(values.breaths)
        assertNull(values.echo)
        if (allowed) assertTrue(values.echoStatus.startsWith("Weak echo"))
        if (values.micStatus == quiet) assertTrue(requireNotNull(values.db) in -120..-76)
        else assertNull(values.db)
        return values.db != null
    }

    @Test fun silenceFaintInputAndAnAudibleSignalProduceDistinctMeasurements() {
        val messages = mutableListOf<String>()
        val levels = mutableListOf<Pair<Int, Boolean?>>()
        SoundWindow({ SoundClassifier(context) }, true, { _, _ -> fail("No event at this level") }, { db, snoring, status ->
            if (db == null) {
                assertNull(snoring)
                assertEquals(silent, status)
            } else levels += db to snoring
            messages += status
        }).use { window ->
            fun feed(level: Int, count: Int) {
                window.feed(ShortArray(count * SoundClassifier.SIZE) { if (it % 2 == 0) level.toShort() else (-level).toShort() })
            }
            feed(0, 2)
            assertTrue(messages.isEmpty())
            feed(0, 2)
            assertEquals(listOf(silent), messages)
            assertTrue(levels.isEmpty())
            feed(4, 4)
            assertEquals(listOf(silent) + List(4) { quiet }, messages)
            assertEquals(List(4) { -78 to null }, levels)
            feed(6, 1)
            assertEquals(-75 to false, levels.last())
            assertEquals("Listening", messages.last())
            feed(5, 2)
            assertEquals(-76 to null, levels.last())
            assertEquals(List(3) { "Listening" }, messages.takeLast(3))
            feed(5, 1)
            assertEquals(quiet, messages.last())
            feed(0, 3)
            assertEquals(silent, messages.last())
            feed(6, 1)
            assertEquals(listOf(silent) + List(4) { quiet } + List(3) { "Listening" } +
                listOf(quiet, silent, "Listening"), messages)
            assertEquals(9, levels.size)
        }
    }
}
