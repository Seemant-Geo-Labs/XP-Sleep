package com.seemantgeolabs.xpsleep.core

import kotlin.math.PI
import kotlin.math.cos
import org.junit.Assert.*
import org.junit.Test

/** Two observations per second make the first and last ten-second windows easy to isolate. */
class EchoWindowTest {
    private val hz = 2

    @Test fun weakAndOverloadedInputsResetMovementAtTheExactAmplitudeLimits() {
        // Four samples per cycle give exact integer amplitudes without PCM rounding.
        // This reference signal goes directly to the detector. It is never played.
        val detector = Sonar(Sonar.RATE / 4)
        fun echo(amplitude: Int): Echo {
            val period = shortArrayOf(amplitude.toShort(), 0, (-amplitude).toShort(), 0)
            return detector.process(ShortArray(Sonar.FRAME) { period[it % period.size] })
        }
        for ((outside, edge) in listOf(7 to 8, 31_001 to 31_000)) {
            assertNull(echo(outside).movement)
            assertEquals(0, echo(edge).movement)
            assertTrue(requireNotNull(echo(-edge).movement) > 0)
            assertNull(echo(-outside).movement)
            assertEquals(0, echo(-edge).movement)
        }
    }

    private fun cycles(rate: Int, delay: Int, level: Double) = DoubleArray(30 * hz) { index ->
        val angle = 2 * PI * rate * index / (60 * hz)
        if (index < delay * hz) 1500.0 else 1500.0 + level * cos(angle)
    }

    @Test fun theFirstAndLastWindowsMustEachContainEnoughOfThePattern() {
        for (level in listOf(5.0, 20.0, 80.0)) {
            val delayed = cycles(15, 8, level)
            val earlyEnd = cycles(15, 7, level).reversedArray()
            assertNull(respiration(delayed, hz))
            assertNull(respiration(earlyEnd, hz))
            val complete = cycles(15, 0, level)
            assertEquals(15, respiration(complete, hz))
            assertEquals(15, respiration(complete.reversedArray(), hz))
        }
    }

    @Test fun normalizingForTheLengthOfTheOverlapKeepsTheTenSecondPeriod() {
        for (level in listOf(5.0, 20.0, 80.0)) {
            val pattern = cycles(6, 6, level)
            assertEquals(6, respiration(pattern, hz))
            assertEquals(6, respiration(pattern.reversedArray(), hz))
        }
    }
}
