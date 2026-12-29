package com.seemantgeolabs.xpsleep.audio

import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.AcousticFrames
import com.seemantgeolabs.xpsleep.sensors.SensorWindow
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SoundCaptureTest {
    private val start = 1_790_000_000_000L
    private val levels = SoundSettings(levels = SoundCategory.entries.associateWith { Sensitivity.OFF })
    private val options = Preferences(noise = true, clips = true, soundDetection = levels)
    private val events = mutableListOf<Event>()
    private val clips = mutableListOf<ShortArray>()
    private val loud = ShortArray(SoundClassifier.SIZE) { 8192 }
    private var opened = 0
    private var elapsed = 0L

    private fun unavailable(): SoundModel {
        opened++
        error("All model categories are off")
    }

    private fun window(settings: SoundSettings = levels) =
        SoundWindow(::unavailable, true, { event, samples ->
            events += event
            if (samples != null) clips += samples
        }, { _, snoring, _ -> assertNull(snoring) }, settings, { start + elapsed })

    @Test fun aSecondDetectionDuringCaptureHasItsOwnMarkerButCannotReplaceTheClip() {
        val tail = ShortArray(64_000) { 7010 }
        window().use {
            it.feed(loud)
            elapsed = 30_000
            it.feed(tail)
            assertEquals(listOf(start + elapsed, start), events.map { event -> event.at })
            assertTrue(events.all { event -> event.type == EventType.NOISE && event.confidence == null })
            it.feed(loud)
        }
        assertEquals(0, opened)
        assertArrayEquals(loud + tail, clips.single())
    }

    @Test fun theThresholdAppliesToSavingOnlyAndPartialClipsNeverIncludeUnwrittenAudio() {
        for (limit in listOf(-13, -12, -11)) {
            clips.clear()
            events.clear()
            val input = window(levels.copy(clipDb = limit))
            input.feed(loud)
            input.feed(shortArrayOf(77))
            input.close()
            input.close()
            assertEquals(listOf(Event(start, EventType.NOISE)), events)
            if (limit > -12) assertTrue(clips.isEmpty()) else assertArrayEquals(loud + shortArrayOf(77), clips.single())
            assertThrows(IllegalStateException::class.java) { input.feed(loud) }
        }
        assertEquals(0, opened)
    }

    @Test fun aBreakResetsTheRollingBufferAndLoudnessBaseline() {
        val partial = ShortArray(9000) { 2900 }
        val fresh = ShortArray(loud.size) { 800 }
        window().use {
            repeat(80) { _ -> it.feed(loud) }
            it.feed(partial)
            it.discard()
            events.clear()
            clips.clear()
            val before = ShortArray(loud.size * 3) { i -> (i % 19).toShort() }
            it.feed(before)
            it.feed(fresh)
            it.feed(shortArrayOf(920))
            val expected = (before + fresh).takeLast(32_000).toShortArray() + shortArrayOf(920)
            it.close()
            assertArrayEquals(expected, clips.single())
        }
        assertEquals(listOf(Event(start, EventType.NOISE)), events)
    }

    @Test fun disconnectDuringAReadCannotFlushARecordingEvenOnTheNextClose() {
        for (failure in listOf(true, false)) {
            val sensors = SensorWindow { elapsed }
            val frames = AcousticFrames(sensors, 16_000, null)
            frames.listen(::unavailable, options, { start + elapsed }) { _, _, _ -> fail("Interrupted clip escaped") }
            lateinit var last: ShortArray
            elapsed = 0
            fun run() = frames.capture({ elapsed }) { block ->
                block.fill(8192)
                last = block
                elapsed += 40
                if (failure && elapsed > 1000) throw IOException("Disconnected")
                elapsed <= 1000
            }
            if (failure) assertThrows(IOException::class.java, ::run) else run()
            assertArrayEquals(ShortArray(640), last)
            frames.close()
            assertEquals(-12, sensors.sample(start, 1).db)
        }
        assertEquals(0, opened)
    }

    @Test fun aLongGapClearsTheLastFilterSamplesWithoutRestartingTheInput() {
        val sensors = SensorWindow { elapsed }
        val raw = ShortArray(Sonar.FRAME) { 8192 }
        AcousticFrames(sensors, Sonar.RATE, null).use { frames ->
            frames.listen(::unavailable, options, { start + elapsed }) { event, pcm, _ ->
                events += event
                clips += requireNotNull(pcm)
            }
            repeat(25) { elapsed += 40; frames.feed(raw, elapsed) }
            assertNotNull(sensors.signals().db)
            elapsed += 1000
            frames.feed(ShortArray(Sonar.FRAME), elapsed)
            repeat(24) { elapsed += 40; frames.feed(raw, elapsed) }
        }
        assertEquals(0, opened)
        assertEquals(listOf(Event(start + elapsed, EventType.NOISE)), events)
        val clip = clips.single()
        assertEquals(16_000, clip.size)
        assertArrayEquals(ShortArray(640), clip.copyOf(640))
        assertTrue(clip.last().toInt() in 8100..8300)
    }
}
