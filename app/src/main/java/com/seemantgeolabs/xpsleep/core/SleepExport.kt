package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** LenAdjust uses signed whole minutes. The spelling "-1.0" marks a manual record; "-1" removes a minute. */
internal class ExportDuration(length: Int, hours: Double?, adjustment: String) {
    private val reported = hours?.times(3600)?.roundToInt() ?: length
    // A minute-precision To can differ from Hours. A larger discrepancy could already include awake time.
    private val minutes = adjustment.trim().toIntOrNull()?.takeIf {
        it in -(reported / 60)..-1 && abs(reported - length) < 60
    }
    val adjusted = minutes != null
    val sleepSec = minOf(length, reported + (minutes ?: 0) * 60)
}

/** XP-Sleep transfers carry the final summary; never apply a source adjustment twice. */
internal fun Night.checkImportedDuration() {
    importedLengthAdjustment.checkFinite()
    if (!importedAdjustmentApplied) return
    require(source == Source.SLEEP_AS_ANDROID && unknownSec == 0)
    val minutes = requireNotNull(importedLengthAdjustment)
    require(minutes in -2880.0..-1.0 && minutes % 1.0 == 0.0)
    val reported = sleepSec - minutes.toInt() * 60
    require(reported <= MAX_NIGHT / 1000 && abs(reported - totalSec) < 60)
}

/** Sleep as Android can label either end of an interval. Resolve wall times in the recording zone. */
internal object ExportTimes {
    private val clock = DateTimeFormatter.ofPattern("H:mm[:ss]", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)

    fun boundaries(n: Night, labels: List<String>): List<Int> {
        if (labels.isEmpty()) return emptyList()
        val times = mutableListOf<Int>()
        val total = n.totalSec
        val dates = possibleDates(n)
        fun evenlySpaced() = (0..labels.size).map { (it.toLong() * total / labels.size).toInt() }
        for (label in labels) {
            val offset = offset(n, dates, label, times.lastOrNull() ?: -1) ?: return evenlySpaced()
            times += offset
        }
        if (times.first() > 0 && endsAtLastLabel(n, labels.last(), times.last())) {
            times[times.lastIndex] = total
            return listOf(0) + times
        }
        if (times.last() == total) return evenlySpaced()
        return times + total
    }

    private fun endsAtLastLabel(n: Night, label: String, last: Int): Boolean {
        if (last == n.totalSec) return true
        if (label.count { it == ':' } != 1) return false
        val minute = n.end.local(n.zoneId).withSecond(0).withNano(0).toInstant().toEpochMilli()
        return (minute - n.start) / 1000 == last.toLong()
    }

    /** A midnight rollback can revisit yesterday. A 48-hour session can also span four dates. */
    private fun possibleDates(n: Night): List<LocalDate> {
        val first = n.start.local(ZoneOffset.MIN).toLocalDate().toEpochDay()
        val last = n.end.local(ZoneOffset.MAX).toLocalDate().toEpochDay()
        return (first..last).map(LocalDate::ofEpochDay)
    }

    private fun offset(n: Night, dates: List<LocalDate>, label: String, previous: Int): Int? {
        val local = runCatching { LocalTime.parse(label, clock) }.getOrNull() ?: return null
        val rules = n.zoneId.rules
        for (day in dates) {
            val date = day.atTime(local)
            for (zoneOffset in rules.getValidOffsets(date)) {
                val ms = date.toInstant(zoneOffset).toEpochMilli() - n.start
                if (ms < -59_999 || ms > n.end - n.start) continue
                val seconds = (ms / 1000).toInt().coerceAtLeast(0)
                if (seconds > previous) return seconds
            }
        }
        return null
    }
}

internal data class Observation(val at: Long, val type: Vital, val value: Int)

/** The same separator must delimit the label, millisecond timestamp and optional value. */
private val eventFormat = Regex("""([A-Za-z][A-Za-z0-9_]*)([:-])([0-9]{1,13})(?:\2(.*))?""")
internal data class ExportEvent(val name: String, val at: Long, val value: String?)

internal fun String.exportEvent(): ExportEvent? {
    if (length > 1000) return null
    val fields = eventFormat.matchEntire(this) ?: return null
    return ExportEvent(fields.groupValues[1].uppercase(Locale.ROOT), fields.groupValues[3].toLong(), fields.groups[4]?.value)
}

private fun Event.original() = note.exportEvent()?.takeIf { it.at == at }

internal fun Event.observation(): Observation? {
    if (type != EventType.IMPORT) return null
    val event = original() ?: return null
    val type = Vital.entries.firstOrNull { it.name == event.name } ?: return null
    val value = event.value?.replace(',', '.')?.toDoubleOrNull() ?: return null
    return type.reading(value)?.let { Observation(at, type, it) }
}

private fun List<Observation>.averageOf(type: Vital) = filter { it.type == type }.map { it.value }.mean()

/** Motion intervals use whole seconds from the start. An event at the end belongs to the final second. */
private fun List<Sample>.intervalStart(night: Night, at: Long): Long {
    val offset = minOf((at - night.start) / 1000, night.totalSec - 1L)
    val second = night.start + offset * 1000
    return readingAt(second)?.let { this[it].at } ?: second
}

private fun Sample.withReadings(values: List<Observation>) = copy(
    bpm = values.averageOf(Vital.HR), oxygen = values.averageOf(Vital.SPO2), breaths = values.averageOf(Vital.RR),
)

