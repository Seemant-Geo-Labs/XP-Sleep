package com.seemantgeolabs.xpsleep

import android.media.AudioManager
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.audio.playCue
import com.seemantgeolabs.xpsleep.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CueFlowTest : TrackingFixture() {
    @Test fun dreamCuePreviewDoesNotStartTrackingOrChangeMediaVolume() {
        val audio = context.getSystemService(AudioManager::class.java)
        val media = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Sleep schedule")
        tap("Lucid dream cue")
        tap("4 h")
        waitFor("Quiet time needed")
        tap("Both")
        tap("200 ms")
        ui.waitUntil(5000) { store.open().prefs.cues.dream.vibrationMs == 200 }
        assertEquals(240, store.open().prefs.lucidMin)
        assertEquals(CueMode.BOTH, store.open().prefs.cues.dream.mode)
        tap("Preview cue")
        waitFor("Stop preview")
        tap("Stop preview")
        waitFor("Preview cue")
        assertEquals(media, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertNull(store.checkpoint())
        ui.activityRule.scenario.recreate()
        waitFor("Both · after 4 h")
        ui.onAllNodes(hasText("Off") and isSelectable()).onLast().performScrollTo().performClick()
        ui.waitUntil(5000) { store.open().prefs.lucidMin == 0 }
        ui.onNodeWithText("Preview cue").assertDoesNotExist()
    }

    @Test fun snoreOptionsRemainIndependentOfDreamCuesAndRecordingConsent() {
        store.configure { it.copy(noise = true) }
        tap("Tracking setup")
        tap("Snore cue")
        tap("Respond to snoring")
        tap("Sound")
        tap("Preview cue")
        ui.waitUntil(5000) { ui.onAllNodesWithText("Preview cue").fetchSemanticsNodes().isNotEmpty() }
        val prefs = store.open().prefs
        assertEquals(CueMode.BEEP, prefs.cues.snore.mode)
        assertEquals(CueSettings().dream, prefs.cues.dream)
        assertTrue(prefs.nudge)
        assertFalse(prefs.clips)
        tap("Analyze sounds")
        ui.waitUntil(5000) { !store.open().prefs.noise }
        assertFalse(store.open().prefs.nudge)
        ui.onNodeWithText("Snore cue").assertDoesNotExist()
    }

    @Test fun previewYieldsToAnAlarm() = runBlocking {
        clock.test(Alarm(tone = Tone.SILENT))
        for (mode in CueMode.entries) assertFalse(playCue(context, Cue(mode, 1)))
    }

    @Test fun dreamAndSnoreCueRatesAreIndependentAndSurviveReopening() {
        store.configure { it.copy(noise = true) }
        shortcut("bedtime")
        waitFor("Time to settle in")
        tap("10 min")
        ui.waitUntil(5000) { store.open().prefs.delayMin == 10 }
        tap("Lucid dream cue")
        tap("4 h")
        waitFor("Quiet time needed")
        ui.onNodeWithText("Wait between cues").assertDoesNotExist()
        tap("3 min")
        ui.onAllNodes(hasText("4") and isSelectable()).onFirst().performScrollTo().performClick()
        waitFor("Wait between cues")
        tap("2 h")
        ui.onAllNodes(hasText("2") and isSelectable()).onLast().performScrollTo().performClick()
        val defaults = CueSettings()
        val dreams = defaults.copy(dream = defaults.dream.copy(pulses = 2), quietMin = 3, dreamCount = 4, dreamGapMin = 120)
        ui.waitUntil(5000) { store.open().prefs.cues == dreams }
        shortcut("sleep")
        waitFor("Tracking setup")
        tap("Tracking setup")
        tap("Snore cue")
        tap("Respond to snoring")
        waitFor("Detections needed")
        ui.onAllNodes(hasText("5") and isSelectable()).onFirst().performScrollTo().performClick()
        tap("30 min")
        tap("20")
        val both = dreams.copy(snoreCount = 5, snoreGapMin = 30, snoreLimit = 20)
        ui.waitUntil(5000) { store.open().prefs.cues == both }
        ui.activityRule.scenario.recreate()
        waitFor("Vibration · 5 detections")
        ui.onNodeWithText("20").assertIsSelected()
        tap("Respond to snoring")
        ui.waitUntil(5000) { !store.open().prefs.nudge }
        assertEquals(both, store.open().prefs.cues)
        assertEquals(240, store.open().prefs.lucidMin)
        assertEquals(10, store.open().prefs.delayMin)
        assertFalse(store.open().prefs.clips)
        assertNull(store.checkpoint())
    }
}
