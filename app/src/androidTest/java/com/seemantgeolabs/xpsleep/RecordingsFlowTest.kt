package com.seemantgeolabs.xpsleep

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.Stage
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.lifecycle.Lifecycle
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class RecordingsFlowTest : TrackingFixture() {
    private val start = LocalDate.now().minusDays(111).at(360)
    private val audio get() = context.getSystemService(AudioManager::class.java)

    private fun add(at: Long, count: Int): Session {
        val events = List(count) { i ->
            val id = newId()
            Wav.save(store.clip(id), ShortArray(48_000) { if (it % 2 == 0) 16_384 else -16_384 })
            val sound = if (i == 0) EventType.TALK else EventType.SNORE
            Event(at + i * MINUTE, sound, clip = id, confidence = 82, starred = i == 0)
        }
        val n = Night(at, at + HOUR, source = Source.TRACKED, clipCount = count, starredCount = 1)
        val session = Session(n, events = events)
        store.save(session)
        return session
    }

    private fun recordings() {
        shortcut("journal")
        waitFor("Recordings")
        ui.onNodeWithText("Recordings").performClick()
        waitFor("All sounds")
    }

    @Test fun browseBySoundStarAndReportThenRemoveOnlyTheChosenAudio() {
        val first = add(start, 2)
        val older = add(start - DAY, 1)
        val snore = first.events.last()
        recordings()
        waitFor("Play 3 clips")
        ui.waitUntil(8000) { ui.onAllNodesWithText("3.0 s · Peak -6 dBFS").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("All sounds").performClick()
        ui.onNodeWithText("Snoring").performClick()
        waitFor("Possible snoring · 82% match")
        ui.onNodeWithText("Possible speech · 82% match").assertDoesNotExist()
        ui.onNodeWithContentDescription("Star clip").performClick()
        ui.waitUntil(8000) { store.session(first.night.id)?.night?.starredCount == 2 }
        ui.onNodeWithText("Starred").performClick()
        waitFor("Possible snoring · 82% match")
        ui.activityRule.scenario.recreate()
        waitFor("Snoring")
        ui.onNodeWithText("Starred").assertIsSelected()
        ui.onNodeWithText("Possible snoring · 82% match").performClick()
        waitFor("Sleep report")
        waitFor("Events · 2")
        back()
        waitFor("Snoring")
        waitFor("Possible snoring · 82% match")
        ui.onNodeWithContentDescription("Delete clip").performClick()
        waitFor("Delete starred recording?")
        ui.onNodeWithText("Cancel").performClick()
        assertTrue(store.clip(requireNotNull(snore.clip)).isFile)
        ui.onNodeWithContentDescription("Delete clip").performClick()
        ui.onNodeWithText("Delete").performClick()
        waitFor("No matching clips. Try another sound, date or star filter.")
        assertFalse(store.clip(requireNotNull(snore.clip)).exists())
        assertEquals(first.removeClips(setOf(requireNotNull(snore.clip))), store.session(first.night.id))
        assertEquals(older, store.session(older.night.id))
    }

    @Test fun aPlaylistStopsOnPauseAndNeverResumesWithoutAnExplicitTap() {
        add(start, 2)
        recordings()
        waitFor("Play 2 clips")
        ui.onNodeWithText("Play 2 clips").performClick()
        waitFor("Stop listening")
        ui.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        ui.runOnUiThread {
            assertEquals(Stage.PAUSED, ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(ui.activity))
        }
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor("Play 2 clips")
        ui.onNodeWithContentDescription("Stop playback").assertDoesNotExist()
        ui.onNodeWithText("Play 2 clips").performClick()
        waitFor("Stop listening")
        ui.onNodeWithText("Stop listening").performClick()
        waitFor("Play 2 clips")
        ui.onNodeWithText("Starred").performClick()
        waitFor("Possible speech · 82% match")
        ui.onNodeWithContentDescription("Play clip").performClick()
        waitFor("Stop listening")
        ui.onNodeWithText("Starred").performClick()
        waitFor("Play 2 clips")
        ui.onNodeWithContentDescription("Stop playback").assertDoesNotExist()
    }

    private fun startPlaylist() {
        waitFor("Play 2 clips")
        ui.onNodeWithText("Play 2 clips").performClick()
        waitFor("Stop listening")
        ui.waitUntil(5000) { audio.isMusicActive }
    }

    @Test fun aPlaylistPlaysBothClipsThenReleasesTheAudioDevice() {
        add(start, 2)
        recordings()
        val at = SystemClock.elapsedRealtime()
        startPlaylist()
        waitFor("Play 2 clips")
        assertTrue(SystemClock.elapsedRealtime() - at >= 5500)
        ui.waitUntil(5000) { !audio.isMusicActive }
        ui.onNodeWithContentDescription("Stop playback").assertDoesNotExist()
    }

    @Test fun losingFocusOrReceivingAnAlarmStopsTheEntireQueue() {
        add(start, 2)
        recordings()
        startPlaylist()
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()).build()
        try {
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, audio.requestAudioFocus(focus))
            waitFor("Play 2 clips")
            ui.waitUntil(5000) { !audio.isMusicActive }
        } finally { audio.abandonAudioFocusRequest(focus) }
        startPlaylist()
        clock.test(Alarm(tone = Tone.SILENT))
        ui.waitUntil(10_000) { AlarmService.active.value != null && !audio.isMusicActive }
        AlarmService.respond(context, requireNotNull(AlarmService.active.value), false)
        ui.waitUntil(10_000) { AlarmService.active.value == null }
        waitFor("Play 2 clips")
        assertFalse(audio.isMusicActive)
    }

    @Test fun missingAudioCannotPlayOrExportAndCanBeRemovedFromTheEntry() {
        val item = add(start, 1)
        assertTrue(store.clip(requireNotNull(item.events.single().clip)).delete())
        recordings()
        waitFor("Recording unavailable. You can still remove the audio from this entry.")
        ui.onNodeWithContentDescription("Play clip").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Save clip").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Delete clip").performClick()
        ui.onNodeWithText("Delete").performClick()
        waitFor("No saved clips")
        assertEquals(item.withoutClips(), store.session(item.night.id))
    }

    @Test fun backingOutOfExportAndReopeningAReportKeepsPositionAndPrivacy() {
        val item = add(start, RecordingPage.SIZE)
        recordings()
        waitFor("Play 12 clips")
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Possible speech · 82% match"))
        ui.onNodeWithText("Possible speech · 82% match").performClick()
        waitFor("Sleep report")
        back()
        waitFor("Possible speech · 82% match")
        ui.onNodeWithText("Possible speech · 82% match").assertIsDisplayed()
        ui.onAllNodesWithContentDescription("Save clip").onLast().performScrollTo().performClick()
        waitFor("Save a WAV copy?")
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Save a WAV copy?").assertDoesNotExist()
        assertEquals(item, store.session(item.night.id))
        assertFalse(audio.isMusicActive)
    }

    @Test fun pagesStayBoundedAndLastPageDisappearsAfterDeletingTheFinalClip() {
        add(start, RecordingPage.SIZE)
        val last = add(start - DAY, 1)
        recordings()
        waitFor("Play 12 clips")
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Older clips"))
        ui.onNodeWithContentDescription("Older clips").performClick()
        waitFor("Page 2")
        ui.onNodeWithContentDescription("Older clips").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Delete clip").performClick()
        ui.onNodeWithText("Delete").performClick()
        waitFor("Play 12 clips")
        assertEquals(last.withoutClips(), store.session(last.night.id))
        ui.onNodeWithContentDescription("Older clips").assertDoesNotExist()
    }

    @Test fun emptyLibraryExplainsConsentWithoutEnablingSoundOrRequestingPermissions() {
        require(store.state.value.history.none { it.clipCount > 0 })
        ui.onNodeWithContentDescription("Search XP-Sleep").performClick()
        waitFor("Common tasks")
        ui.onNodeWithText("Search XP-Sleep").performTextReplacement("wav")
        waitFor("Recordings")
        ui.onNodeWithText("Recordings").performClick()
        waitFor("No saved clips")
        ui.onNodeWithText("Tracking setup").performClick()
        waitFor("Analyze sounds")
        ui.onNodeWithText("Analyze sounds").assertIsDisplayed().assertIsOff()
        assertFalse(store.state.value.prefs.clips)
    }
}
