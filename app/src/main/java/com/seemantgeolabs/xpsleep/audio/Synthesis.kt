package com.seemantgeolabs.xpsleep.audio

import com.seemantgeolabs.xpsleep.core.SOUNDS
import com.seemantgeolabs.xpsleep.core.Tone
import kotlin.math.*
import kotlin.random.Random

/** Procedural stereo audio. A continuous sample counter avoids seams between writes. */
class Synthesis(private val alarm: Tone? = null) {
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
    private val random = Random.Default
    private var gains = DoubleArray(SOUNDS.size)
    @Volatile private var target = DoubleArray(SOUNDS.size)

    fun mix(values: Map<String, Int>) {
        val next = SOUNDS.keys.map { (values[it] ?: 0).coerceIn(0, 100) / 100.0 }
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

    fun render(stereo: ShortArray) {
        val desired = target
        val speed = 1.0 / (stereo.size / 2)
        val delta = DoubleArray(gains.size) { (desired[it] - gains[it]) * speed }
        for (i in stereo.indices step 2) {
            val time = frames++.toDouble() / RATE
            val white = random.nextDouble() * 2 - 1
            brown = (brown * 0.996 + 0.065 * white).coerceIn(-1.3, 1.3)
            if (alarm != null) {
                val v = (ring(time, white) * 30_000).toInt().coerceIn(-32767, 32767).toShort()
                stereo[i] = v
                stereo[i + 1] = v
                continue
            }
            for (j in gains.indices) gains[j] += delta[j]
            pink1 = 0.99886 * pink1 + white * 0.0555179
            pink2 = 0.965 * pink2 + white * 0.153852
            pink3 = 0.57 * pink3 + white * 0.490271
            val pink = (pink1 + pink2 + pink3 + white * 0.55) * 0.37
            var mix = gains[5] * brown + gains[6] * pink + gains[7] * white * 0.48
            if (gains[0] > 0) mix += gains[0] * rain(time, pink, white)
            if (gains[1] > 0) {
                val tide = 0.53 + 0.3 * sine(time / 8.1) + 0.14 * sine(time / 4.07)
                mix += gains[1] * (brown * 0.8 + pink * 0.47 + white * 0.06) * tide
            }
            if (gains[2] > 0) {
                if (random.nextInt(1500) == 0) ember = random.nextDouble() * 0.95
                ember *= 0.986
                mix += gains[2] * (brown * 0.52 + pink * 0.17 + white * ember)
            }
            if (gains[3] > 0) {
                val chirp = max(0.0, sine(time * 17)) * max(0.0, sine(time / 1.37))
                mix += gains[3] * (0.28 * chirp * sine(time * 3790) + 0.20 * brown + 0.12 * pink)
            }
            if (gains[4] > 0) mix += gains[4] * (0.38 * brown + 0.19 * pink + 0.12 * sine(82 * time) + 0.06 * sine(164 * time))
            if (gains[8] > 0) mix += gains[8] * bell(time, 3.7, 1.0) * 0.65
            val beat = gains[9] * 0.28
            stereo[i] = ((mix + beat * sine(180 * time)) * 23_000).toInt().coerceIn(-32767, 32767).toShort()
            stereo[i + 1] = ((mix + beat * sine(184 * time)) * 23_000).toInt().coerceIn(-32767, 32767).toShort()
        }
        gains = desired.copyOf()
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
