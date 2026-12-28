package com.seemantgeolabs.xpsleep.core

import com.seemantgeolabs.xpsleep.audio.Synthesis
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class AlarmPlaybackTest {
    private val options = WakeOptions(ringMin = 1, soundDelaySec = 120)
    private val short = Alarm(options = options, volume = 75, fadeSec = 300)

    @Test fun oldSettingsRetainTheDoubleVibrationAndThirtyMinuteRing() {
        assertFalse(Alarm().sunrise)
        val quiet = Alarm(vibrate = false)
        assertFalse(quiet.withSound(Tone.FLUTE).vibrate)
        assertTrue(quiet.withSound(Tone.SILENT).vibrate)
        val original = json.decodeFromString<WakeOptions>("{}")
        assertEquals(VibrationPattern.DOUBLE, original.vibration)
        assertEquals(30, original.ringMin)
        assertEquals(30 * MINUTE, Alarm(options = original).ringDuration)
        assertArrayEquals(longArrayOf(0, 500, 550, 500, 1300), original.vibration.waveform())
        val custom = short.copy(options = options.copy(vibration = VibrationPattern.HEARTBEAT))
        assertEquals(custom, json.decodeFromString<Alarm>(json.encodeToString(custom)).checked())
        for (time in 1..30) assertEquals(time * MINUTE, Alarm(options = WakeOptions(ringMin = time)).checked().ringDuration)
        for (time in listOf(-1, 0, 31)) assertThrows(IllegalArgumentException::class.java) {
            Alarm(options = WakeOptions(ringMin = time)).checked()
        }
    }

    @Test fun patternsHaveAPauseAtTheEndAndDoNotShareMutableState() {
        val patterns = VibrationPattern.entries
        assertEquals(5, patterns.size)
        assertEquals(patterns.size, patterns.map { it.waveform().toList() }.toSet().size)
        for (pattern in patterns) {
            val sequence = pattern.waveform()
            assertEquals(0L, sequence.first())
            assertEquals(1, sequence.size % 2)
            assertTrue(sequence.drop(1).all { it in 100..2500 })
            assertTrue(sequence.sum() in 1000..4000)
            sequence[1] = -1
            assertTrue(pattern.waveform()[1] > 0L)
        }
    }

    @Test fun aShortRingStillHasTenSecondsOfSoundAndFiveSecondsAtTheChosenGain() {
        assertEquals(50_000L, short.delaySound)
        assertEquals(0L, short.delayVibration)
        assertEquals(5000L, short.fadeMillis)
        assertEquals(0f, short.gainAt(49_999), 0f)
        assertEquals(0.03f, short.gainAt(50_000), 0.00001f)
        assertEquals(0.375f, short.gainAt(52_500), 0f)
        assertEquals(0.75f, short.gainAt(55_000), 0f)
        assertEquals(0.75f, short.gainAt(59_999), 0f)
        val soundFirst = short.copy(options = options.copy(soundDelaySec = 0, vibrationDelaySec = 300))
        assertEquals(50_000L, soundFirst.delayVibration)
        assertEquals(55_000L, soundFirst.fadeMillis)
        assertEquals(0.375f, soundFirst.gainAt(27_500), 0f)
        assertEquals(0L, soundFirst.copy(vibrate = false).delayVibration)
        val silent = short.copy(tone = Tone.SILENT)
        assertEquals(0L, silent.delaySound)
        assertEquals(0f, silent.gainAt(55_000), 0f)
    }

    @Test fun normalFadesAndBackupTimingRespectTheSelectedOptions() {
        val regular = short.copy(options = options.copy(ringMin = 10))
        assertEquals(120_000L, regular.delaySound)
        assertEquals(300_000L, regular.fadeMillis)
        assertEquals(0.375f, regular.gainAt(270_000), 0f)
        assertEquals(0.75f, regular.copy(fadeSec = 0).gainAt(120_000), 0f)
        val early = regular.copy(options = regular.options.copy(backupAfterMin = 1, backupLengthMin = 3))
        assertEquals(MINUTE, early.ringDuration)
        val backup = requireNotNull(early.backup(1000L))
        assertEquals(3 * MINUTE, backup.ringDuration)
        assertEquals(1f, backup.gainAt(0L), 0f)
        assertEquals(0L, backup.delaySound)
        assertEquals(0L, backup.delayVibration)
    }

    @Test fun longFadesStartWhenAudioStartsAndNeverDelayTheBackup() {
        val long = Alarm(fadeSec = 24 * 60, volume = 50, options = WakeOptions(soundDelaySec = 4 * 60))
        assertEquals(long, json.decodeFromString<Alarm>(json.encodeToString(long)).checked())
        assertEquals(4 * MINUTE, long.delaySound)
        assertEquals(24 * MINUTE, long.fadeMillis)
        assertEquals(0f, long.gainAt(4 * MINUTE - 1), 0f)
        assertEquals(0.02f, long.gainAt(4 * MINUTE), 0f)
        assertEquals(0.25f, long.gainAt(16 * MINUTE), 0f)
        assertEquals(0.50f, long.gainAt(28 * MINUTE), 0f)
        val short = long.copy(options = long.options.copy(backupAfterMin = 3)).checked()
        assertEquals(170_000L, short.delaySound)
        assertEquals(5000L, short.fadeMillis)
        assertEquals(0.50f, short.gainAt(175_000), 0f)
        val backup = requireNotNull(short.backup(short.ringDuration))
        assertEquals(3 * MINUTE, backup.fixed)
        assertEquals(0L, backup.fadeMillis)
        assertEquals(1f, backup.gainAt(0), 0f)
    }

    @Test fun everyPermittedRingLengthKeepsBothSignalsAndAFullVolumeFinish() {
        for (minutes in 1..30) for (delay in listOf(0, 10, 30, 60, 120, 301, 600, 1440)) {
            val options = WakeOptions(ringMin = minutes, soundDelaySec = delay)
            val bell = Alarm(fadeSec = 1440, options = options).checked()
            val vibration = bell.copy(options = options.copy(soundDelaySec = 0, vibrationDelaySec = delay)).checked()
            val expected = minOf(delay * 1000L, minutes * MINUTE - 10_000)
            assertEquals(expected, bell.delaySound)
            assertEquals(expected, vibration.delayVibration)
            assertEquals(0L, bell.delayVibration)
            assertEquals(0L, vibration.delaySound)
            for (test in listOf(bell, vibration)) {
                assertEquals(minOf(24 * MINUTE, test.ringDuration - test.delaySound - 5000), test.fadeMillis)
                assertEquals(0.8f, test.gainAt(test.ringDuration - 5000), 0f)
                assertTrue(test.gainAt(test.delaySound + test.fadeMillis - 1) < 0.8f)
            }
        }
    }

    @Test fun onlyTimingThatActuallyChangesIsFlaggedForReview() {
        val normal = short.copy(fadeSec = 5, options = options.copy(soundDelaySec = 50))
        assertFalse(normal.shortenedPlayback)
        assertTrue(normal.copy(fadeSec = 6).shortenedPlayback)
        assertTrue(normal.copy(options = options.copy(soundDelaySec = 51)).shortenedPlayback)
        val sound = normal.copy(fadeSec = 55, options = options.copy(soundDelaySec = 0, vibrationDelaySec = 50))
        assertFalse(sound.shortenedPlayback)
        assertTrue(sound.copy(fadeSec = 56).shortenedPlayback)
        val late = sound.copy(options = sound.options.copy(vibrationDelaySec = 51))
        assertTrue(late.shortenedPlayback)
        assertFalse(late.copy(vibrate = false).shortenedPlayback)
        assertFalse(short.copy(tone = Tone.SILENT).shortenedPlayback)
        assertFalse(Alarm(fadeSec = 600, options = WakeOptions(soundDelaySec = 300)).checked().shortenedPlayback)
    }

    @Test fun shuffleIsStableAcrossRecoveryAndAlwaysResolvesToABuiltInSound() {
        val due = Due(short.copy(tone = Tone.SHUFFLE), 5000)
        val choices = (0..150).map { id ->
            val ring = Ring(due, 5000, occurrence = "alarm$id")
            val restored = json.decodeFromString<Ring>(json.encodeToString(ring))
            assertEquals(ring.playbackTone(), restored.copy(started = 6000L).playbackTone())
            ring.playbackTone()
        }.toSet()
        assertEquals(setOf(Tone.CHIME, Tone.BIRDS, Tone.TIDE, Tone.PULSE, Tone.HARP, Tone.FLUTE), choices)
        for (tone in Tone.entries - Tone.SHUFFLE) {
            assertEquals(tone, Ring(Due(short.copy(tone = tone), 5000), 5000).playbackTone())
        }
    }

    @Test fun generatedAudioIsStereoBoundedAndAudibleWithSilenceOnlyByChoice() {
        val fingerprints = mutableSetOf<Int>()
        for (tone in Tone.entries - Tone.SHUFFLE) {
            val signal = ShortArray(2 * Synthesis.RATE * 3)
            Synthesis(tone).render(signal)
            for (index in signal.indices step 2) assertEquals(signal[index], signal[index + 1])
            val peak = signal.maxOf { abs(it.toInt()) }
            if (tone == Tone.SILENT) assertEquals(0, peak)
            else assertTrue("$tone peak $peak", peak in 4000..32767)
            if (tone !in setOf(Tone.SYSTEM, Tone.LOCAL)) assertTrue(fingerprints.add(signal.contentHashCode()))
        }
    }

    @Test fun eachWindDownLayerCanStartAloneAndFadeToSilenceBetweenWrites() {
        for (sound in SOUNDS.keys) {
            val synth = Synthesis()
            val block = ShortArray(Synthesis.RATE * 2)
            synth.render(block)
            assertTrue(block.all { it == 0.toShort() })
            synth.mix(mapOf(sound to 100))
            synth.render(block)
            assertTrue(sound, block.any { abs(it.toInt()) > 200 })
            if (sound == "beat") assertTrue((block.indices step 2).any { block[it] != block[it + 1] })
            synth.mix(emptyMap())
            synth.render(block)
            synth.render(block)
            assertTrue(sound, block.all { it == 0.toShort() })
        }
    }
}
