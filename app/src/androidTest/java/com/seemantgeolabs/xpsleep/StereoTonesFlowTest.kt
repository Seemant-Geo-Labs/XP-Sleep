package com.seemantgeolabs.xpsleep

import android.app.Notification
import android.media.AudioAttributes
import android.media.AudioManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.audio.SoundService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.MUSIC_ID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StereoTonesFlowTest : TrackingFixture() {
    private val audio get() = context.getSystemService(AudioManager::class.java)
    private val settings get() = store.state.value.prefs
    private val playing get() = SoundService.current.value

    @After fun stopAudio() {
        SoundService.stop(context)
        ui.waitUntil(5000) { playing == null }
        SoundService.clearProblem()
    }

    private fun level(name: String, percent: Int) {
        val slider = ui.onNodeWithContentDescription("$name level")
        slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(percent.toFloat()) }
        val label = if (percent == 0) "Off" else "$percent%"
        ui.waitUntil(5000) { ui.onAllNodes(hasContentDescription("$name level") and hasStateDescription(label))
            .fetchSemanticsNodes().size == 1 }
    }

    @Test fun bothStereoPairsCanChangeLiveAndReturnWithASavedMix() {
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        ui.onNodeWithText("Sounds").performClick()
        tap("Play mix")
        ui.waitUntil(8000) { playing != null && audio.isMusicActive }
        val original = requireNotNull(playing)
        val two = "Binaural tones · 2 Hz"
        val four = "Binaural tones · 4 Hz"
        level(two, 20)
        level(four, 40)
        level("Rain", 0)
        val mix = mapOf("beat2" to 20, "beat" to 40)
        ui.waitUntil(5000) { settings.mix == mix }
        val notice = runBlocking {
            context.awaitNotice(MUSIC_ID) {
                val text = it.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
                two in text && four in text && "Rain" !in text
            }
        }
        tap("Save mix")
        ui.onNodeWithText("Mix name").performTextInput("Evening pair")
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil(5000) { settings.windDown.saved["Evening pair"] == mix }
        tap("Soft air")
        ui.waitUntil(5000) { settings.mix == soundPresets["Soft air"] }
        tap("Evening pair")
        ui.waitUntil(5000) { settings.mix == mix }
        ui.activityRule.scenario.recreate()
        waitFor("Mixer")
        ui.onNodeWithContentDescription("$two level").assert(hasStateDescription("20%"))
        ui.onNodeWithContentDescription("$four level").assert(hasStateDescription("40%"))
        assertEquals(original, playing)
        assertEquals(volume, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        notice.actions.single().actionIntent.send()
        ui.waitUntil(8000) { playing == null && !audio.isMusicActive }
    }

    @Test fun alarmBeatSurvivesRotationAndPlaybackAndIsClearedWhenSwitchingToAnExternalSound() {
        val volume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        shortcut("add_alarm")
        waitFor("Sound and light")
        tap("Sound and light")
        ui.onNodeWithText("No beat").assertIsSelected()
        tap("20 Hz")
        tap("Shuffle")
        ui.activityRule.scenario.recreate()
        waitFor("Shuffle · 20 Hz")
        ui.onNodeWithText("20 Hz").assertIsSelected()
        tap("System alarm")
        ui.onNodeWithText("Binaural tones").assertDoesNotExist()
        tap("Vibrate only")
        ui.onNodeWithText("Binaural tones").assertDoesNotExist()
        tap("Flute")
        ui.onNodeWithText("No beat").assertIsSelected()
        tap("40 Hz")
        tap("Sound and light")
        waitFor("Flute · 40 Hz")
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.planned != null }
        val planned = requireNotNull(clock.book.planned)
        assertEquals(WakeBeat.HZ40, planned.alarm.options.beat)
        clock.test(planned.alarm)
        ui.waitUntil(8000) {
            AlarmService.active.value != null &&
                audio.activePlaybackConfigurations.any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }
        }
        val ring = requireNotNull(AlarmService.active.value)
        assertEquals(WakeBeat.HZ40, ring.due.alarm.options.beat)
        assertEquals(Tone.FLUTE, ring.playbackTone())
        AlarmService.respond(context, ring, false)
        ui.waitUntil(8000) { AlarmService.active.value == null }
        assertEquals(planned, clock.book.planned)
        assertEquals(volume, audio.getStreamVolume(AudioManager.STREAM_ALARM))
    }
}
