package com.seemantgeolabs.xpsleep.audio

import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.AcousticFrames
import com.seemantgeolabs.xpsleep.sensors.SensorWindow
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** Exercise classifier failure and interruption with deterministic input, including cases a working model cannot trigger. */
class SoundAnalysisTest {
    private val start = 1_790_000_000_000L
    private var elapsed = 0L
    private val sensors = SensorWindow { elapsed }
    private val frames = AcousticFrames(sensors, 16_000, null)
    private val detection = SoundSettings(loudEvents = false)
    private val prefs = Preferences(noise = true, soundDetection = detection)
    private val events = mutableListOf<Event>()
    private val signal = ShortArray(SoundClassifier.SIZE) { 8192 }
    private val unavailable = "Sound model unavailable · measuring level only"

    private class Model : SoundModel {
        var label = 38
        var reads = 0
        var closes = 0
        var failClose = false
        var duringRead: () -> Unit = {}
        lateinit var borrowed: ShortArray

        override fun classify(pcm: ShortArray, settings: SoundSettings): Pair<EventType, Int>? {
            reads++
            borrowed = pcm
            duringRead()
            return settings.recognize { if (it == label) .86f else 0f }
        }

        override fun close() {
            closes++
            if (failClose) throw IOException("Model cleanup failed")
        }
    }

    private val model = Model()

    private fun listen(settings: SoundSettings = detection, open: () -> SoundModel = { model }) {
        frames.listen(open, prefs.copy(soundDetection = settings), { start + elapsed }) { event, clip, revision ->
            assertNull(clip)
            assertSame(sensors.acousticRevision, revision)
            events += event
        }
    }

    private fun read(level: Int = 8192): Sample {
        elapsed += 975
        frames.feed(if (level == 8192) signal else ShortArray(signal.size) { level.toShort() }, elapsed)
        return sensors.sample(start + elapsed - 975, 1)
    }

    @Test fun aMissingModelReportsSoundLevelsWithoutInventingSnoringOrLoadingItAgain() {
        var attempts = 0
        frames.use {
            listen { attempts++; throw IOException("Asset unavailable") }
            assertEquals(unavailable, sensors.signals().micStatus)
            repeat(3) {
                val sample = read()
                assertEquals(-12, sample.db)
                assertFalse(sample.snoreMeasured)
                assertEquals(0, sample.snoreSec)
                assertEquals(unavailable, sensors.signals().micStatus)
            }
        }
        assertTrue(events.isEmpty())
        assertEquals(1, attempts)
    }

    @Test fun failedInferenceClosesTheModelOnceAndKeepsPriorMeasurements() {
        frames.use {
            listen()
            assertEquals(1, read().snoreSec)
            assertArrayEquals(ShortArray(signal.size), model.borrowed)
            model.duringRead = { throw IOException("No inference result") }
            model.failClose = true
            repeat(2) {
                val current = read()
                assertEquals(-12, current.db)
                assertFalse(current.snoreMeasured)
                assertEquals(0, current.snoreSec)
                assertEquals(unavailable, sensors.signals().micStatus)
                assertArrayEquals(ShortArray(signal.size), model.borrowed)
            }
        }
        assertEquals(2, model.reads)
        assertEquals(1, model.closes)
        assertEquals(listOf(Event(start + 975, EventType.SNORE, confidence = 86)), events)
    }

    @Test fun signalAndSilenceDistinguishUnansweredSecondsFromMeasuredZeros() {
        frames.use {
            listen()
            repeat(2) {
                assertFalse(read(0).snoreMeasured)
                assertNull(sensors.signals().db)
            }
            assertFalse(read(5).snoreMeasured)
            assertEquals(-76, sensors.signals().db)
            assertEquals("Too quiet for sound recognition", sensors.signals().micStatus)
            assertEquals(0, model.reads)
            model.label = 494
            val measured = read(6)
            assertEquals(-75, measured.db)
            assertTrue(measured.snoreMeasured)
            assertEquals(0, measured.snoreSec)
            assertEquals("Listening", sensors.signals().micStatus)
            repeat(2) { assertNull(read(0).db) }
            assertEquals(-75, sensors.signals().db)
            assertFalse(read(0).snoreMeasured)
            assertNull(sensors.signals().db)
            assertTrue(sensors.signals().micStatus.startsWith("No microphone signal"))
        }
        assertEquals(1, model.reads)
        assertEquals(1, model.closes)
        assertTrue(events.isEmpty())
    }

    @Test fun disablingSnoringStillAllowsOtherCategoriesWithoutCountingSnoreFreeTime() {
        frames.use {
            listen(detection.adjust(SoundCategory.SNORE, Sensitivity.OFF))
            assertFalse(read().snoreMeasured)
            model.label = 0
            assertFalse(read().snoreMeasured)
        }
        assertEquals(listOf(Event(start + 1950, EventType.TALK, confidence = 86)), events)
    }

    @Test fun aResetDuringInferenceDropsTheLevelAndDetectionAndStartsWithFreshAudio() {
        frames.use {
            listen()
            model.duringRead = sensors::discardInterval
            val stale = read()
            assertFalse(stale.snoreMeasured)
            assertNull(stale.db)
            assertTrue(events.isEmpty())
            model.duringRead = {}
            assertNull(read().db)
            assertEquals(1, read().snoreSec)
        }
        assertEquals(2, model.reads)
        assertEquals(1, model.closes)
        assertEquals(listOf(Event(start + 2925, EventType.SNORE, confidence = 86)), events)
    }

    @Test fun suppressingDuplicateEventsKeepsEachMeasuredSecond() {
        val detections = mutableListOf<Event>()
        val seconds = mutableListOf<Boolean?>()
        SoundWindow({ model }, false, { event, clip -> assertNull(clip); detections += event },
            { _, snoring, _ -> seconds += snoring }, detection, { start + elapsed }).use { input ->
            for ((label, spacing) in listOf(38 to 15_000L, 0 to 30_000L)) {
                model.label = label
                for (at in listOf(0L, spacing - 1, spacing)) {
                    elapsed = at + if (label == 0) 15_001 else 0
                    input.feed(signal)
                }
            }
        }
        assertEquals(listOf(true, true, true, false, false, false), seconds)
        assertEquals(listOf(0L, 15_000L, 15_001L, 45_001L), detections.map { it.at - start })
        assertEquals(listOf(EventType.SNORE, EventType.SNORE, EventType.TALK, EventType.TALK), detections.map { it.type })
    }
}
