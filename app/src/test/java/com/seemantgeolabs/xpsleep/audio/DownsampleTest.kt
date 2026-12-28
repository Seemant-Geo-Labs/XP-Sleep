package com.seemantgeolabs.xpsleep.audio

import com.seemantgeolabs.xpsleep.core.Sonar
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class DownsampleTest {
    @Test fun decimationRemovesTheSonarCarrierButKeepsALowFrequencySignal() {
        val filter = Downsample()
        val result = ShortArray(Sonar.FRAME / 3)
        for (frequency in listOf(18_000, 19_000, 20_000)) {
            val block = Sonar(frequency).probe().map { (it + 1400).toShort() }.toShortArray()
            repeat(2) { filter.apply(block, result) }
            assertTrue(result.all { abs(it - 1400) < 15 })
        }
    }

    @Test fun resetKeepsSamplesFromCrossingASessionBoundary() {
        val filter = Downsample()
        val result = ShortArray(16)
        val signal = ShortArray(48) { 1500 }
        val silence = ShortArray(48)
        filter.apply(signal, result)
        filter.apply(silence, result)
        assertTrue(result.any { it.toInt() != 0 })
        filter.apply(signal, result)
        filter.reset()
        filter.apply(silence, result)
        assertArrayEquals(ShortArray(16), result)
        assertArrayEquals(ShortArray(48) { 1500 }, signal)
    }

    @Test fun aPartialBlockOrMismatchedDestinationCannotOverwritePreviousReadings() {
        val filter = Downsample()
        val result = ShortArray(16) { 16 }
        assertThrows(IllegalArgumentException::class.java) { filter.apply(ShortArray(45), ShortArray(15)) }
        for (size in listOf(0, 47, 49, 96)) {
            assertThrows(IllegalArgumentException::class.java) { filter.apply(ShortArray(size), result) }
            assertArrayEquals(ShortArray(16) { 16 }, result)
        }
    }
}
