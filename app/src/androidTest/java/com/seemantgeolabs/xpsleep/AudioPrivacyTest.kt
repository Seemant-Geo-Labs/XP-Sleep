package com.seemantgeolabs.xpsleep

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.audio.SoundClassifier
import com.seemantgeolabs.xpsleep.audio.SoundWindow
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioPrivacyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val levelOnly = SoundSettings(levels = SoundCategory.entries.associateWith { Sensitivity.OFF })
    private val signal = ShortArray(SoundClassifier.SIZE) { if (it % 2 == 0) 9000 else -9000 }

    private fun window(receive: (ShortArray) -> Unit) =
        SoundWindow(context, true, { event, pcm ->
            assertEquals(EventType.NOISE, event.type)
            receive(requireNotNull(pcm))
        }, { _, _ -> }, { fail(it) }, levelOnly)

    @Test fun throwingDuringDeliveryCannotRetainOrRedeliverAFullOrPartialClip() {
        for (full in listOf(true, false)) {
            val deliveries = mutableListOf<ShortArray>()
            val input = window { clip ->
                deliveries += clip
                assertEquals(9000, clip.first().toInt())
                throw IllegalStateException("Synthetic storage failure")
            }
            assertThrows(IllegalStateException::class.java) {
                input.feed(signal)
                if (full) input.feed(ShortArray(64_000) { 7 }) else input.close()
            }
            assertEquals(1, deliveries.size)
            assertEquals(signal.size + if (full) 64_000 else 0, deliveries.single().size)
            assertTrue("Unclaimed audio was retained", deliveries.single().all { it.toInt() == 0 })
            input.close()
            assertEquals(1, deliveries.size)
        }
    }

    @Test fun closingDeliversOnlyTheCapturedDurationAndRejectsLaterAudio() {
        val received = mutableListOf<ShortArray>()
        val input = window { received += it }
        input.feed(signal)
        input.feed(shortArrayOf(1234, 5678))
        assertTrue(received.isEmpty())
        input.close()
        input.close()
        assertArrayEquals(signal + shortArrayOf(1234, 5678), received.single())
        assertThrows(IllegalStateException::class.java) { input.feed(signal) }
    }

    @Test fun failedAnalysisDiscardsThePendingClipEvenWhenTheCallerClosesTheStream() {
        var readings = 0
        val input = SoundWindow(context, true, { _, _ -> fail("Incomplete clip was delivered") },
            { _, _ -> if (++readings == 2) error("Window closed") }, { fail(it) }, levelOnly)
        input.feed(signal)
        assertThrows(IllegalStateException::class.java) { input.feed(signal) }
        input.close()
        assertEquals(2, readings)
        assertThrows(IllegalStateException::class.java) { input.feed(signal) }
    }

    @Test fun recordingKeepsOnlyTheLastTwoSecondsBeforeDetectionAndFourSecondsAfter() {
        val received = mutableListOf<ShortArray>()
        val quiet = ShortArray(signal.size * 3) { (it % 60).toShort() }
        val tail = ShortArray(64_000) { 71 }
        window { received += it }.use { input ->
            input.feed(quiet)
            input.feed(signal)
            input.feed(tail)
            assertEquals(1, received.size)
            input.feed(ShortArray(5000) { -11 })
        }
        val before = quiet.copyOfRange(quiet.size - (32_000 - signal.size), quiet.size)
        assertArrayEquals(before + signal + tail, received.single())
    }
}
