package com.seemantgeolabs.xpsleep.audio

import com.seemantgeolabs.xpsleep.core.Sonar
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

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

    @Test fun vocalFrequenciesSurviveAtTheSamePitchAndVolumeAlongsideTheProbe() {
        val filter = Downsample()
        val result = ShortArray(Sonar.FRAME / 3)
        fun level(hz: Int): Double {
            val step = 2 * PI * hz / 16_000
            val x = result.indices.sumOf { result[it] * cos(step * it) }
            val y = result.indices.sumOf { result[it] * sin(step * it) }
            return 2 * hypot(x, y) / result.size
        }
        for (carrier in listOf(18_000, 19_000, 20_000)) {
            val probe = Sonar(carrier).probe()
            val pcm = ShortArray(Sonar.FRAME) { i ->
                val phase = 2 * PI * i / Sonar.RATE
                (probe[i] + 4000 * sin(400 * phase) + 1200 * cos(2400 * phase)).roundToInt().toShort()
            }
            filter.reset()
            repeat(2) { filter.apply(pcm, result) }
            assertEquals(4000.0, level(400), 40.0)
            assertEquals(1200.0, level(2400), 12.0)
            assertTrue(level(carrier - 16_000) < 15.0)
        }
    }

    @Test fun adjacentMicrophoneFramesProduceTheSameAudioAsOneLongStream() {
        val frames = 5
        val pcm = ShortArray(frames * Sonar.FRAME) { i ->
            (16_000 * sin(2 * PI * 441 * i / Sonar.RATE)).roundToInt().toShort()
        }
        val expected = ShortArray(pcm.size / 3)
        Downsample().apply(pcm, expected)
        val actual = ShortArray(expected.size)
        val filter = Downsample()
        val block = ShortArray(Sonar.FRAME / 3)
        repeat(frames) { index ->
            filter.apply(pcm.copyOfRange(index * Sonar.FRAME, (index + 1) * Sonar.FRAME), block)
            block.copyInto(actual, index * block.size)
        }
        assertArrayEquals(expected, actual)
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
