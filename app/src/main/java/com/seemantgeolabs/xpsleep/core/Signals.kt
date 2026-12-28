package com.seemantgeolabs.xpsleep.core

import kotlin.math.*

data class HeartReading(
    val bpm: Int?,
    val intervals: List<Int> = emptyList(),
    val oxygen: Int? = null,
    /** Number of usable RR intervals before each gap, including leading and trailing gaps. */
    val breaks: Set<Int> = emptySet(),
)

/** Bluetooth SIG Heart Rate Measurement and PLX Continuous/Spot-check Measurement. */
object BioSignals {
    private fun ByteArray.u8(i: Int) = this[i].toInt() and 255
    private fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)

    private fun intervalStart(data: ByteArray): Int? {
        if (data.size < 2) return null
        val flags = data.u8(0)
        val start = (if (flags and 1 != 0) 3 else 2) + (if (flags and 8 != 0) 2 else 0)
        val extra = data.size - start
        if (flags and 16 == 0) return start.takeIf { extra == 0 }
        return start.takeIf { extra >= 2 && extra % 2 == 0 }
    }

    internal fun noContact(data: ByteArray) = intervalStart(data) != null && data.u8(0) and 6 == 4

    internal fun battery(data: ByteArray) = data.singleOrNull()?.toInt()?.takeIf { it in 0..100 }

    fun heart(data: ByteArray): HeartReading? {
        var index = intervalStart(data) ?: return null
        val flags = data.u8(0)
        if (flags and 6 == 4) return null
        val bpm = if (flags and 1 != 0) data.u16(1) else data.u8(1)
        if (bpm !in Vital.HR.range) return null
        if (index == data.size) return HeartReading(bpm)
        val rr = mutableListOf<Int>()
        val gaps = mutableSetOf<Int>()
        while (index < data.size) {
            val ms = (data.u16(index) * 1000.0 / 1024).roundToInt()
            if (ms in 240..3000) rr += ms else gaps += rr.size
            index += 2
        }
        return HeartReading(bpm, rr, breaks = gaps)
    }

    /** Sign-extend both IEEE 11073 fields. All five special words (0x07FE..0x0802)
     * have exponent zero and fall outside both PLX ranges. A scaled mantissa can be valid. */
    private fun sfloat(bits: Int): Double {
        val mantissa = (bits shl 20) shr 20
        val exp = (bits shl 16) shr 28
        return mantissa * 10.0.pow(exp)
    }

    fun oximeter(data: ByteArray, spotCheck: Boolean = false): HeartReading? {
        if (data.size < 5 || !reliable(data, spotCheck)) return null
        val oxygen = Vital.SPO2.reading(sfloat(data.u16(1)))
        val bpm = Vital.HR.reading(sfloat(data.u16(3)))
        return if (oxygen == null && bpm == null) null else HeartReading(bpm, oxygen = oxygen)
    }

    /** Both PLX layouts put status fields after the optional timestamp or fast/slow pairs. */
    private fun reliable(data: ByteArray, spot: Boolean): Boolean {
        val flags = data.u8(0)
        var cursor = 5
        if (flags and 1 != 0) cursor += if (spot) 7 else 4
        if (!spot && flags and 2 != 0) cursor += 4
        val statusFlag = if (spot) 2 else 4
        if (flags and statusFlag != 0) {
            // Drop early estimates, stored readings, demonstration/test data, calibration and suspect values.
            if (cursor + 2 > data.size || data.u16(cursor) and 0xfe40 != 0) return false
            cursor += 2
        }
        if (flags and (statusFlag shl 1) != 0) {
            // The low 16 bits contain sensor warnings, except bit 0 (display update).
            if (cursor + 3 > data.size || data.u16(cursor) and 0xfffe != 0) return false
            cursor += 3
        }
        if (flags and (statusFlag shl 2) != 0) cursor += 2
        return cursor <= data.size
    }

    fun rmssd(rr: List<Int>): Int? = BeatDifferences().apply { include(rr) }.value
}

data class Echo(val movement: Int?, val snr: Int, val breaths: Int?)

/**
 * Continuous-wave acoustic motion sensing. Mix 40 ms of microphone PCM to
 * complex baseband. Reject frames where the carrier does not stand out from
 * neighboring frequency bins. A static direct speaker path cancels in the
 * frame-to-frame difference; the residual includes moving reflections.
 */
class Sonar(frequency: Int) {
    companion object {
        const val RATE = 48_000
        const val FRAME = 1920
        const val FPS = RATE / FRAME
    }

    private class Bin(hz: Int) {
        private val x = DoubleArray(FRAME) { cos(2 * PI * hz * it / RATE) }
        val y = DoubleArray(FRAME) { sin(2 * PI * hz * it / RATE) }
        var i = 0.0
            private set
        var q = 0.0
            private set
        val magnitude get() = hypot(i, q)
        fun read(pcm: ShortArray) {
            var a = 0.0
            var b = 0.0
            for (k in 0 until FRAME) {
                a += pcm[k] * x[k]
                b += pcm[k] * y[k]
            }
            i = 2 * a / FRAME
            q = 2 * b / FRAME
        }
    }

