package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

@Serializable
enum class SignalMetric(val label: String, val unit: String, val read: (Sample) -> Number?) {
    MOVE("Motion", " / 100", { it.movement }),
    SONAR("Sonar", " / 100", { it.echo }),
    HEART("Pulse", " bpm", { it.bpm }),
    VARIABILITY("HRV", " ms", { it.rmssd }),
    OXYGEN("Oxygen", "%", { it.oxygen }),
    BREATH("Breaths", " / min", { it.breaths }),
    SOUND("Sound", " dBFS", { it.db }),
    LIGHT("Light", " lx", { it.lux }),
    SNORE("Snoring", " s", { if (it.snoreMeasured) it.snoreSec else null }),
    IMPORT_MOTION("Imported motion", "", { it.importedMotion }),
    IMPORT_NOISE("Imported noise", "", { it.importedNoise }),
}

/** Remember what the owner selected, without storing a sensor name or address in the journal. */
fun Preferences.requestedSignals() = buildSet {
    if (timerOnly) return@buildSet
    if (motion) add(SignalMetric.MOVE)
    if (light) add(SignalMetric.LIGHT)
    if (sonar) {
        add(SignalMetric.SONAR)
        add(SignalMetric.BREATH)
    }
    if (noise) {
        add(SignalMetric.SOUND)
        if (soundDetection.snoreEnabled) add(SignalMetric.SNORE)
    }
    if (bleAddress.isNotEmpty()) {
        add(SignalMetric.HEART)
        add(SignalMetric.VARIABILITY)
    }
    if (bluetoothSelected) add(SignalMetric.OXYGEN)
}

/** One reading in an interval is evidence for that interval, not for the entire night. */
class SensorReport(session: Session) {
    val timeline = SensorTimeline(session)
    val samples = session.samples.filterNot { it.phase == Phase.PAUSED }
    val measured = SignalMetric.entries.filter { metric -> samples.any { metric.read(it) != null } }
    val absent = session.requested - measured.toSet()
    val gapSec = (session.night.totalSec - session.samples.sumOf { it.seconds }).coerceAtLeast(0)

    fun indexAt(at: Long) = samples.readingAt(at)

    fun trace(metric: SignalMetric): SignalTrace {
        require(metric in measured)
        return SignalTrace(metric, samples)
    }
}

/** Statistics describe intervals with readings. Never interpolate across a missing interval. */
class SignalTrace internal constructor(val metric: SignalMetric, private val samples: List<Sample>) {
    val values = samples.map { metric.read(it)?.toDouble() }
    private val indices = values.indices.filter { values[it] != null }
    private val readings = values.filterNotNull().sorted()
    val first = indices.first()
    val count = readings.size
    val sparseCount = samples.count { metric in it.sparse }
    val low = readings.first()
    val high = readings.last()
    val median = readings[(count - 1) / 2] / 2 + readings[count / 2] / 2
    val lowestAt = samples[values.indexOf(low)].at
    val highestAt = samples[values.indexOf(high)].at

    fun shared(other: SignalTrace): Int {
        require(samples === other.samples)
        return indices.count { other.values[it] != null }
    }

    /** A cursor inside an interval skips to the next or previous measured interval. */
    fun step(at: Long, forward: Boolean): Long? {
        val found = indices.binarySearchBy(at) { samples[it].at }
        val last = if (found < 0) -found - 2 else found
        val target = when {
            forward -> last + 1
            last < 0 -> return null
            else -> {
                val current = samples[indices[last]]
                if (at < current.at + current.seconds * 1000L) last - 1 else last
            }
        }
        return indices.getOrNull(target)?.let { samples[it].at }
    }
}
