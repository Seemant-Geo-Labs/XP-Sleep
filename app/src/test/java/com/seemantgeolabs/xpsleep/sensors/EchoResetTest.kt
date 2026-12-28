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
        window.noise(-26, true, revision)
        assertEquals(Signals(), window.signals())
        assertEquals(Sample(start, 1, Phase.UNKNOWN), window.sample(start, 1))
        window.echo(echo, elapsed, window.acousticRevision)
        window.noise(-26, false, window.acousticRevision)
        assertEquals(91, window.signals().echo)
        assertEquals(-26, window.signals().db)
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
}