    private val carrier = Bin(frequency)
    private val lower = Bin(frequency - 250)
    private val upper = Bin(frequency + 250)
    private val envelope = DoubleArray(30 * FPS)
    private var frames = 0
    private var smooth = 0.0
    private var breath: Int? = null
    private var lastFrame: Long? = null
    private var prevI = 0.0
    private var prevQ = 0.0

    fun probe(): ShortArray = ShortArray(FRAME) { (carrier.y[it] * 3276).roundToInt().toShort() }

    fun process(pcm: ShortArray, elapsed: Long? = null): Echo {
        require(pcm.size >= FRAME)
        val before = lastFrame
        if (before != null && elapsed != null && elapsed - before !in 0 until 1000L) reset()
        lastFrame = elapsed
        carrier.read(pcm)
        lower.read(pcm)
        upper.read(pcm)
        val amp = carrier.magnitude
        val noise = max(1.0, (lower.magnitude + upper.magnitude) / 2)
        val snr = (20 * log10(max(1.0, amp) / noise)).roundToInt()
        if (snr < 12 || amp < 8.0 || amp > 31000) {
            reset()
            return Echo(null, snr, null)
        }
        val change = hypot(carrier.i - prevI, carrier.q - prevQ)
        prevI = carrier.i
        prevQ = carrier.q
        val motion = ((change - 2.2 * noise).coerceAtLeast(0.0) / amp * 1100).coerceAtMost(100.0)
        smooth = if (frames == 0) 0.0 else smooth * 0.82 + motion * 0.18
        envelope[frames % envelope.size] = amp
        frames++
        if (frames >= envelope.size && frames % (5 * FPS) == 0) {
            val series = DoubleArray(envelope.size) { envelope[(it + frames) % envelope.size] }
            breath = respiration(series, FPS)
        }
        return Echo(smooth.roundToInt(), snr, breath)
    }

    internal fun reset() {
        frames = 0
        breath = null
        lastFrame = null
    }
}

/** Require several coherent cycles and reject weak or irregular envelopes. */
fun respiration(samples: DoubleArray, hz: Int): Int? {
    if (hz < 2 || samples.size / hz < 20 || samples.any { !it.isFinite() }) return null
    val prefix = DoubleArray(samples.size + 1)
    for (i in samples.indices) prefix[i + 1] = prefix[i] + samples[i]
    fun mean(i: Int, radius: Int): Double {
        val lo = max(0, i - radius)
        val hi = min(samples.size, i + radius + 1)
        return (prefix[hi] - prefix[lo]) / (hi - lo)
    }
    val signal = DoubleArray(samples.size) { mean(it, hz / 4) - mean(it, hz * 3) }
    val rms = sqrt(signal.sumOf { it * it } / signal.size)
    if (!rms.isFinite() || rms < max(0.35, samples.average().absoluteValue * 0.0005)) return null
    val lag = cycleLength(signal, hz) ?: return null
    if (!sustained(signal, lag, rms)) return null
    return (60.0 * hz / lag).roundToInt()
}

/** Check even the shortest delays. A fast vibration can also repeat at a much longer lag. */
private fun cycleLength(signal: DoubleArray, hz: Int): Int? {
    val corr = DoubleArray(hz * 10 + 2) { correlation(signal, it) }
    val peak = (2 * hz..10 * hz).maxOf { corr[it] }
    if (peak < 0.65) return null
    val minimum = max(0.65, peak * 0.90)
    val lag = (1..10 * hz).firstOrNull {
        corr[it] >= minimum && corr[it] > corr[it - 1] && corr[it] >= corr[it + 1]
    } ?: return null
    return lag.takeIf { it >= 2 * hz }
}

/**
 * Normalized correlation can be high when only a brief burst repeats. Project each sliding
 * third of the recording onto the candidate frequency. Require a contribution throughout.
 */
private fun sustained(signal: DoubleArray, lag: Int, rms: Double): Boolean {
    val width = signal.size / 3
    val minimum = width * rms * 0.25
    val x = DoubleArray(lag) { cos(2 * PI * it / lag) }
    val y = DoubleArray(lag) { sin(2 * PI * it / lag) }
    var real = 0.0
    var imaginary = 0.0
    for (i in signal.indices) {
        real += signal[i] * x[i % lag]
        imaginary += signal[i] * y[i % lag]
        val out = i - width
        if (out >= 0) {
            real -= signal[out] * x[out % lag]
            imaginary -= signal[out] * y[out % lag]
        }
        if (i + 1 >= width && hypot(real, imaginary) < minimum) return false
    }
    return true
}

private fun correlation(signal: DoubleArray, lag: Int): Double {
    var xy = 0.0
    var xx = 0.0
    var yy = 0.0
    for (i in lag until signal.size) {
        val a = signal[i]
        val b = signal[i - lag]
        xy += a * b
        xx += a * a
        yy += b * b
    }
    return xy / sqrt(xx * yy).coerceAtLeast(1e-8)
}
