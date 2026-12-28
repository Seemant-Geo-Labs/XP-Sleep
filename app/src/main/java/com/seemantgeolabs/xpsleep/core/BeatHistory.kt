package com.seemantgeolabs.xpsleep.core

import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Pool the squared differences before rounding. Two isolated pairs cannot form a three-beat run. */
internal class BeatDifferences {
    private var squares = 0.0
    private var pairs = 0L
    val value: Int? get() = if (pairs == 0L) null else sqrt(squares / pairs).roundToInt()

    fun include(rr: List<Int>) {
        if (rr.size < 3) return
        for (i in 1 until rr.size) {
            val change = rr[i].toDouble() - rr[i - 1]
            squares += change * change
        }
        pairs += rr.size - 1
    }
}

/** Live HRV uses the current continuous run. A journal sample also includes completed runs. */
internal class BeatHistory {
    private val current = ArrayDeque<Int>()
    private var completed = BeatDifferences()
    private var last = 0L
    private var fresh = false

    fun add(reading: HeartReading, at: Long) {
        if (reading.intervals.isEmpty() && reading.breaks.isEmpty()) return
        if (at - last !in 0 until 5000L) interrupt()
        last = at
        for ((index, value) in reading.intervals.withIndex()) {
            if (index in reading.breaks) interrupt()
            if (current.size == 100) current.removeFirst()
            current.addLast(value)
            fresh = true
        }
        if (reading.intervals.size in reading.breaks) interrupt()
    }

    fun interrupt() {
        if (fresh) completed.include(current)
        fresh = false
        current.clear()
    }

    fun live(at: Long): Int? = if (at - last in 0 until 5000L) BioSignals.rmssd(current) else null

    /** The one-second setup check needs continuity across samples but must not repeat an old reading. */
    fun take(rolling: Boolean): Int? {
        if (fresh) completed.include(current)
        val result = completed.value
        completed = BeatDifferences()
        fresh = false
        if (!rolling) current.clear()
        return result
    }
}
