package com.seemantgeolabs.xpsleep.audio

import com.seemantgeolabs.xpsleep.core.SoundLayer
import com.seemantgeolabs.xpsleep.core.SoundLayer.*
import com.seemantgeolabs.xpsleep.core.Tone
import com.seemantgeolabs.xpsleep.core.WakeBeat
import com.seemantgeolabs.xpsleep.core.supportsBeat
import kotlin.math.*
import kotlin.random.Random

/** Procedural stereo audio. A continuous sample counter avoids seams between writes. */
class Synthesis(
    private val alarm: Tone? = null, beat: WakeBeat = WakeBeat.OFF,
    private val random: Random = Random.Default,
) {
    companion object {
        const val RATE = 24_000
        private val wave = DoubleArray(8192) { sin(2 * PI * it / 8192) }
        private fun sine(cycles: Double) = wave[((cycles * 8192).toLong() and 8191).toInt()]
    }

    private var frames = 0L
    private var brown = 0.0
    private var pink1 = 0.0
    private var pink2 = 0.0
    private var pink3 = 0.0
    private var drop = 0.0
    private var dropHz = 0.0
    private var ember = 0.0
    private val notes = doubleArrayOf(392.0, 493.883, 587.33, 783.99, 659.255, 493.883, 440.0, 587.33)
    private val wakeHz = if (alarm?.supportsBeat == true) beat.hz else 0
    private val gains = DoubleArray(SoundLayer.entries.size)
    private val delta = DoubleArray(gains.size)
    @Volatile private var target = DoubleArray(SoundLayer.entries.size)
    private operator fun DoubleArray.get(layer: SoundLayer) = this[layer.ordinal]

    fun mix(values: Map<String, Int>) {
        val next = SoundLayer.entries.map { (values[it.key] ?: 0).coerceIn(0, 100) / 100.0 }
        val normal = max(1.0, sqrt(next.sumOf { it * it }) * 0.9)
        target = next.map { it / normal }.toDoubleArray()
    }

    private fun bell(t: Double, period: Double, pitch: Double): Double {
        val time = t % period
        val f = notes[(t / period).toInt() % notes.size] * pitch
        val envelope = min(1.0, time * 50) * exp(-4.4 * time / period)
        return envelope * (0.8 * sine(time * f) + 0.16 * sine(time * f * 2.003) + 0.04 * sine(time * f * 3.99))
    }

    private fun harp(t: Double): Double {
        val beat = (t / 0.43).toInt()
        var chord = 0.0
        for (offset in 0..min(beat, 4)) {
            val step = beat - offset
            val time = t - step * 0.43
            val pitch = notes[step % notes.size] * 0.75
            val attack = min(1.0, time * 160)
            val note = sine(time * pitch) + 0.35 * sine(time * pitch * 2.001) + 0.1 * sine(time * pitch * 3.007)
            chord += attack * exp(-3.6 * time) * note
        }
        return chord * 0.47
    }

    private fun flute(t: Double): Double {
        val time = t % 0.88
        val pitch = notes[(t / 0.88).toInt() % notes.size]
        val phase = time * pitch + 0.09 * sine(time * 4.8)
        val breath = (min(time, 0.84 - time) * 7.5).coerceIn(0.0, 1.0)
        return breath * (0.57 * sine(phase) + 0.12 * sine(phase * 2) + 0.045 * sine(phase * 3))
    }

    private fun ring(t: Double, white: Double): Double = when (alarm) {
        Tone.BIRDS -> {
            val phrase = t % 2.7
            val time = phrase % 0.38
            val sweep = 1250.0 + 250 * sine(phrase / 2.7)
            if (phrase < 1.1) sine(time * (sweep + 600 * time) + 0.35 * sine(21 * time)) *
                sine(time / 0.76).pow(2) * 0.5 else bell(t, 2.7, 1.0) * 0.35
        }
        Tone.TIDE -> (brown * 0.45 + white * 0.08) * (0.68 + 0.30 * sine(t / 6.3)) + bell(t, 1.6, 1.5) * 0.6
        Tone.HARP -> harp(t)
        Tone.FLUTE -> flute(t)
        Tone.PULSE -> {
            val sec = t % 0.46
            if (sec < 0.26 && t % 2.76 < 1.84) sine(880.0 * t) * min(1.0, min(sec, 0.26 - sec) * 80) * 0.75 else 0.0
        }
        Tone.SILENT -> 0.0
        else -> 0.76 * bell(t, 0.95, 1.0) + 0.24 * bell(t, 1.9, 1.5)
    }

    private fun pcm(value: Double) = value.toInt().coerceIn(-32767, 32767).toShort()

    private fun alarmFrame(out: ShortArray, index: Int, time: Double, white: Double) {
        val main = ring(time, white) * 30_000
        if (wakeHz == 0) {
            out[index] = pcm(main)
            out[index + 1] = out[index]
            return
        }
        // Both channels retain the full alarm. The optional stereo layer starts over 40 ms.
        val level = min(time * 25, 1.0) * 2400
        out[index] = pcm(main + level * sine(time * 180))
        out[index + 1] = pcm(main + level * sine(time * (180 + wakeHz)))
    }

    fun render(stereo: ShortArray) {
        require(stereo.isNotEmpty() && stereo.size % 2 == 0)
        if (alarm != null) {
            for (i in stereo.indices step 2) {
                val time = frames++.toDouble() / RATE
                alarmFrame(stereo, i, time, if (alarm == Tone.TIDE) noise() else 0.0)
            }
            return
        }
        val desired = target
        val speed = 1.0 / (stereo.size / 2)
        for (j in gains.indices) delta[j] = (desired[j] - gains[j]) * speed
        for (i in stereo.indices step 2) {
            val time = frames++.toDouble() / RATE
            for (j in gains.indices) gains[j] += delta[j]
            val mix = ambience(time, noise())
            val four = gains[BEAT4] * 0.28
            val two = gains[BEAT2] * 0.28
            stereo[i] = pcm((mix + four * sine(180 * time) + two * sine(210 * time)) * 23_000)
            stereo[i + 1] = pcm((mix + four * sine(184 * time) + two * sine(212 * time)) * 23_000)
        }
        desired.copyInto(gains)
    }

    private fun noise(): Double {
        val white = random.nextDouble() * 2 - 1
        brown = (brown * 0.996 + 0.065 * white).coerceIn(-1.3, 1.3)
        return white
    }

    private fun ambience(time: Double, white: Double): Double {
        pink1 = 0.99886 * pink1 + white * 0.0555179
        pink2 = 0.965 * pink2 + white * 0.153852
        pink3 = 0.57 * pink3 + white * 0.490271
        val pink = (pink1 + pink2 + pink3 + white * 0.55) * 0.37
        var mix = gains[BROWN] * brown + gains[PINK] * pink + gains[WHITE] * white * 0.48
        if (gains[RAIN] > 0) mix += gains[RAIN] * rain(time, pink, white)
        if (gains[SURF] > 0) {
            val tide = 0.53 + 0.3 * sine(time / 8.1) + 0.14 * sine(time / 4.07)
            mix += gains[SURF] * (brown * 0.8 + pink * 0.47 + white * 0.06) * tide
        }
        if (gains[FIRE] > 0) {
            if (random.nextInt(1500) == 0) ember = random.nextDouble() * 0.95
            ember *= 0.986
            mix += gains[FIRE] * (brown * 0.52 + pink * 0.17 + white * ember)
        }
        if (gains[FOREST] > 0) {
            val chirp = max(0.0, sine(time * 17)) * max(0.0, sine(time / 1.37))
            mix += gains[FOREST] * (0.28 * chirp * sine(time * 3790) + 0.20 * brown + 0.12 * pink)
        }
        if (gains[FAN] > 0) mix += gains[FAN] * (0.38 * brown + 0.19 * pink + 0.12 * sine(82 * time) + 0.06 * sine(164 * time))
        if (gains[CHIMES] > 0) mix += gains[CHIMES] * bell(time, 3.7, 1.0) * 0.65
        return mix
    }

    private fun rain(time: Double, pink: Double, white: Double): Double {
        if (random.nextInt(4100) == 0) {
            drop = 0.2 + random.nextDouble() * 0.22
            dropHz = 520 + random.nextDouble() * 920
        }
        drop *= 0.996
        return pink * 0.5 + white * 0.23 + sine(dropHz * time) * drop
    }
}