/** Keep original events, use their timestamps for plots and never infer sleep from imported motion. */
internal fun importedSession(night: Night, motion: List<Sample>, events: List<Event>): Session {
    val readings = events.mapNotNull { it.observation() }
    if (readings.isEmpty()) return Session(night, motion, events)
    val summary = night.copy(avgBpm = readings.averageOf(Vital.HR),
        avgOxygen = readings.averageOf(Vital.SPO2), avgBreaths = readings.averageOf(Vital.RR))
    val intervals = readings.groupByTo(linkedMapOf()) { motion.intervalStart(night, it.at) }
    val samples = motion.mapTo(mutableListOf()) { sample ->
        intervals.remove(sample.at)?.let { sample.withReadings(it) } ?: sample
    }
    // A timestamp outside a motion interval provides evidence for that second alone.
    for ((at, values) in intervals) {
        samples += Sample(at, 1, Phase.UNKNOWN).withReadings(values)
    }
    if (intervals.isNotEmpty()) samples.sortBy { it.at }
    return Session(summary, samples, events)
}

enum class ImportedStage(val label: String) {
    AWAKE("Awake"), LIGHT("Light"), DEEP("Deep"), REM("REM")
}

data class StageInterval(val stage: ImportedStage, val start: Long, val end: Long) {
    val seconds get() = ((end - start) / 1000).toInt()
}

internal fun Event.isVitalReading() = observation() != null

/** A tracking gap has two boundaries in the source but no sleep stage to display. */
private class IntervalKind(val stage: ImportedStage?)
private class SourceMarker(val kind: IntervalKind, val starts: Boolean)

private val trackingGap = IntervalKind(null)
private val sourceMarkers = buildMap {
    for (kind in ImportedStage.entries.map(::IntervalKind) + trackingGap) {
        val key = kind.stage?.name ?: "BROKEN"
        put("${key}_START", SourceMarker(kind, true))
        put("${key}_END", SourceMarker(kind, false))
    }
}

fun Event.importedLabel(): String? {
    if (type == EventType.NOTE) return null
    observation()?.let { return "${it.type.label} · ${it.value}${it.type.unit}" }
    val name = original()?.name
    val marker = sourceMarkers[name]
    if (marker != null) {
        val label = marker.kind.stage?.label ?: "Tracking gap"
        return "$label ${if (marker.starts) "started" else "ended"}"
    }
    return when {
        name == "ALARM_DISMISS" -> "Alarm dismissed"
        name == "ALARM_EARLIEST" -> "Wake window opened"
        name == "ALARM_LATEST" -> "Scheduled alarm time"
        type != EventType.IMPORT -> type.label
        else -> null
    }
}

private class SourceBoundary {
    val starts = mutableSetOf<IntervalKind>()
    val ends = mutableSetOf<IntervalKind>()

    fun add(marker: SourceMarker) {
        if (marker.starts) starts += marker.kind else ends += marker.kind
    }

    fun gapsAfter(open: Int): Int {
        val begin = trackingGap in starts
        val finish = trackingGap in ends
        return when {
            begin == finish -> open
            begin -> open + 1
            else -> (open - 1).coerceAtLeast(0)
        }
    }

    fun open(at: Long, previous: Opening?): Opening? {
        // Skip competing starts and an isolated zero-length pair.
        val kind = starts.singleOrNull() ?: return null
        if (kind in ends && previous?.kind != kind) return null
        val deep = previous?.takeIf {
            kind.stage == ImportedStage.REM && it.kind.stage == ImportedStage.DEEP && it.kind !in ends
        }
        return Opening(kind, at, deep)
    }
}

private class Opening(val kind: IntervalKind, val at: Long, private var deep: Opening?) {
    /** Urbandroid's CSV can put REM inside Deep. Count the shared ending just once, as REM. */
    fun close(end: Long, ends: Set<IntervalKind>, accept: (IntervalKind, Long, Long) -> Unit): Boolean {
        val prefix = deep?.takeIf { it.kind in ends }
        if (prefix != null) deep = null
        if (kind !in ends) return false
        if (end - at >= 1000) {
            if (prefix != null && at - prefix.at >= 1000) accept(prefix.kind, prefix.at, at)
            accept(kind, at, end)
        }
        return true
    }
}

private fun List<Event>.boundaries(): Map<Long, SourceBoundary> {
    val times = sortedMapOf<Long, SourceBoundary>()
    for (event in this) {
        if (event.type != EventType.IMPORT && event.type != EventType.WAKE) continue
        val marker = sourceMarkers[event.original()?.name] ?: continue
        times.getOrPut(event.at, ::SourceBoundary).add(marker)
    }
    return times
}

/** Close the previous interval before opening the next, in either column order. */
private fun Map<Long, SourceBoundary>.forEachInterval(accept: (IntervalKind, Long, Long) -> Unit) {
    var pending: Opening? = null
    var gaps = 0
    for ((at, boundary) in this) {
        // An inner gap ending cannot resume tracking. Duplicate markers at one instant count once.
        val interrupted = gaps > 0
        gaps = boundary.gapsAfter(gaps)
        if (interrupted && gaps > 0) continue
        val previous = pending
        if (previous != null && previous.close(at, boundary.ends, accept)) pending = null
        if (boundary.starts.isNotEmpty()) pending = boundary.open(at, previous)
    }
}

/** Keep both marker timestamps. A stage transition cannot end a recording. */
internal fun List<Event>.finalInterval(start: Long, earliest: Long, limit: Long): LongRange? {
    val times = filter { it.at in start until limit }.boundaries()
    val last = times.entries.lastOrNull() ?: return null
    if (last.key < earliest || last.value.starts.isNotEmpty()) return null
    var interval: LongRange? = null
    times.forEachInterval { _, from, at -> if (at == last.key) interval = from..at }
    return interval
}

fun List<Event>.importedStages(): List<StageInterval> = buildList {
    boundaries().forEachInterval { kind, start, end ->
        kind.stage?.let { add(StageInterval(it, start, end)) }
    }
}
