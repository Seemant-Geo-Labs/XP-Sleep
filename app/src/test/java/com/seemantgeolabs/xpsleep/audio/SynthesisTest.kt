package com.seemantgeolabs.xpsleep.audio

import com.seemantgeolabs.xpsleep.core.SOUNDS
import com.seemantgeolabs.xpsleep.core.Tone
import com.seemantgeolabs.xpsleep.core.WakeBeat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class SynthesisTest {
    private val rate = Synthesis.RATE

    /** Reference levels for the approved mix, in 16-bit PCM units. Each window is 200 ms. */
    private data class Levels(val rms: Int, val change: Int, val mean: Int)

    private fun ShortArray.checkWindow(name: String, startMs: Int, expected: Levels) {
        val start = startMs * rate / 1000
        val count = rate / 5
        var sum = 0.0
        var power = 0.0
        var changes = 0.0
        var last = 0.0
        for (index in start until start + count) {
            val value = this[index * 2].toDouble()
            sum += value
            power += value * value
            if (index > start) changes += (value - last) * (value - last)
            last = value
        }
        val label = "$name at $startMs ms"
        // RMS catches envelope changes, adjacent differences catch pitch and noise changes.
        assertEquals("$label level", expected.rms.toDouble(), sqrt(power / count), 2.0)
        assertEquals("$label brightness", expected.change.toDouble(), sqrt(changes / (count - 1)), 2.0)
        assertEquals("$label offset", expected.mean.toDouble(), sum / count, 2.0)
    }

    private fun checkTone(tone: Tone, attack: Levels, middle: Levels, repeat: Levels) {
        val pcm = ShortArray(rate * 6)
        Synthesis(tone, random = Random(12345)).render(pcm)
        pcm.checkWindow(tone.name, 0, attack)
        pcm.checkWindow(tone.name, 1000, middle)
        pcm.checkWindow(tone.name, 2800, repeat)
    }

    @Test fun pitchedAlarmsKeepTheirAttackHarmonyAndReleaseAcrossNotes() {
        checkTone(Tone.CHIME, Levels(8857, 1050, 14), Levels(7062, 978, -2), Levels(7719, 1695, 8))
        checkTone(Tone.HARP, Levels(7573, 688, -6), Levels(4787, 647, -8), Levels(3572, 368, -7))
        checkTone(Tone.FLUTE, Levels(9247, 1026, 23), Levels(12349, 1728, -29), Levels(12388, 2749, -20))
    }

    @Test fun oneStereoFrameAtATimePreservesBothChannelsAndTheNextBuffer() {
        for (alarm in listOf(Tone.HARP, null)) {
            fun warmedUp() = Synthesis(alarm, WakeBeat.HZ40, Random(12345)).apply {
                mix(mapOf("beat" to 50, "surf" to 35))
                render(ShortArray(2400))
            }
            val chunked = warmedUp()
            val expected = ShortArray(512).also(warmedUp()::render)
            val actual = ShortArray(512)
            val pair = ShortArray(2)
            repeat(128) { index ->
                chunked.render(pair)
                pair.copyInto(actual, index * 2)
            }
            ShortArray(256).also(chunked::render).copyInto(actual, 256)
            assertTrue((0 until 128).any { actual[2 * it] != actual[2 * it + 1] })
            assertArrayEquals(expected, actual)
        }
    }

    @Test fun birdsAndTideKeepTheirChangesInPitchAndLevel() {
        checkTone(Tone.BIRDS, Levels(6736, 2838, 2), Levels(3909, 1657, 1), Levels(8645, 3840, 6))
        checkTone(Tone.TIDE, Levels(8767, 2084, 624), Levels(6709, 2226, -3727), Levels(4486, 1779, -2743))
    }

    @Test fun bellsKeepThePhaseOfTheirOvertonesAtAttackAndAtTheEndOfBirdsong() {
        val pcm = ShortArray(rate * 3)
        // Direct sine values, with room for the 8192-step waveform lookup and PCM rounding.
        Synthesis(Tone.CHIME).render(pcm)
        for ((ms, value) in listOf(30 to -20324, 63 to -10358, 100 to 5582, 1100 to 4979)) {
            assertEquals("$ms ms", value.toDouble(), pcm[2 * ms * rate / 1000].toDouble(), 24.0)
        }
        Synthesis(Tone.BIRDS).render(pcm)
        assertEquals(1073.0, pcm[2 * 1100 * rate / 1000].toDouble(), 9.0)
    }

    @Test fun fluteAndPulseReleaseBeforeTheRestAndStartTheNextNoteFromSilence() {
        fun verify(tone: Tone, endMs: Int, nextMs: Int, limit: Int) {
            val pcm = ShortArray(rate * 2)
            Synthesis(tone).render(pcm)
            val end = endMs * rate / 1000
            val next = nextMs * rate / 1000
            for (i in end - rate / 1000 until end) assertTrue(abs(pcm[i * 2].toInt()) <= limit)
            for (i in end..next) assertEquals(0, pcm[i * 2].toInt())
            assertTrue((next + 1 until next + rate / 100).any { abs(pcm[it * 2].toInt()) > 500 })
        }
        verify(Tone.FLUTE, 840, 880, 166)
        verify(Tone.PULSE, 260, 460, 1800)
    }

    @Test fun pulseLeavesASilentBreakAndReturnsAtTheSameLevel() {
        val pcm = ShortArray(rate * 6)
        Synthesis(Tone.PULSE).render(pcm)
        pcm.checkWindow("Pulse", 0, Levels(15574, 3580, -20))
        pcm.checkWindow("Pulse", 2800, Levels(15909, 3657, 0))
        for (frame in (1840 * rate / 1000) until (2760 * rate / 1000)) {
            assertEquals(0, pcm[frame * 2].toInt())
            assertEquals(0, pcm[frame * 2 + 1].toInt())
        }
    }

    private fun layer(name: String, first: Levels, later: Levels) {
        val stream = Synthesis(random = Random(12345))
        stream.mix(mapOf(name to 70))
        stream.render(ShortArray(2400))
        val pcm = ShortArray(rate * 3)
        stream.render(pcm)
        pcm.checkWindow(name, 0, first)
        pcm.checkWindow(name, 1000, later)
    }

    @Test fun noiseColorsStayDistinctWithoutLosingLowFrequenciesBetweenWrites() {
        layer("white", Levels(4444, 6280, 26), Levels(4441, 6274, -141))
        layer("pink", Levels(6695, 5046, 793), Levels(9124, 5046, -6333))
        layer("brown", Levels(7816, 602, 790), Levels(8449, 602, -5520))
    }

    @Test fun windDownSurfacesKeepTheirIndividualEnvelopes() {
        layer("rain", Levels(5929, 5601, 653), Levels(5785, 5431, 2952))
        layer("surf", Levels(5367, 2117, 628), Levels(9678, 3186, -6677))
        layer("fire", Levels(5548, 1983, 401), Levels(4485, 1254, 1859))
        layer("forest", Levels(2442, 1207, 254), Levels(2671, 711, -1864))
        layer("fan", Levels(4424, 1160, 482), Levels(4935, 1160, -3270))
        layer("chimes", Levels(5086, 560, -26), Levels(1548, 170, -8))
    }

    @Test fun allLayersTogetherRampFromSilenceToTheNormalizedMix() {
        val stream = Synthesis(random = Random(12345))
        stream.mix(SOUNDS.keys.associateWith { 100 })
        val pcm = ShortArray(rate * 6)
        stream.render(pcm)
        pcm.checkWindow("Ramp", 0, Levels(592, 433, 223))
        pcm.checkWindow("Ramp", 1000, Levels(4917, 4247, 117))
        pcm.checkWindow("Ramp", 2800, Levels(15090, 10417, 8444))
        assertTrue(pcm.all { abs(it.toInt()) <= 32767 })
    }

    @Test fun theStereoLayerStartsInPhaseAndAddsToEachChannelWithoutInvertingTheAlarm() {
        val pulse = ShortArray(rate / 5)
        val mix = ShortArray(pulse.size)
        Synthesis(Tone.PULSE).render(pulse)
        Synthesis(Tone.PULSE, WakeBeat.HZ40).render(mix)
        checkPair(mix, pulse, 180, 220, 2400.0, 40)
        for ((key, hz) in listOf("beat" to 180, "beat2" to 210)) {
            val synth = Synthesis()
            synth.mix(mapOf(key to 100))
            synth.render(mix)
            checkPair(mix, ShortArray(mix.size), hz, if (hz == 180) 184 else 212, 6440.0, 100)
        }
    }

    private fun checkPair(pcm: ShortArray, base: ShortArray, left: Int, right: Int, peak: Double, attackMs: Int) {
        for (frame in 0 until pcm.size / 2) {
            val seconds = frame.toDouble() / rate
            val level = peak * (seconds * 1000 / attackMs).coerceAtMost(1.0)
            for (side in 0..1) {
                val hz = if (side == 0) left else right
                val index = frame * 2 + side
                val layer = pcm[index].toDouble() - base[index]
                // Sine lookup quantization and a single frame's gain step each contribute a few PCM units.
                assertEquals(level * sin(seconds * hz * 2 * PI), layer, 9.0)
            }
        }
    }
}
