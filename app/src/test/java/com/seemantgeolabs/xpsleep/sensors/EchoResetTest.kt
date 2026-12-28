package com.seemantgeolabs.xpsleep.sensors

import com.seemantgeolabs.xpsleep.core.*
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class EchoResetTest {
    private var elapsed = 0L
    private val window = SensorWindow { elapsed }
    private val sonar = Sonar(19_000)
    private val frames = AcousticFrames(window, Sonar.RATE, sonar)
    private val start = 1_800_000_000_000L

    private fun read(block: ShortArray) {
        elapsed += 40
        frames.feed(block, elapsed)
    }

    @Test fun aStoppedOrFailedCaptureClearsTheEntireReusableMicrophoneBuffer() {
        for (failure in listOf(false, true)) {
            val stream = AcousticFrames(window, Sonar.RATE, Sonar(19_000))
            var reads = 0
            lateinit var buffer: ShortArray
            fun capture() = stream.capture({ elapsed += 40; elapsed }) { input ->
                input.fill(1234)
                if (++reads == 1) {
                    buffer = input
                    true
                } else {
                    assertSame(buffer, input)
                    if (failure) throw java.io.IOException("Microphone disconnected")
                    false
                }
            }
            stream.use {
                if (failure) assertThrows(java.io.IOException::class.java) { capture() } else capture()
                assertEquals(2, reads)
                assertArrayEquals(ShortArray(Sonar.FRAME), buffer)
                window.discardInterval()
            }
        }
    }

    @Test fun settlingMotionMustNotReachTheFirstQuietPeriod() {
        val positive = sonar.probe()
        val negative = ShortArray(positive.size) { (-positive[it]).toShort() }
        repeat(125) { read(if (it % 2 == 0) negative else positive) }
        assertEquals(100, window.signals().echo)
        window.discardInterval()
        read(negative)
        assertNull(window.signals().echo)
        repeat(750) { read(positive) }
        val first = window.sample(start, 30)
        assertEquals(0, first.echo)
        assertTrue(first.sparse.isEmpty())
        assertEquals(Phase.QUIET, Analysis.classify(first, emptyList(), Preferences(sonar = true)).phase)
    }

    @Test fun firstPostGapRateNeedsFreshCycles() {
        val tones = List(100) { i ->
            val signal = 1500 + 20 * sin(2 * PI * i / 100)
            ShortArray(Sonar.FRAME) { (signal * sin(2 * PI * 19_000 * it / Sonar.RATE)).roundToInt().toShort() }
        }
        repeat(750) { read(tones[it % 100]) }
        assertEquals(15, window.sample(start, 30).breaths)
        read(tones[50])
        assertEquals(15, window.signals().breaths)
        window.discardInterval()
        read(tones[51])
        repeat(749) {
            read(tones[it % 100])
            assertNull(window.signals().breaths)
        }
        read(tones[49])
        assertEquals(15, window.signals().breaths)
        assertEquals(15, window.sample(start + MINUTE, 30).breaths)
    }

    @Test fun aFrameInFlightCannotRepopulateTheWindowEvenAtTheSameMillisecond() {
        val revision = window.acousticRevision
        val echo = Echo(91, 25, 15)
        window.discardInterval()
        window.echo(echo, elapsed, revision)
        window.noise(-26, true, revision, "Old input")
        assertEquals(Signals(), window.signals())
        assertEquals(Sample(start, 1, Phase.UNKNOWN), window.sample(start, 1))
        window.echo(echo, elapsed, window.acousticRevision)
        window.noise(-26, false, window.acousticRevision, "Listening")
        window.noise(null, null, revision, "Stale silence")
        assertEquals(91, window.signals().echo)
        assertEquals(-26, window.signals().db)
        assertEquals("Listening", window.signals().micStatus)
    }

    @Test fun confirmedSilenceExpiresOnlyTheLiveValueAndANewReadingRestoresIt() {
        window.noise(-31, true, status = "Listening")
        window.noise(null, null, status = "No signal")
        assertEquals(Signals(micStatus = "No signal"), window.signals())
        assertEquals(Sample(start, 4, Phase.UNKNOWN, db = -31, snoreSec = 1), window.sample(start, 4))
        assertEquals(Sample(start + 4000, 1, Phase.UNKNOWN), window.sample(start + 4000, 1))
        window.noise(-80, null, status = "Too quiet")
        assertEquals(Signals(db = -80, micStatus = "Too quiet"), window.signals())
        assertFalse(window.sample(start + 5000, 1).snoreMeasured)
    }

    @Test fun disablingTheProbeStopsProcessingEchoesWithoutClosingTheStream() {
        frames.use {
            assertTrue(it.probing)
            it.stopSonar()
            assertFalse(it.probing)
            read(sonar.probe())
            assertEquals(Signals(), window.signals())
        }
    }

    @Test fun silencingTheSharedInputKeepsOtherSensorsAndInvalidatesQueuedAudio() {
        val previous = window.acousticRevision
        window.noise(-24, true, previous, "Listening")
        window.brightness(84f)
        window.acceleration(1.0, 0.0, 9.8)
        repeat(25) { window.echo(Echo(4, 30, 15), elapsed, previous) }
        assertEquals(4, window.signals().echo)
        assertEquals(15, window.signals().breaths)
        window.loseMicrophone("Silenced", sonar = true)
        assertNotSame(previous, window.acousticRevision)
        window.echo(Echo(92, 30, 28), elapsed, previous)
        window.noise(-11, false, previous, "Delayed reading")
        assertEquals(Signals(movement = 0, lux = 84, micStatus = "Silenced",
            echoStatus = "Sonar stopped · microphone unavailable"), window.signals())
        val earlier = window.sample(start, 1)
        assertEquals(-24, earlier.db)
        assertEquals(1, earlier.snoreSec)
        assertEquals(15, earlier.breaths)
        assertEquals(9, earlier.echo)
        assertTrue(SignalMetric.SONAR in earlier.sparse)
        assertNull(window.sample(start + 1000, 1).db)
        val sound = SensorWindow { elapsed }
        sound.noise(-55, null)
        sound.loseMicrophone("Silenced", sonar = false)
        assertEquals(Signals(micStatus = "Silenced"), sound.signals())
    }
}
