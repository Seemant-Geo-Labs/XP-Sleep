package com.seemantgeolabs.xpsleep.sensors

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AcousticCaptureTest {
    private val start = 1_800_000_000_000L
    private val hz = 19_000
    private val source = Sonar(hz)
    private val probe = source.probe()
    private val counter = EchoCounter()
    private var now = 0L
    private val window = SensorWindow(counter) { now }
    private val frames = AcousticFrames(window, Sonar.RATE, source)
    private val prefs = Preferences(motion = false, sonar = true, light = false)

    private fun capture(read: (ShortArray) -> Boolean) = frames.use {
        it.capture({ now += 40; now }, read)
    }

    @Test fun aPartialReadAtDisconnectCannotAlterThePreviousSecondsMeasurements() {
        var reads = 0
        lateinit var last: ShortArray
        assertThrows(IOException::class.java) {
            capture { block ->
                if (reads++ == Sonar.FPS) {
                    last = block
                    block.fill(Short.MAX_VALUE, 0, block.size / 2)
                    throw IOException("Input disconnected")
                }
                probe.copyInto(block)
                true
            }
        }
        assertArrayEquals(ShortArray(Sonar.FRAME), last)
        assertEquals(1000L, now)
        assertEquals(EchoCheck(hz, 25, 25, 70), counter.result(hz))
        assertEquals(Sample(start, 1, Phase.UNKNOWN, echo = 0), window.sample(start, 1))
        assertEquals(Sample(start + 1000, 1, Phase.UNKNOWN), window.sample(start + 1000, 1))
    }

    @Test fun theInFlightBlockAfterSettlingCountsTowardNeitherTestNorJournal() {
        val moving = ShortArray(probe.size) { (-probe[it]).toShort() }
        var reads = 0
        capture { block ->
            when (reads++) {
                in 0..24 -> (if (reads % 2 == 0) probe else moving).copyInto(block)
                25 -> {
                    assertEquals(99, window.signals().echo)
                    window.discardInterval()
                    moving.copyInto(block)
                }
                in 26..50 -> probe.copyInto(block)
                else -> return@capture false
            }
            true
        }
        assertEquals(EchoCheck(hz, 50, 50, 70), counter.result(hz))
        val first = window.sample(start + 1040, 1)
        assertEquals(Sample(start + 1040, 1, Phase.UNKNOWN, echo = 0), first)
        assertEquals(Phase.QUIET, Analysis.classify(first, emptyList(), prefs).phase)
    }

    @Test fun receiverAndJournalApplyTheClearFrameRequirementOverTheirOwnWindows() {
        val samples = mutableListOf<Sample>()
        val clear = listOf(20, 19, 21, 20)
        var frame = 0
        capture { block ->
            val second = frame / Sonar.FPS
            val index = frame % Sonar.FPS
            if (index == 0 && second > 0) samples += window.sample(start + (second - 1) * 1000L, 1)
            if (second == clear.size) return@capture false
            if (index < clear[second]) probe.copyInto(block) else block.fill(0)
            frame++
            true
        }
        val check = counter.result(hz)
        assertEquals(EchoCheck(hz, 100, 80, 70), check)
        assertTrue(check.stable)
        assertEquals(listOf(0, 0, 0, 0), samples.map { it.echo })
        assertEquals(listOf(0, null, 0, 0), samples.map { it.activity })
        assertFalse(SensorTestResult(prefs, listOf(samples[1])).hasActivity)
        assertTrue(SensorTestResult(prefs, samples).hasActivity)
        assertTrue(samples.all { it.breaths == null })
    }
}
