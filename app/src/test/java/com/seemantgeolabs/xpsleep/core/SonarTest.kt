package com.seemantgeolabs.xpsleep.core

import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class SonarTest {
    private val hz = Sonar.FPS

    private fun tone(carrier: Int, strength: Double, offset: Double = 0.0, low: Int = 0, high: Int = 0) =
        ShortArray(Sonar.FRAME) { i ->
            val angle = 2 * PI * i / Sonar.RATE
            val wave = strength * sin(angle * carrier + offset) +
                low * sin(angle * (carrier - 250)) + high * cos(angle * (carrier + 250))
            wave.roundToInt().toShort()
        }

    private fun envelope(rate: Int, seconds: Int = 30, sampleRate: Int = hz, amplitude: Double = 12.0) =
        DoubleArray(sampleRate * seconds) { 1500 + amplitude * sin(2 * PI * rate * it / (60 * sampleRate)) }

    @Test fun probesUseTheSelectedCarrierAtLowAmplitudeForAllFrequencies() {
        assertEquals(48_000, Sonar.RATE)
        assertEquals(25, hz)
        for (f in listOf(18_000, 19_000, 20_000)) {
            val sonar = Sonar(f)
            val probe = sonar.probe()
            assertArrayEquals(tone(f, 3276.0), probe)
            assertEquals(Echo(0, 70, null), sonar.process(probe))
            assertEquals(Echo(0, 70, null), sonar.process(probe))
            val wrong = Sonar(if (f == 19_000) 18_000 else 19_000)
            assertNull(wrong.process(probe).movement)
        }
        invalid { Sonar(19_000).process(ShortArray(Sonar.FRAME - 1)) }
    }

    @Test fun weakClippedOrMaskedCarriersCannotBeMistakenForStillness() {
        val sonar = Sonar(19_000)
        assertEquals(Echo(null, 0, null), sonar.process(ShortArray(Sonar.FRAME)))
        assertNull(sonar.process(tone(19_000, 7.0)).movement)
        assertNull(sonar.process(tone(19_000, 31_500.0)).movement)
        assertEquals(0, sonar.process(tone(19_000, 30_500.0)).movement)
        assertEquals(Echo(null, 6, null), sonar.process(tone(19_000, 500.0, low = 500)))
        assertEquals(Echo(null, 6, null), sonar.process(tone(19_000, 500.0, high = 500)))
        assertEquals(Echo(null, 11, null), sonar.process(tone(19_000, 355.0, low = 110, high = 90)))
        assertEquals(Echo(0, 12, null), sonar.process(tone(19_000, 400.0, low = 110, high = 90)))
        assertEquals(Echo(0, 20, null), Sonar(19_000).process(tone(19_000, 1000.0, low = 140, high = 60)))
    }

    @Test fun phaseChangesFollowSmoothedMotionInsteadOfTheStaticSpeakerPath() {
        val sonar = Sonar(19_000)
        val stable = tone(19_000, 2000.0)
        assertEquals(0, sonar.process(stable).movement)
        val shifted = tone(19_000, 2000.0, 0.03)
        assertEquals(6, sonar.process(shifted).movement)
        assertEquals(5, sonar.process(shifted).movement)
        assertEquals(4, sonar.process(shifted).movement)
        val turn = tone(19_000, 2000.0, PI / 2)
        assertEquals(21, sonar.process(turn).movement)
        assertEquals(17, sonar.process(turn).movement)
        assertEquals(32, sonar.process(stable).movement)
        assertNull(sonar.process(ShortArray(Sonar.FRAME)).movement)
        assertEquals(0, sonar.process(turn).movement)
    }

    @Test fun changingBackgroundNoiseReducesMotionEvenWhenTheCarrierRemainsClear() {
        val sonar = Sonar(19_000)
        val stable = tone(19_000, 2000.0, low = 60, high = 20)
        val masked = tone(19_000, 2070.0, low = 60, high = 20)
        val stronger = tone(19_000, 2170.0, low = 60, high = 20)
        assertEquals(Echo(0, 34, null), sonar.process(stable, 10))
        assertEquals(Echo(0, 34, null), sonar.process(masked, 50))
        // Android may deliver two complete buffers in the same millisecond.
        assertEquals(Echo(1, 35, null), sonar.process(stronger, 50))
        // The phase reversal contributes 18 points on top of the decaying previous movement.
        assertEquals(Echo(19, 35, null), sonar.process(tone(19_000, 2170.0, PI, 60, 20), 90))
    }

    @Test fun anUntimedFrameKeepsTheSignalButBreaksTheClockComparison() {
        val sonar = Sonar(19_000)
        val stable = tone(19_000, 2000.0)
        val shifted = tone(19_000, 2000.0, 0.03)
        assertEquals(0, sonar.process(stable, 1000).movement)
        assertEquals(6, sonar.process(shifted).movement)
        assertEquals(5, sonar.process(shifted, 9000).movement)
        assertEquals(0, sonar.process(stable, 10_000).movement)
    }

    @Test fun rollingRespirationNeedsThirtySecondsOfContinuousUsableEcho() {
        val sonar = Sonar(19_000)
        val waves = envelope(15).take(100).map { tone(19_000, it) }
        repeat(749) { assertNull(sonar.process(waves[it % 100]).breaths) }
        assertEquals(15, sonar.process(waves[49]).breaths)
        repeat(125) { assertEquals(15, sonar.process(waves[(it + 50) % 100]).breaths) }
        assertNull(sonar.process(ShortArray(Sonar.FRAME)).breaths)
        repeat(749) { assertNull(sonar.process(waves[it % 100]).breaths) }
        assertEquals(15, sonar.process(waves[49]).breaths)
    }

    @Test fun repeatingEnvelopesReturnTheBaseRateAcrossTheExpectedRange() {
        for (rate in 6..30) {
            assertEquals("rate $rate", rate, respiration(envelope(rate), hz))
        }
        assertEquals(15, respiration(envelope(15, 20), hz))
        assertEquals(15, respiration(envelope(15, 30, 2), 2))
        assertNull(respiration(envelope(15, 19), hz))
        assertNull(respiration(envelope(15), 1))
        assertNull(respiration(doubleArrayOf(), 0))
        assertNull(respiration(envelope(15).apply { this[40] = Double.NaN }, hz))
        assertNull(respiration(DoubleArray(750) { Double.MAX_VALUE }, hz))
    }

    @Test fun weakIrregularOrTooFastMotionDoesNotBecomeABreathEstimate() {
        assertNull(respiration(envelope(15, amplitude = 0.1), hz))
        assertNull(respiration(DoubleArray(750) { 15_000.0 + sin(it / 16.0) }, hz))
        val random = Random(2026)
        assertNull(respiration(DoubleArray(750) { random.nextDouble(1.0, 5000.0) }, hz))
        assertNull(respiration(DoubleArray(750) { if (it == 360) 1700.0 else 1500.0 }, hz))
        for (rate in listOf(3, 4, 36, 40, 45, 50, 60, 75, 90)) {
            assertNull("Out-of-band rate $rate", respiration(envelope(rate), hz))
        }
    }
}
