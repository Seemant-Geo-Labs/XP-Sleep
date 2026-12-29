package com.seemantgeolabs.xpsleep

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.audio.SoundClassifier
import com.seemantgeolabs.xpsleep.audio.SoundWindow
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.AcousticFrames
import com.seemantgeolabs.xpsleep.sensors.SensorWindow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioPrivacyTest {
    private val openModel = { SoundClassifier(InstrumentationRegistry.getInstrumentation().targetContext) }
    private val levelOnly = SoundSettings(levels = SoundCategory.entries.associateWith { Sensitivity.OFF })
    private val record = Preferences(noise = true, clips = true, soundDetection = levelOnly)
    private val signal = ShortArray(SoundClassifier.SIZE) { if (it % 2 == 0) 9000 else -9000 }

    private fun window(receive: (ShortArray) -> Unit) =
        SoundWindow(openModel, true, { event, pcm ->
            assertEquals(EventType.NOISE, event.type)
            receive(requireNotNull(pcm))
        }, { db, snoring, status ->
            assertEquals("Listening", status)
            assertNotNull(db)
            assertNull(snoring)
        }, levelOnly)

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
        val input = SoundWindow(openModel, true, { _, _ -> fail("Incomplete clip was delivered") },
            { _, _, status ->
                assertEquals("Listening", status)
                if (++readings == 2) error("Window closed")
            }, levelOnly)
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

    @Test fun settlingCannotLeakIntoTheNextClipOrSuppressTheFirstNewDetection() {
        var elapsed = 0L
        val readings = SensorWindow { elapsed }
        val received = mutableListOf<ShortArray>()
        val fresh = ShortArray(signal.size) { 7100 }
        AcousticFrames(readings, 16_000, null).use { frames ->
            frames.listen(openModel, record, { 100_000 + elapsed }) { event, pcm, revision ->
                assertSame(readings.acousticRevision, revision)
                assertEquals(EventType.NOISE, event.type)
                assertEquals(101_960L, event.at)
                received += requireNotNull(pcm)
            }
            frames.feed(signal, elapsed)
            frames.feed(ShortArray(400) { -19 }, 40)
            assertNotNull(readings.signals().db)
            readings.discardInterval()
            frames.feed(signal, 80)
            assertNull(readings.signals().db)
            elapsed = 1000
            frames.feed(fresh.copyOfRange(0, fresh.size - 1), elapsed)
            assertNull(readings.signals().db)
            elapsed = 1960
            frames.feed(shortArrayOf(fresh.last()), elapsed)
            assertEquals(-13, readings.signals().db)
            assertTrue(received.isEmpty())
        }
        assertArrayEquals(fresh, received.single())
    }

    @Test fun closingBeforeTheNextFrameCannotDeliverADiscardedClip() {
        val readings = SensorWindow { 0L }
        AcousticFrames(readings, 16_000, null).use { frames ->
            frames.listen(openModel, record, ::now) { _, _, _ -> fail("Stale recording") }
            frames.feed(signal, 0)
            assertNotNull(readings.signals().db)
            readings.discardInterval()
        }
        assertNull(readings.signals().db)
    }

    @Test fun losingMicrophoneAccessDiscardsTheUnfinishedClipAndRetainsEarlierLevels() {
        val readings = SensorWindow { 0L }
        AcousticFrames(readings, 16_000, null).use { frames ->
            frames.listen(openModel, record, ::now) { _, _, _ -> fail("A partial recording escaped after microphone loss") }
            frames.feed(signal, 0)
            frames.feed(ShortArray(16_000) { 18 }, 960)
            assertNotNull(readings.signals().db)
            readings.loseMicrophone("Microphone blocked", sonar = false)
        }
        assertNull(readings.signals().db)
        assertEquals("Microphone blocked", readings.signals().micStatus)
        assertNotNull(readings.sample(100_000L, 2).db)
    }

    @Test fun stoppingOrFailingDuringAReadClearsTheBlockBeforeCloseCanEmitAPartialClip() {
        for (failed in listOf(false, true)) {
            val readings = SensorWindow { 0L }
            var position = 0
            lateinit var buffer: ShortArray
            AcousticFrames(readings, 16_000, null).use { frames ->
                frames.listen(openModel, record, ::now) { _, _, _ -> fail("A recording escaped a stopped input") }
                fun capture() = frames.capture({ position / 16L }) { block ->
                    buffer = block
                    block.fill(9000)
                    if (position == 16_000 && failed) error("Recording interrupted")
                    position += block.size
                    position <= 16_000
                }
                if (failed) assertThrows(IllegalStateException::class.java) { capture() } else capture()
                assertEquals(-11, readings.signals().db)
                assertEquals(640, buffer.size)
                assertTrue(buffer.all { it.toInt() == 0 })
            }
        }
    }

    @Test fun confirmedDigitalSilenceClearsTheLiveLevelButKeepsEarlierReadingsInTheInterval() {
        var elapsed = 0L
        val readings = SensorWindow { elapsed }
        val faint = ShortArray(signal.size) { if (it % 2 == 0) 3 else -3 }
        val silent = ShortArray(signal.size)
        AcousticFrames(readings, 16_000, null).use { frames ->
            frames.listen(openModel, record, ::now) { _, _, _ -> fail("Quiet input produced a clip") }
            fun feed(pcm: ShortArray) {
                elapsed += signal.size / 16
                frames.feed(pcm, elapsed)
            }
            feed(faint)
            assertEquals(-81, readings.signals().db)
            repeat(3) { feed(silent) }
            val silentNow = readings.signals()
            assertEquals("No microphone signal · check microphone access", silentNow.micStatus)
            assertNull(silentNow.db)
            val previous = readings.sample(100_000L, 4)
            assertEquals(-81, previous.db)
            assertFalse(previous.snoreMeasured)
            repeat(3) { feed(silent) }
            assertNull(readings.sample(104_000L, 3).db)
            feed(faint)
            assertEquals("Listening", readings.signals().micStatus)
            assertEquals(-81, readings.signals().db)
        }
    }

    @Test fun aLongOrReversedMicrophoneGapDiscardsPartialAudioAndStartsANewWindow() {
        for (gap in listOf(-1L, 999L, 1000L, 5000L)) {
            val readings = SensorWindow { 0L }
            val received = mutableListOf<ShortArray>()
            val fresh = ShortArray(signal.size) { 6010 }
            AcousticFrames(readings, 16_000, null).use { frames ->
                frames.listen(openModel, record, ::now) { _, pcm, _ -> received += requireNotNull(pcm) }
                frames.feed(signal, 1000)
                frames.feed(fresh, 1000 + gap)
            }
            assertArrayEquals("Gap $gap", if (gap == 999L) signal + fresh else fresh, received.single())
        }
    }

    @Test fun resettingTheSharedSonarStreamClearsTheDownsamplingFilterAndPreRoll() {
        val readings = SensorWindow { 0L }
        val received = mutableListOf<ShortArray>()
        val first = ShortArray(Sonar.FRAME) { 8500 }
        val silence = ShortArray(Sonar.FRAME)
        val second = ShortArray(Sonar.FRAME) { 6400 }
        AcousticFrames(readings, Sonar.RATE, Sonar(19_000)).use { frames ->
            frames.listen(openModel, record, ::now) { _, pcm, _ -> received += requireNotNull(pcm) }
            repeat(26) { frames.feed(first, it * 40L) }
            readings.discardInterval()
            frames.feed(first, 1040)
            frames.stopSonar()
            frames.feed(silence, 1080)
            repeat(24) { frames.feed(second, 1120 + it * 40L) }
        }
        val clip = received.single()
        assertEquals(16_000, clip.size)
        assertTrue(clip.take(640).all { it.toInt() == 0 })
        assertTrue(clip.last().toInt() in 6300..6500)
        assertNull(readings.signals().echo)
    }
}
