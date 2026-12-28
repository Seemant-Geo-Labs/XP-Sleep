package com.seemantgeolabs.xpsleep.audio

import com.seemantgeolabs.xpsleep.core.Tone
import com.seemantgeolabs.xpsleep.core.WakeBeat
import org.junit.Assert.*
import org.junit.Test

class AudioStreamTest {
    @Test fun alarmsStillRequestFocusAndCanPlayAfterARefusalOrServiceFailure() {
        for (alarm in listOf(false, true)) {
            var requests = 0
            assertTrue(playbackAllowed(alarm) { requests++; true })
            assertEquals(alarm, playbackAllowed(alarm) { requests++; false })
            assertEquals(alarm, playbackAllowed(alarm) { requests++; throw SecurityException() })
            assertEquals(alarm, playbackAllowed(alarm) { requests++; error("Audio service stopped") })
            assertEquals(4, requests)
            assertThrows(AssertionError::class.java) { playbackAllowed(alarm) { throw AssertionError() } }
        }
    }

    @Test fun shortWritesKeepEveryStereoSampleAndTheNextBufferStartsInPhase() {
        val expected = ShortArray(7200)
        fun synth() = Synthesis(Tone.HARP, WakeBeat.HZ40)
        synth().render(expected)
        for (capacity in listOf(1, 2, 46, 2100, 2399, 2400)) {
            val actual = ShortArray(expected.size)
            var used = 0
            var first: ShortArray? = null
            synth().stream({ used < actual.size }) { block, offset, remaining ->
                if (first == null) first = block
                assertSame(first, block)
                assertEquals(2400, block.size)
                assertEquals(used % block.size, offset)
                assertEquals(block.size - offset, remaining)
                val count = minOf(capacity, remaining)
                block.copyInto(actual, used, offset, offset + count)
                used += count
                count
            }
            assertEquals(actual.size, used)
            assertArrayEquals("Write capacity $capacity", expected, actual)
        }
    }

    @Test fun closingDuringAPartialWriteLeavesTheRestOfTheBufferUnplayed() {
        var active = true
        var calls = 0
        val audio = Synthesis(Tone.CHIME)
        audio.stream({ active }) { _, _, _ ->
            calls++
            active = false
            2
        }
        assertEquals(1, calls)
        audio.stream({ false }) { _, _, _ -> error("Closed") }
    }

    @Test fun aStoppedOrBrokenOutputFailsOnceSoTheAlarmCanUseItsFallback() {
        for (reported in listOf(-6, -1, 0, 2399)) {
            var calls = 0
            assertThrows(IllegalStateException::class.java) {
                Synthesis(Tone.PULSE).stream({ calls < 3 }) { _, _, _ ->
                    calls++
                    if (calls == 1) 2 else reported
                }
            }
            assertEquals(2, calls)
        }
    }
}
