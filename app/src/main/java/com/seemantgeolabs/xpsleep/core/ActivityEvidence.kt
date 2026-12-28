package com.seemantgeolabs.xpsleep.core

/** Estimate coverage from the time between readings, capping what a single arrival can cover. */
private class ReadingSpan(private val firstMs: Long, private val maxGapMs: Long) {
    private var last = 0L
    private var covered = 0L
    private var interrupted = false

    fun interrupt() { interrupted = true }

    fun add(at: Long) {
        if (covered == 0L) covered = firstMs
        else if (at <= last) return
        else covered += minOf(at - last, if (interrupted) firstMs else maxGapMs)
        interrupted = false
        last = at
    }

    fun sparse(seconds: Int): Boolean {
        val partial = covered > 0 && covered < seconds * 500L
        covered = 0
        return partial
    }
}

/**
 * Only mark channels that delivered some data. A missing channel already has a null reading.
 * These thresholds limit inference from short bursts; they do not establish sleep or sensor accuracy.
 */
class ActivityEvidence {
    private val accelerometer = ReadingSpan(50, 250)
    private val heart = ReadingSpan(1000, 5000)
    private var frames = 0
    private var accepted = 0

    fun motion(elapsed: Long) = accelerometer.add(elapsed)
    fun pulse(elapsed: Long) = heart.add(elapsed)
    fun pulseLost() = heart.interrupt()

    fun echo(clear: Boolean) {
        frames++
        if (clear) accepted++
    }

    fun take(seconds: Int): Set<SignalMetric> = buildSet {
        require(seconds in 1..60)
        if (accelerometer.sparse(seconds)) add(SignalMetric.MOVE)
        if (heart.sparse(seconds)) add(SignalMetric.HEART)
        if (accepted > 0 && accepted * 5L < maxOf(frames, seconds * Sonar.FPS) * 4L) add(SignalMetric.SONAR)
        frames = 0
        accepted = 0
    }
}

internal val activityMetrics = setOf(SignalMetric.MOVE, SignalMetric.SONAR, SignalMetric.HEART)
