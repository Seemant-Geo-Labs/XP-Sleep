package com.seemantgeolabs.xpsleep.core

/** A half-open section of the recording. Both signals and the cursor use the same elapsed time. */
class SignalWindow private constructor(val start: Long, val end: Long) {
    val length get() = end - start

    companion object {
        fun around(night: Night, center: Long, minutes: Int): SignalWindow {
            require(minutes in 0..2880)
            val full = night.end - night.start
            val length = if (minutes == 0) full else minOf(full, minutes * MINUTE)
            val start = (center.coerceIn(night.start, night.end) - length / 2).coerceIn(night.start, night.end - length)
            return SignalWindow(start, start + length)
        }
    }

    fun at(fraction: Float) = start + (fraction.toDouble() * length).toLong().coerceIn(0, length - 1)

    /** Page by the visible span. The last page aligns with the edge of the recording. */
    fun shift(night: Night, forward: Boolean): SignalWindow? {
        val room = if (forward) night.end - end else start - night.start
        if (room <= 0) return null
        val delta = minOf(room, length) * if (forward) 1L else -1L
        return SignalWindow(start + delta, end + delta)
    }
}

internal fun List<Sample>.readingAt(at: Long): Int? {
    val found = binarySearchBy(at) { it.at }
    val index = if (found >= 0) found else -found - 2
    val sample = getOrNull(index) ?: return null
    return index.takeIf { at < sample.at + sample.seconds * 1000L }
}

/** Exact event times, independent of the intervals used to summarize measurements. */
class SensorTimeline(private val session: Session) {
    private val imported = session.night.source == Source.SLEEP_AS_ANDROID
    private val stages = if (imported) session.events.importedStages() else emptyList()
    private val events = session.events.asSequence()
        .filter { it.at in session.night.start until session.night.end }
        .filterNot { it.type == EventType.START || it.type == EventType.STOP || it.isVitalReading() }
        .groupBy { it.at }.toSortedMap()
    val times = events.keys.toList()

    fun eventAt(at: Long): String? {
        val labels = events[at]?.map { event ->
            if (imported) event.importedLabel() ?: event.type.label else event.type.label
        } ?: return null
        return labels.distinct().joinToString(" · ")
    }

    fun step(at: Long, forward: Boolean): Long? {
        val index = times.binarySearch(at)
        val next = if (index < 0) -index - 1 else index
        return times.getOrNull(when {
            !forward -> next - 1
            index >= 0 -> next + 1
            else -> next
        })
    }

    fun activityAt(at: Long): String? {
        if (at !in session.night.start until session.night.end) return null
        if (imported) {
            val stage = stages.firstOrNull { at in it.start until it.end } ?: return null
            return "Imported stage · ${stage.stage.label}"
        }
        if (session.night.source != Source.TRACKED) return null
        val samples = session.samples
        val sample = samples.readingAt(at)?.let(samples::get) ?: return "No saved interval"
        return when {
            sample.estimatedPhase != null -> {
                val label = if (sample.quiet) "Asleep" else "Awake"
                "$label · adjusted by hand"
            }
            sample.awakeCause != null -> "Awake · ${sample.awakeCause.label}"
            !sample.measured -> sample.phase.label
            sample.onlyPulseSignal -> "${sample.phase.label} · pulse only"
            else -> "Activity estimate · ${sample.phase.label}"
        }
    }
}
