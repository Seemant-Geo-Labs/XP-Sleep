package com.seemantgeolabs.xpsleep.audio

import android.content.Context
import com.seemantgeolabs.xpsleep.core.*
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** A model borrows one PCM window for the duration of the call. */
internal interface SoundModel : Closeable {
    fun classify(pcm: ShortArray, settings: SoundSettings = SoundSettings()): Pair<EventType, Int>?
}

/** YAMNet's fixed, 975 ms, mono 16 kHz input. No network or remote inference. */
internal class SoundClassifier(context: Context) : SoundModel {
    companion object {
        const val SIZE = 15_600
        private val zeros = ByteArray(SIZE * 4)
    }
    private val model = context.assets.open("yamnet.tflite").use { stream ->
        val bytes = stream.readBytes()
        ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
    }
    private val interpreter = Interpreter(model, Interpreter.Options().setNumThreads(1))
    private val input = ByteBuffer.allocateDirect(SIZE * 4).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(521 * 4).order(ByteOrder.nativeOrder())

    init {
        try {
            check(interpreter.getInputTensor(0).numElements() == SIZE)
            check(interpreter.getOutputTensor(0).numElements() == 521)
        } catch (failure: Exception) {
            interpreter.close()
            throw failure
        }
    }

    override fun classify(pcm: ShortArray, settings: SoundSettings): Pair<EventType, Int>? {
        require(pcm.size == SIZE)
        try {
            for (s in pcm) input.putFloat(s / 32768f)
            input.rewind()
            interpreter.run(input, output)
            return settings.recognize { index -> output.getFloat(index * 4) }
        } finally {
            input.erase()
            output.erase()
        }
    }

    private fun ByteBuffer.erase() {
        clear()
        put(zeros, 0, capacity())
        rewind()
    }

    override fun close() = interpreter.close()
}

/** Low-pass before decimation so the sonar carrier cannot alias into the analysis band. */
class Downsample {
    private val taps = DoubleArray(49) { i ->
        val x = i - 24
        val f = 6900.0 / Sonar.RATE
        val sinc = if (x == 0) 2 * f else sin(2 * PI * f * x) / (PI * x)
        sinc * (0.54 - 0.46 * cos(2 * PI * i / 48))
    }
    private val tail = ShortArray(48)

    fun reset() = tail.fill(0)

    fun apply(pcm: ShortArray, result: ShortArray) {
        require(pcm.size == result.size * 3 && pcm.size >= tail.size)
        for (i in result.indices) {
            var filtered = 0.0
            val base = i * 3
            for (j in taps.indices) {
                val pos = base - j
                filtered += taps[j] * if (pos >= 0) pcm[pos] else tail[tail.size + pos]
            }
            result[i] = filtered.roundToInt().coerceIn(-32768, 32767).toShort()
        }
        pcm.copyInto(tail, startIndex = pcm.size - tail.size)
    }
}

/** Retains at most two seconds before a detection and four seconds after it. */
internal class SoundWindow(
    openModel: () -> SoundModel,
    private val record: Boolean,
    private val detection: (Event, ShortArray?) -> Unit,
    private val measurement: (db: Int?, snoring: Boolean?, status: String) -> Unit,
    private val settings: SoundSettings = SoundSettings(),
    private val time: () -> Long = ::now,
) : Closeable {
    private var classifier = if (settings.hasRecognition) runCatching(openModel).getOrNull() else null
    private val analysis = ShortArray(SoundClassifier.SIZE)
    private var offset = 0
    private val before = ShortArray(if (record) 32_000 else 0)
    private var written = 0L
    private var capture: ShortArray? = null
    private var length = 0
    private var pending: Event? = null
    private var closed = false
    private val last = mutableMapOf<EventType, Long>()
    private var floor = -58.0
    private var quietWindows = 0
    private var emptyWindows = 0
    init { if (settings.hasRecognition && classifier == null) measurement(null, null, unavailable) }

    private val unavailable get() = "Sound model unavailable · measuring level only"

    private fun status() = when {
        classifier == null && settings.hasRecognition -> unavailable
        quietWindows >= 3 -> "Too quiet for sound recognition"
        else -> "Listening"
    }

    fun feed(samples: ShortArray) {
        check(!closed)
        try {
            process(samples)
        } catch (failure: Throwable) {
            release()
            throw failure
        }
    }

    private fun process(samples: ShortArray) {
        for (s in samples) {
            if (record) {
                before[(written++ % before.size).toInt()] = s
                val active = capture
                if (active != null) {
                    active[length++] = s
                    if (length == active.size) emit()
                }
            }
            analysis[offset++] = s
            if (offset == analysis.size) {
                offset = 0
                try { analyze() } finally { analysis.fill(0) }
            }
        }
    }

    private fun analyze() {
        val rms = sqrt(analysis.sumOf { it.toDouble() * it } / analysis.size)
        if (rms == 0.0) {
            if (classifier != null) quietWindows++
            if (++emptyWindows == 3) measurement(null, null, "No microphone signal · check microphone access")
            return
        }
        emptyWindows = 0
        val db = (20 * log10(rms / 32768)).roundToInt().coerceIn(-120, 0)
        val audible = db >= -75
        quietWindows = if (!audible && classifier != null) quietWindows + 1 else 0
        val answer = if (audible) recognize() else null
        val snore = if (audible && classifier != null && settings.snoreEnabled) answer?.first == EventType.SNORE else null
        measurement(db, snore, status())
        val burst = settings.burst(db, floor)
        floor = 0.96 * floor + 0.04 * db
        val type = answer?.first ?: if (burst) EventType.NOISE else return
        detect(type, answer?.second, db)
    }

    private fun recognize() = try {
        classifier?.classify(analysis, settings)
    } catch (_: Exception) {
        runCatching { classifier?.close() }
        classifier = null
        null
    }

    private fun detect(type: EventType, confidence: Int?, db: Int) {
        val at = time()
        if (at - (last[type] ?: 0L) < if (type == EventType.SNORE) 15_000 else 30_000) return
        last[type] = at
        val event = Event(at, type, confidence = confidence)
        if (!record || pending != null || db < settings.clipDb) { detection(event, null); return }
        val available = min(written, before.size.toLong()).toInt()
        val clip = ShortArray(available + 64_000)
        for (i in 0 until available) clip[i] = before[((written - available + i) % before.size).toInt()]
        capture = clip
        length = available
        pending = event
    }

    /** A successful callback takes ownership and clears the PCM after its last use. */
    private fun emit() {
        val event = pending ?: return
        val raw = checkNotNull(capture)
        val clip = if (length == raw.size) raw else try { raw.copyOf(length) } finally { raw.fill(0) }
        pending = null
        capture = null
        length = 0
        try {
            detection(event, clip)
        } catch (failure: Throwable) {
            clip.fill(0)
            throw failure
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try { emit() } finally { release() }
    }

    /** Keep the on-device model loaded, but never join audio across a measurement gap. */
    internal fun discard() {
        pending = null
        capture?.fill(0)
        capture = null
        length = 0
        before.fill(0)
        written = 0
        analysis.fill(0)
        offset = 0
        last.clear()
        quietWindows = 0
        emptyWindows = 0
        floor = -58.0
    }

    private fun release() {
        closed = true
        discard()
        classifier?.close()
        classifier = null
    }
}
