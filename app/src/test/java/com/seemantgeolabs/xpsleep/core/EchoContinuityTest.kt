package com.seemantgeolabs.xpsleep.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class EchoContinuityTest {
    private val hz = Sonar.FPS
    private val frames = 30 * hz
    private val period = 1000L / hz

    private fun signal(rate: Int, phase: Double = 0.0) = DoubleArray(frames) {
        1500 + 20 * sin(2 * PI * rate * it / (60 * hz) + phase)
    }

    @Test fun aShortBurstCannotStandInForAWholeWindow() {
        for (seconds in listOf(7, 10, 15, 20)) {
            val early = signal(15).apply { fill(1500.0, seconds * hz) }
            val late = signal(15).apply { fill(1500.0, 0, frames - seconds * hz) }
            assertNull("First $seconds seconds", respiration(early, hz))
            assertNull("Last $seconds seconds", respiration(late, hz))
        }
    }

    @Test fun theMinimumSampleRateAndRecordingLengthBothApplyBeforeCheckingCycles() {
        for (rate in listOf(2, 4, hz, 50)) {
            val wave = DoubleArray(rate * 20) { 1200 + 20 * sin(2 * PI * it / (4 * rate)) }
            assertEquals(15, respiration(wave, rate))
            assertNull(respiration(wave.copyOf(wave.size - 1), rate))
        }
        for (rate in listOf(-1, 0, 1)) assertNull(respiration(signal(15), rate))
    }

    @Test fun flatOrNoisySectionsBreakThePatternAtAnyPosition() {
        val random = Random(5344)
        for (rate in listOf(6, 10, 15, 20, 25, 30)) {
            for (start in 0..20) {
                val wave = signal(rate, 0.73)
                val end = (start + 10) * hz
                wave.fill(1500.0, hz * start, end)
                assertNull("Flat $start to ${start + 10} at $rate", respiration(wave, hz))
                for (i in hz * start until end) wave[i] += random.nextDouble(-6.0, 6.0)
                assertNull("Noise $start to ${start + 10} at $rate", respiration(wave, hz))
            }
        }
    }

    @Test fun steadyAndGentlyChangingCyclesSurviveTheContinuityCheck() {
        val random = Random(345)
        for (rate in 6..30) for (phase in listOf(0.0, PI / 2, -PI / 4, PI)) {
            val clean = signal(rate, phase)
            assertEquals("Rate $rate at phase $phase", rate, respiration(clean, hz))
            val variation = DoubleArray(frames) { i ->
                val envelope = 1 + 0.2 * sin(2 * PI * i / frames)
                1500 + (clean[i] - 1500) * envelope + random.nextDouble(-4.0, 4.0)
            }
            val measured = requireNotNull(respiration(variation, hz)) { "Rate $rate at phase $phase" }
            assertTrue("Rate $rate measured $measured", abs(rate - measured) <= 1)
        }
    }

    @Test fun aCycleLongerThanTenSecondsDoesNotCountAsTheSlowestSupportedRate() {
        val slow = DoubleArray(frames) { 1500 + 20 * sin(2 * PI * 5.5 * it / (60 * hz)) }
        assertNull(respiration(slow, hz))
        assertEquals(6, respiration(signal(6), hz))
    }

    @Test fun quickVibrationsCannotAppearAsTheirSlowerHarmonics() {
        for (rate in listOf(31, 32, 80, 95, 130, 162, 250, 370, 500, 630, 737, 738, 739, 740)) {
            assertNull("$rate cycles per minute", respiration(signal(rate), hz))
        }
    }

    private fun probe(carrier: Int, amplitude: Double) = ShortArray(Sonar.FRAME) { i ->
        (amplitude * sin(2 * PI * carrier * i / Sonar.RATE)).roundToInt().toShort()
    }

    @Test fun aWeakSignalAgainstNeighboringFrequenciesResetsTheMovementBaseline() {
        for (hz in listOf(18_000, 19_000, 20_000)) {
            val sonar = Sonar(hz)
            val tone = probe(hz, 2000.0)
            fun noisy(level: Double): ShortArray {
                val low = probe(hz - 250, level)
                val high = probe(hz + 250, level)
                return ShortArray(tone.size) { (low[it] + tone[it] + high[it]).toShort() }
            }
            assertEquals(Echo(0, 12, null), sonar.process(noisy(500.0)))
            assertEquals(Echo(null, 11, null), sonar.process(noisy(550.0)))
            assertEquals(0, sonar.process(probe(hz, -2000.0)).movement)
            assertTrue(requireNotNull(sonar.process(tone).movement) > 0)
            assertNull(sonar.process(probe(hz, 7.0)).movement)
            assertEquals(0, sonar.process(probe(hz, 9.0)).movement)
            assertNull(sonar.process(probe(hz, 31_001.0)).movement)
            assertEquals(0, sonar.process(probe(hz, 30_999.0)).movement)
        }
    }

    @Test fun clearCarrierWithoutSustainedModulationStillMeasuresMovement() {
        val tone = probe(19_000, 1500.0)
        val waves = signal(15).take(100).map { probe(19_000, it) }
        val sonar = Sonar(19_000)
        repeat(frames) {
            val echo = sonar.process(if (it < hz * 7) waves[it % waves.size] else tone)
            assertNotNull(echo.movement)
            assertNull(echo.breaths)
        }
        repeat(frames) { sonar.process(waves[it % waves.size]) }
        assertEquals(15, sonar.process(waves[50]).breaths)
    }

    @Test fun aMicrophoneStallResetsTheMotionBaselineAndRequiresNewCycles() {
        val waves = signal(15).take(100).map { probe(18_000, it) }
        val sonar = Sonar(18_000)
        var time = 0L
        fun feed(i: Int): Echo {
            time += period
            return sonar.process(waves[i % waves.size], time)
        }
        repeat(frames - 1) { assertNull(feed(it).breaths) }
        time += 999 - period
        assertEquals(15, feed(frames - 1).breaths)
        for (gap in listOf(1000L, 5000L, -1L)) {
            time += gap - period
            val first = feed(25)
            assertEquals(0, first.movement)
            assertNull(first.breaths)
            for (i in 1 until frames - 1) assertNull(feed(i + 25).breaths)
            assertEquals(15, feed(frames + 24).breaths)
        }
    }
}
