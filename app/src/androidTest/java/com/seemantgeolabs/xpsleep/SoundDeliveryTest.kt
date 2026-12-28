package com.seemantgeolabs.xpsleep

import android.Manifest
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.alarms.ScheduledStart
import com.seemantgeolabs.xpsleep.audio.SoundService
import com.seemantgeolabs.xpsleep.core.Alarm
import com.seemantgeolabs.xpsleep.core.MINUTE
import com.seemantgeolabs.xpsleep.core.Preferences
import com.seemantgeolabs.xpsleep.core.Tone
import com.seemantgeolabs.xpsleep.core.WindDown
import com.seemantgeolabs.xpsleep.platform.MUSIC_ID
import com.seemantgeolabs.xpsleep.platform.RING_ID
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SoundDeliveryTest {
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private val clock get() = AlarmClock.get(context)
    private val audio get() = context.getSystemService(AudioManager::class.java)
    private val first = Preferences(windDown = WindDown(volume = 3))
    private val next = Preferences(windDown = WindDown(volume = 7))
    private var started = false

    @Before fun setup() {
        require(clock.book.ringing.isEmpty() && clock.book.alarms.isEmpty() && SoundService.current.value == null)
        if (Build.VERSION.SDK_INT >= 33) {
            instrument.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        SoundService.clearProblem()
        started = true
    }

    @After fun clean() {
        if (!started) return
        SoundService.stop()
        clock.book.ringing.forEach { AlarmService.respond(context, it, false) }
        runBlocking {
            withTimeout(10_000) {
                SoundService.current.first { it == null }
                clock.state.first { it.ringing.isEmpty() }
                AlarmService.active.first { it == null }
            }
            context.awaitRemoval(MUSIC_ID)
            context.awaitRemoval(RING_ID)
        }
        SoundService.clearProblem()
    }

    private fun expectQuiet(command: () -> Unit) = runBlocking {
        val heard = async(Dispatchers.Unconfined) {
            withTimeoutOrNull(1500) { SoundService.current.first { it != null } }
        }
        instrument.runOnMainSync { command() }
        instrument.waitForIdleSync()
        assertNull(heard.await())
        context.awaitRemoval(MUSIC_ID)
        assertFalse(audio.isMusicActive)
        assertNull(SoundService.problem.value)
    }

    @Test fun stoppingBeforeAndroidDeliversTheStartKeepsThePlayerSilent() = expectQuiet {
        SoundService.start(context, first)
        SoundService.stop()
    }

    @Test fun anAlarmCanInterruptAQueuedMixWithoutStoppingTheAlarmService() {
        expectQuiet {
            clock.test(Alarm(tone = Tone.SILENT))
            SoundService.start(context, first)
        }
        val ring = clock.book.ringing.single()
        assertEquals(ring, AlarmService.active.value)
        runBlocking { context.awaitNotice(RING_ID, ring.started) }
    }

    @Test fun stoppingFromTheNotificationLeavesANewerQueuedMixPlaying() = runBlocking {
        SoundService.start(context, first)
        withTimeout(5000) { SoundService.current.first { it?.level == first.windDown.level } }
        val stop = context.awaitAction(MUSIC_ID, "Stop")
        instrument.runOnMainSync {
            stop.send()
            SoundService.start(context, next)
        }
        val current = withTimeout(5000) { SoundService.current.first { it?.level == next.windDown.level } }
        instrument.waitForIdleSync()
        assertEquals(current, SoundService.current.value)
        val note = context.awaitNotice(MUSIC_ID) { it.actions.single().actionIntent != stop }
        assertNotEquals(stop, note.actions.single().actionIntent)
        assertNull(SoundService.problem.value)
    }

    @Test @LargeTest fun aLiveTimerChangeFadesAndReleasesPlaybackAtTheNewDeadline() = runBlocking {
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        SoundService.start(context, first.copy(soundMin = 0))
        val original = withTimeout(5000) { requireNotNull(SoundService.current.first { it != null }) }
        assertEquals(0L, original.end)
        val stop = context.awaitAction(MUSIC_ID, "Stop")
        val before = SystemClock.elapsedRealtime()
        SoundService.changeTimer(1)
        val changed = requireNotNull(SoundService.current.value)
        assertTrue(changed.start in before..SystemClock.elapsedRealtime())
        assertEquals(original.copy(start = changed.start, end = changed.start + MINUTE), changed)
        assertEquals(stop, context.awaitAction(MUSIC_ID, "Stop"))
        withTimeout(MINUTE + 10_000) { SoundService.current.first { it == null } }
        assertTrue(SystemClock.elapsedRealtime() >= changed.end)
        context.awaitRemoval(MUSIC_ID)
        assertNull(SoundService.problem.value)
        assertEquals(volume, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    @Test fun anInvalidTrackIndexIsRejectedBeforeAndroidStartsTheService() {
        assertThrows(IllegalArgumentException::class.java) { SoundService.start(context, first, 1) }
        assertNull(SoundService.current.value)
        assertNull(SoundService.problem.value)
    }

    @Test fun aMissingServiceReportsFailureToManualAndAutomaticCallers() {
        val missing = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName? = null
        }
        assertThrows(IllegalStateException::class.java) { SoundService.start(missing, first) }
        assertThrows(IllegalStateException::class.java) { TrackingService.start(missing) }
        val request = ScheduledStart.Smart(System.currentTimeMillis(), first.alarmDefaults)
        assertThrows(IllegalStateException::class.java) { TrackingService.start(missing, scheduled = request) }
        assertNull(SoundService.current.value)
        assertNull(TrackingService.live.value.running)
        assertFalse(TrackingService.live.value.starting)
    }

    @Test fun aFreshStartAfterCancellationPlaysOnlyTheRequestedMix() = runBlocking {
        val heard = mutableListOf<Int>()
        val observer = launch(Dispatchers.Unconfined) {
            SoundService.current.collect { timer -> timer?.let { heard += it.level } }
        }
        try {
            instrument.runOnMainSync {
                SoundService.start(context, first)
                SoundService.stop()
                SoundService.start(context, next)
            }
            withTimeout(5000) { SoundService.current.first { it?.level == next.windDown.level } }
            instrument.waitForIdleSync()
            assertEquals(next.windDown.level, SoundService.current.value?.level)
            assertEquals(listOf(next.windDown.level), heard)
            assertNull(SoundService.problem.value)
        } finally {
            observer.cancelAndJoin()
        }
    }
}
