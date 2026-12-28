package com.seemantgeolabs.xpsleep

import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.audio.AlarmFallback
import com.seemantgeolabs.xpsleep.audio.defaultAlarmTone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlarmFallbackTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun await(condition: () -> Boolean) {
        withTimeout(8000) { while (!condition()) delay(25) }
    }

    @Test fun systemFallbackUsesTheAlarmStreamAndFollowsTheCurrentGainWithoutChangingPhoneVolume() = runBlocking {
        val manager = context.getSystemService(AudioManager::class.java)
        val original = manager.getStreamVolume(AudioManager.STREAM_ALARM)
        val tone = requireNotNull(context.defaultAlarmTone())
        var requests = 0
        AlarmFallback(this, 0.01f) { requests++; tone }.use { alarm ->
            alarm.gain(0.02f)
            assertFalse(tone.isPlaying)
            assertEquals(0, requests)
            alarm.play()
            await { tone.isPlaying }
            assertEquals(AudioAttributes.USAGE_ALARM, tone.audioAttributes.usage)
            if (Build.VERSION.SDK_INT >= 28) {
                assertTrue(tone.isLooping)
                assertEquals(0.02f, tone.volume, 0.0001f)
            }
            alarm.gain(0.04f)
            alarm.play()
            if (Build.VERSION.SDK_INT >= 28) await { tone.volume == 0.04f }
            assertTrue(tone.isPlaying)
            assertEquals(original, manager.getStreamVolume(AudioManager.STREAM_ALARM))
        }
        coroutineContext.job.children.toList().joinAll()
        assertEquals(1, requests)
        assertFalse(tone.isPlaying)
        assertEquals(original, manager.getStreamVolume(AudioManager.STREAM_ALARM))
    }

    @Test fun aProviderThatReturnsAfterDismissalCannotStartItsTone() = runBlocking {
        val tone = requireNotNull(context.defaultAlarmTone())
        tone.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        val loading = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val alarm = AlarmFallback(this, 0.01f) {
            loading.countDown()
            check(resume.await(10, TimeUnit.SECONDS))
            tone
        }
        try {
            alarm.play()
            assertTrue(loading.await(5, TimeUnit.SECONDS))
            alarm.gain(0.03f)
        } finally {
            alarm.close()
            resume.countDown()
        }
        coroutineContext.job.children.toList().joinAll()
        alarm.gain(0.05f)
        alarm.play()
        alarm.close()
        assertFalse(tone.isPlaying)
        assertEquals(AudioAttributes.USAGE_MEDIA, tone.audioAttributes.usage)
    }

    @Test fun dismissalBeforeThePlayerReportsFailureNeverOpensTheDefaultAlarm() = runBlocking {
        var requests = 0
        val alarm = AlarmFallback(this, 0.04f) { requests++; null }
        alarm.close()
        withContext(Dispatchers.Default) {
            alarm.gain(0.02f)
            alarm.play()
        }
        coroutineContext.job.children.toList().joinAll()
        assertTrue(isActive)
        assertEquals(0, requests)
    }

    @Test fun anUnavailableDefaultAlarmDoesNotCancelTheParentOrRetryOpeningIt() = runBlocking {
        for (missing in listOf(true, false)) {
            var requests = 0
            AlarmFallback(this, 0.01f) {
                requests++
                if (missing) null else throw SecurityException("Audio service unavailable")
            }.use { alarm ->
                alarm.gain(0.02f)
                alarm.play()
                coroutineContext.job.children.toList().joinAll()
                alarm.play()
                coroutineContext.job.children.toList().joinAll()
                assertTrue(isActive)
                assertEquals(1, requests)
            }
        }
    }
}
