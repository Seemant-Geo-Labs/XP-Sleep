package com.seemantgeolabs.xpsleep

import android.app.Activity
import android.app.Instrumentation
import android.app.Notification
import android.content.ClipData
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.alarms.ClockState
import com.seemantgeolabs.xpsleep.audio.AudioFile
import com.seemantgeolabs.xpsleep.audio.SoundService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class PlaylistFlowTest : TrackingFixture() {
    private val first = Uri.parse("content://com.seemantgeolabs.xpsleep.unavailable/private-name.wav")
    private val second = Uri.parse("content://com.seemantgeolabs.xpsleep.unavailable/second.wav")
    private val list = Playlist(listOf(first.toString(), second.toString()))
    private val playing get() = SoundService.current.value
    private val settings get() = store.state.value.prefs
    private val audio get() = context.getSystemService(AudioManager::class.java)

    @After fun stopAudio() {
        SoundService.stop(context)
        ui.waitUntil(5000) { playing == null }
        SoundService.clearProblem()
    }

    @Test fun pickerRestrictsToLocalAudioAndRejectsMixedExternalSelections() {
        val picker = OpenAudioFiles()
        val request = picker.createIntent(context, Unit)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.action)
        assertTrue(request.hasCategory(Intent.CATEGORY_OPENABLE))
        assertTrue(request.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
        assertTrue(request.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertArrayEquals(arrayOf("audio/*"), request.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
        val files = ClipData.newRawUri("first", first)
        files.addItem(ClipData.Item(second))
        val selected = Intent().apply { clipData = files }
        assertEquals(listOf(first, second), picker.parseResult(Activity.RESULT_OK, selected))
        assertEquals(listOf(second), picker.parseResult(Activity.RESULT_OK, Intent().setData(second)))
        assertTrue(picker.parseResult(Activity.RESULT_CANCELED, selected).isEmpty())
        files.addItem(ClipData.Item(Uri.parse("https://invalid.example/track.wav")))
        assertTrue(picker.parseResult(Activity.RESULT_OK, selected).isEmpty())
        assertTrue(picker.parseResult(Activity.RESULT_OK, null).isEmpty())
        val resolver = context.contentResolver
        val before = resolver.readableAudio()
        assertThrows(SecurityException::class.java) {
            resolver.withReadAccess(listOf(first)) { fail("The document has no read grant.") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            resolver.withReadAccess(listOf(Uri.parse("file:///private"))) { fail("Never use paths.") }
        }
        assertEquals(before, resolver.readableAudio())
        assertEquals(listOf(null, null), resolver.trackNames(list))
        val closed = AudioDraft()
        assertThrows(IllegalStateException::class.java) { closed.select(resolver, first) }
    }

    private fun replyToAlarmPicker(result: Int, uri: Uri?) {
        val filter = IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("*/*")
        }
        val monitor = instrument.addMonitor(filter, Instrumentation.ActivityResult(result, Intent().setData(uri)), true)
        try {
            tap("Audio file")
            ui.waitUntil(5000) { monitor.hits == 1 }
            instrument.waitForIdleSync()
        } finally { instrument.removeMonitor(monitor) }
    }

    @Test fun cancellingOrLosingFileAccessPreservesThePreviousToneAndDraft() {
        val before = context.contentResolver.readableAudio()
        shortcut("add_alarm")
        waitFor("Save alarm")
        tap("Sound and light")
        tap("Harp")
        replyToAlarmPicker(Activity.RESULT_CANCELED, null)
        val harp = ui.onNode(hasText("Harp") and isSelectable())
        harp.assertIsSelected()
        ui.onNodeWithText("Couldn’t keep access", substring = true).assertDoesNotExist()
        replyToAlarmPicker(Activity.RESULT_OK, first)
        waitFor("Couldn’t keep access to that file. Your sound is unchanged. Choose another file on this phone.")
        ui.activityRule.scenario.recreate()
        waitFor("Harp")
        harp.assertIsSelected()
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.planned != null }
        val alarm = clock.book.alarms.single()
        assertEquals(Tone.HARP, alarm.tone)
        assertTrue(alarm.audioUri.isEmpty())
        assertEquals(before, context.contentResolver.readableAudio())
    }

    @Test fun removingATrackPreservesGrantsRequiredForCurrentAndFutureAlarms() {
        val uri = first.toString()
        val alarm = Alarm(tone = Tone.LOCAL, audioUri = uri)
        val preferences = Preferences(alarmDefaults = alarm)
        val data = Library()
        val book = ClockState()
        assertFalse(book.retainsAudio(data, uri))
        assertTrue(book.retainsAudio(data.copy(prefs = preferences), uri))
        val withTracks = Preferences(windDown = WindDown(playlist = list))
        assertTrue(book.retainsAudio(data.copy(prefs = withTracks), uri))
        assertFalse(book.retainsAudio(data.copy(prefs = preferences.copy(alarmDefaults = alarm.copy(tone = Tone.HARP))), uri))
        assertTrue(book.retainsAudio(data.copy(active = Running(now(), preferences)), uri))
        val scheduled = book.copy(alarms = listOf(alarm))
        assertTrue(scheduled.retainsAudio(data, uri))
        val ringing = book.copy(ringing = listOf(Ring(Due(alarm, now()), now())))
        assertTrue(ringing.retainsAudio(data, uri))
        assertFalse(ringing.retainsAudio(data, second.toString()))
        assertFalse(scheduled.retainsAudio(data, second.toString()))
    }

    @Test fun grantCleanupWaitsForEveryEditorIncludingDraftsBehindAnotherScreen() {
        val other = AudioDraft()
        assertFalse(AudioDraft.inUse)
        try {
            shortcut("add_alarm")
            waitFor("Save alarm")
            assertTrue(AudioDraft.inUse)
            other.editing(true)
            other.editing(true)
            ui.activityRule.scenario.recreate()
            waitFor("Save alarm")
            back()
            waitFor("Add alarm")
            assertTrue(AudioDraft.inUse)
            other.editing(false)
            assertFalse(AudioDraft.inUse)
            ui.onNodeWithContentDescription("Alarm defaults").performClick()
            waitFor("Save defaults")
            val model = ui.runOnIdle { androidx.lifecycle.ViewModelProvider(ui.activity)[SleepModel::class.java] }
            ui.runOnUiThread { model.go(Page.HEALTH) }
            waitFor("Exact alarms")
            assertTrue(AudioDraft.inUse)
            back()
            waitFor("Save defaults")
            assertTrue(AudioDraft.inUse)
            back()
            waitFor("Add alarm")
            assertFalse(AudioDraft.inUse)
        } finally {
            other.editing(false)
        }
    }

    @Test fun aMissingPlaylistStopsWithoutSoundOrAlarmFallbackAndAllowsEditing() {
        ui.onNodeWithText("Sounds").performClick()
        tap("Play at bedtime")
        ui.waitUntil(5000) { settings.autoSound }
        tap("Local files")
        waitFor("Add audio files")
        assertFalse(settings.autoSound)
        ui.onNodeWithText("Play playlist").assertDoesNotExist()
        store.configure { it.copy(windDown = it.windDown.copy(playlist = list), autoSound = true) }
        waitFor("Play playlist")
        tap("Repeat playlist")
        ui.waitUntil(5000) { settings.windDown.playlist.repeat }
        ui.onNodeWithContentDescription("Move track 2 up").performScrollTo().performClick()
        ui.waitUntil(5000) { settings.windDown.playlist.files == list.files.reversed() }
        ui.activityRule.scenario.recreate()
        waitFor("Play playlist")
        ui.onNodeWithText("Repeat playlist").assertIsOn()
        tap("Play playlist")
        ui.waitUntil(7000) { SoundService.problem.value?.contains("track 1") == true && playing == null }
        assertFalse(audio.isMusicActive)
        assertTrue(clock.book.ringing.isEmpty())
        ui.onNodeWithText("private-name", substring = true).assertDoesNotExist()
        tap("Dismiss")
        assertNull(SoundService.problem.value)
        tap("Track 2")
        ui.waitUntil(7000) { SoundService.problem.value?.contains("track 2") == true && playing == null }
        for (number in 2 downTo 1) {
            ui.onNodeWithContentDescription("Remove track $number").performScrollTo().performClick()
            ui.waitUntil(5000) { settings.windDown.playlist.files.size == number - 1 }
        }
        assertFalse(settings.autoSound)
        assertNull(SoundService.problem.value)
        tap("Sound mixer")
        waitFor("Play mix")
        assertEquals(Preferences().mix, settings.mix)
    }

    /** A second run can use the two quiet four-second WAV documents selected in Android's picker. */
    @Test fun restoredPlaylistChecksAccessBeforePlaybackAndPreservesSharedAlarmFiles() {
        val resolver = context.contentResolver
        val before = resolver.readableAudio()
        val tracks = prefs.windDown.playlist.takeIf { it.files.isNotEmpty() }
        val playlist = tracks ?: list.copy(repeat = true)
        val names = resolver.trackNames(playlist)
        if (tracks != null) {
            require(android.os.Build.HARDWARE == "ranchu" && tracks.repeat && tracks.files.size == 2)
            require(names.toSet() == setOf("XPSleepLake.wav", "XPSleepPines.wav"))
            assertTrue(before.containsAll(tracks.files))
        }
        val selected = WindDown(useFiles = true, playlist = playlist, fileVolume = 5)
        store.configure { it.copy(windDown = selected) }
        shortcut("sounds")
        waitFor("Play playlist")
        val target = (now() + 3 * HOUR).local()
        val alarm = Alarm(tone = Tone.LOCAL, audioUri = playlist.files.first(), minute = target.toLocalTime().minutes())
        clock.schedule(alarm)
        val scheduled = requireNotNull(clock.book.planned)
        assertEquals(alarm.copy(date = target.toLocalDate().toEpochDay()), scheduled.alarm)
        if (tracks == null) {
            assertEquals(listOf(null, null), names)
            assertEquals(AlarmIssue.AUDIO_FILE, context.alarmAccess().warning(alarm))
            tap("Play playlist")
            ui.waitUntil(7000) { playing == null && SoundService.problem.value?.contains("track 1") == true }
            tap("Dismiss")
        } else {
            assertNull(context.alarmAccess().warning(alarm))
            resolver.withReadAccess(tracks.files.map { Uri.parse(it) }) { assertEquals(before, resolver.readableAudio()) }
            val draft = AudioDraft()
            try {
                draft.editing(true)
                draft.select(resolver, Uri.parse(tracks.files.last()))
                assertThrows(SecurityException::class.java) {
                    resolver.withReadAccess(listOf(Uri.parse(tracks.files.first()), first)) { fail("Unavailable file") }
                }
                assertEquals(before, resolver.readableAudio())
            } finally { draft.editing(false) }
            playFiles(tracks, names.filterNotNull())
        }
        ui.onNodeWithContentDescription("Remove track 1").performScrollTo().performClick()
        ui.waitUntil(5000) { settings.windDown.playlist.files == playlist.files.drop(1) }
        assertEquals(before, resolver.readableAudio())
        assertEquals(scheduled, clock.book.planned)
    }

    private fun playFiles(tracks: Playlist, names: List<String>) {
        tap("Play playlist")
        ui.waitUntil(6000) { playing?.index == 0 && audio.isMusicActive }
        val initial = requireNotNull(playing)
        assertEquals(tracks, initial.playlist)
        val notice = runBlocking { context.awaitNotice(MUSIC_ID) { it.extras.getString(Notification.EXTRA_TEXT) == "Local audio · 1 of 2" } }
        assertTrue(names.none { notice.extras.toString().contains(it) })
        SoundService.changeTimer(60)
        val timer = requireNotNull(playing)
        assertEquals(initial.index, timer.index)
        assertEquals(60 * MINUTE, timer.end - timer.start)
        SoundService.levels(settings.windDown.copy(fileVolume = 3))
        assertEquals(3, playing?.level)
        ui.waitUntil(8000) { playing?.index == 1 }
        ui.waitUntil(8000) { playing?.index == 0 }
        assertEquals(timer.start, playing?.start)
        assertEquals(timer.end, playing?.end)
        SoundService.adjust(context, mapOf("rain" to 50))
        SoundService.select(context, initial, 1)
        SoundService.select(context, timer, -1)
        instrument.waitForIdleSync()
        assertEquals(0, playing?.index)
        tap(names[1])
        ui.waitUntil(3000) { playing?.index == 1 }
        val playingLast = requireNotNull(playing)
        notice.actions.single().actionIntent.send()
        ui.waitUntil(5000) { playing == null && !audio.isMusicActive }
        store.configure { it.copy(windDown = it.windDown.copy(playlist = tracks.copy(repeat = false))) }
        waitFor("Play playlist")
        tap(names[1])
        ui.waitUntil(5000) { playing?.index == 1 && audio.isMusicActive }
        SoundService.select(context, playingLast, 0)
        ui.waitUntil(8000) { playing == null && !audio.isMusicActive }
        assertNull(SoundService.problem.value)
    }

    @Test fun playingAFileOnceReleasesAudioAndDeliversOnlyOneCompletion() {
        val file = File.createTempFile("wind", ".wav", context.cacheDir)
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        val completed = CountDownLatch(1)
        val failed = AtomicInteger()
        val count = AtomicInteger()
        try {
            Wav.save(file, ShortArray(16_000) { if (it % 80 < 40) 250 else -250 })
            AudioFile(attributes, 0.03f, { it.setDataSource(file.absolutePath) }, { failed.incrementAndGet() }).use {
                it.play { count.incrementAndGet(); completed.countDown() }
                ui.waitUntil(5000) { audio.isMusicActive }
                it.gain(0.01f)
                assertTrue(completed.await(6, TimeUnit.SECONDS))
                ui.waitUntil(5000) { !audio.isMusicActive }
                it.gain(1f)
            }
            assertEquals(1, count.get())
            assertEquals(0, failed.get())
        } finally { file.delete() }
    }

    @Test fun liveLevelsChangeWithoutSeekingAndAnOldNotificationCannotStopNewPlayback() {
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        ui.onNodeWithText("Sounds").performClick()
        tap("Play mix")
        ui.waitUntil(5000) { playing != null && audio.isMusicActive }
        val initial = requireNotNull(playing)
        ui.onNodeWithText("Local files").assertIsNotEnabled()
        val slider = hasProgressBarRangeInfo(ProgressBarRangeInfo(100f, 1f..100f, 98))
        ui.onNode(slider).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(25f) }
        ui.waitUntil(5000) { settings.windDown.level == 25 && playing?.level == 25 }
        tap("Fade when I settle")
        tap("15 min")
        ui.waitUntil(5000) { playing?.minimumMin == 15 }
        assertEquals(initial.copy(fadeOnRest = true, level = 25, minimumMin = 15), playing)
        assertEquals(40, settings.windDown.fileVolume)
        tap("120 min")
        ui.waitUntil(5000) { playing?.end?.minus(SystemClock.elapsedRealtime()) in 7_190_000L..7_200_000L }
        val firstAction = context.awaitAction(MUSIC_ID, "Stop")
        SoundService.start(context, settings.copy(mix = mapOf("rain" to 72)))
        val next = runBlocking { context.awaitNotice(MUSIC_ID) { it.actions.single().actionIntent != firstAction } }
        assertFalse(next.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("private-name"))
        firstAction.send()
        instrument.waitForIdleSync()
        assertNotNull(playing)
        next.actions.single().actionIntent.send()
        ui.waitUntil(5000) { playing == null && !audio.isMusicActive }
        assertEquals(volume, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    @Test fun theLiveSleepScreenCanControlPlaybackAndAnAlarmTakesPriority() {
        store.configure { it.copy(autoSound = true) }
        SoundService.start(context, settings)
        ui.waitUntil(5000) { playing != null }
        val timer = requireNotNull(playing)
        tap("Start sleep tracking")
        waitFor("Pause")
        assertEquals(timer, playing)
        ui.onNodeWithContentDescription("Stop wind-down sounds").performScrollTo().performClick()
        ui.waitUntil(5000) { playing == null }
        ui.onNodeWithContentDescription("Play wind-down sounds").performScrollTo().performClick()
        ui.waitUntil(5000) { playing != null && audio.isMusicActive }
        assertNotEquals(timer.start, playing?.start)
        clock.test(Alarm(tone = Tone.SILENT))
        ui.waitUntil(10_000) { AlarmService.active.value != null && playing == null && !audio.isMusicActive }
        val ring = requireNotNull(AlarmService.active.value)
        AlarmService.respond(context, ring, false)
        ui.waitUntil(10_000) { AlarmService.active.value == null }
        assertNotNull(TrackingService.live.value.running)
    }
}
