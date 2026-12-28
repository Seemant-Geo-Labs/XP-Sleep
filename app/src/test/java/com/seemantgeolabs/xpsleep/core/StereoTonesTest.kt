package com.seemantgeolabs.xpsleep.core

import com.seemantgeolabs.xpsleep.audio.Synthesis
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class StereoTonesTest {
    private val rate = Synthesis.RATE
    private val at = 1_795_000_000_000L

    /** Strength of one frequency on a single channel, measured over an entire second. */
    private fun amplitude(pcm: ShortArray, channel: Int, hz: Int): Double {
        var x = 0.0
        var y = 0.0
        for (frame in 0 until rate) {
            val phase = 2.0 * PI * hz * frame / rate
            val value = pcm[2 * frame + channel].toInt()
            x += value * cos(phase)
            y += value * sin(phase)
        }
        return 2 * hypot(x, y) / rate
    }

    @Test fun changingTheBedtimeLayerCrossfadesToTheSelectedPairInTheSameStream() {
        val synth = Synthesis()
        assertThrows(IllegalArgumentException::class.java) { synth.render(ShortArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { synth.render(ShortArray(3)) }
        val block = ShortArray(rate * 2)
        for ((key, left, right) in listOf(Triple("beat", 180, 184), Triple("beat2", 210, 212))) {
            val selected = mapOf(key to 50)
            val wind = WindDown().save("Headphones", selected)
            val prefs = Preferences(windDown = wind, mix = selected)
            val saved = json.decodeFromString<Preferences>(json.encodeToString(prefs)).checked()
            assertEquals(selected, saved.windDown.saved.getValue("Headphones"))
            assertEquals(selected, saved.soundProgram().mix)
            synth.mix(saved.mix)
            synth.render(ShortArray(2400))
            synth.render(block)
            assertEquals(3220.0, amplitude(block, 0, left), 2.0)
            assertEquals(3220.0, amplitude(block, 1, right), 2.0)
            assertEquals(0.0, amplitude(block, 0, right), 1.0)
            assertEquals(0.0, amplitude(block, 1, left), 1.0)
            val other = if (key == "beat") 210 else 180
            assertEquals(0.0, amplitude(block, 0, other), 1.0)
            assertTrue(block.all { abs(it.toInt()) <= 3220 })
        }
    }

    @Test fun wakeTonesKeepTheAlarmAudibleOnBothChannelsAndRespectTheSelectedDifference() {
        assertEquals(listOf(0, 20, 40), WakeBeat.entries.map { it.hz })
        for (beat in WakeBeat.entries) {
            val synth = Synthesis(Tone.PULSE, beat)
            val block = ShortArray(rate * 2)
            synth.render(ShortArray(rate * 2))
            synth.render(block)
            for (channel in 0..1) {
                assertTrue(amplitude(block, channel, 880) > 4000.0)
                val intended = 180 + channel * beat.hz
                for (hz in listOf(180, 200, 220)) {
                    val magnitude = amplitude(block, channel, hz)
                    if (beat != WakeBeat.OFF && hz == intended) assertEquals(2400.0, magnitude, 25.0)
                    else assertTrue("$hz Hz at $magnitude", magnitude < 25.0)
                }
            }
            assertTrue(block.all { abs(it.toInt()) < 25000 })
        }
    }

    @Test fun mixingPreservesAnAlarmAcrossWritesAndKeepsTheInitialAttackGentle() {
        val samples = ShortArray(2 * rate)
        Synthesis(Tone.CHIME, WakeBeat.HZ20).render(samples)
        val pieces = Synthesis(Tone.CHIME, WakeBeat.HZ20)
        val actual = ShortArray(samples.size)
        for (i in 0 until 20) {
            val part = ShortArray(2400)
            pieces.render(part)
            part.copyInto(actual, i * part.size)
        }
        assertArrayEquals(samples, actual)
        assertEquals(0, samples[0].toInt())
        assertEquals(0, samples[1].toInt())
        assertTrue(abs(samples[2].toInt()) < 50)
        assertTrue(abs(samples[3].toInt()) < 50)
        assertFalse(samples.indices.step(2).all { samples[it] == samples[it + 1] })
    }

    @Test fun wakeTonesAreOptionalAndApplyOnlyToBuiltInSounds() {
        assertEquals(WakeBeat.OFF, json.decodeFromString<Alarm>("{}").options.beat)
        val base = Alarm(options = WakeOptions(beat = WakeBeat.HZ40, backupAfterMin = 2), checkMin = 3)
        val uri = "content://test/music"
        for (tone in Tone.entries) {
            val file = if (tone == Tone.LOCAL) uri else ""
            val chosen = base.withSound(tone, file).checked()
            assertEquals(file, chosen.audioUri)
            assertEquals(tone, chosen.tone)
            if (tone in listOf(Tone.LOCAL, Tone.SYSTEM, Tone.SILENT)) {
                assertEquals(WakeBeat.OFF, chosen.options.beat)
                assertEquals(tone.label, chosen.soundLabel)
                assertThrows(IllegalArgumentException::class.java) { base.copy(tone = tone, audioUri = file).checked() }
                val block = ShortArray(2400)
                Synthesis(tone, WakeBeat.HZ40).render(block)
                val ordinary = ShortArray(2400)
                Synthesis(tone).render(ordinary)
                assertArrayEquals(ordinary, block)
            } else {
                assertEquals(WakeBeat.HZ40, chosen.options.beat)
                assertEquals("${tone.label} · 40 Hz", chosen.soundLabel)
            }
        }
        assertTrue(base.copy(vibrate = false).withSound(Tone.SILENT).checked().vibrate)
        assertEquals(WakeBeat.OFF, base.withSound(Tone.SYSTEM).withSound(Tone.BIRDS).options.beat)
        assertEquals("", base.withSound(Tone.LOCAL, uri).withSound(Tone.TIDE).audioUri)
    }

    @Test fun napsGoalsAndFollowUpsRetainTheChoiceWhileBackupPulseStaysPlain() {
        val alarm = Alarm(tone = Tone.SHUFFLE, options = WakeOptions(beat = WakeBeat.HZ20, backupAfterMin = 1), checkMin = 3)
        val prefs = Preferences(alarmDefaults = alarm).checked()
        val snooze = requireNotNull(alarm.followUp(at, true))
        val check = requireNotNull(alarm.followUp(at, false))
        val nap = NapSettings(useDefaults = true).toAlarm(at, prefs)
        val goal = prefs.goalAlarm().toAlarm(at, prefs)
        for (copy in listOf(prefs.newAlarm(), snooze, check, nap, goal)) {
            val restored = json.decodeFromString<Alarm>(json.encodeToString(copy)).checked()
            assertEquals(WakeBeat.HZ20, restored.options.beat)
            assertTrue(Ring(Due(restored, at), at).playbackTone().supportsBeat)
            val backup = requireNotNull(restored.backup(at)).checked()
            assertEquals(WakeBeat.OFF, backup.options.beat)
            assertEquals(Tone.PULSE, backup.tone)
            assertEquals("Pulse", backup.soundLabel)
            assertEquals(100, backup.volume)
        }
        assertEquals(WakeBeat.OFF, NapSettings().toAlarm(at, prefs).options.beat)
    }
}
