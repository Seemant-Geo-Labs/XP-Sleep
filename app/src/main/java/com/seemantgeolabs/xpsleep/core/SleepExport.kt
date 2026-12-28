package com.seemantgeolabs.xpsleep.core

import java.time.LocalDateTime
import java.time.LocalTime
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
        fun evenlySpaced() = (0..labels.size).map { (it.toLong() * total / labels.size).toInt() }
        for (label in labels) {
            val offset = offset(n, label, times.lastOrNull() ?: -1) ?: return evenlySpaced()
            times += offset
        }
        if (times.last() == total && times.first() > 0) return listOf(0) + times
        if (times.last() == total) return evenlySpaced()
        return times + total
    }

    private fun offset(n: Night, label: String, previous: Int): Int? {
        val local = runCatching { LocalTime.parse(label, clock) }.getOrNull() ?: return null
        val zone = n.zoneId
        val start = n.start.local(zone).toLocalDate()
        for (delta in 0L..2L) {
            val date = LocalDateTime.of(start.plusDays(delta), local)
            for (zoneOffset in zone.rules.getValidOffsets(date)) {
                val ms = date.toInstant(zoneOffset).toEpochMilli() - n.start
                if (ms < -59_999 || ms > n.end - n.start) continue
                val seconds = (ms / 1000).toInt().coerceAtLeast(0)
                if (seconds > previous) return seconds
            }
        }
        return null
    }
}

internal enum class Vital(val range: IntRange, val label: String, val unit: String) {
    HR(20..250, "Heart rate", " bpm"),
    SPO2(1..100, "Oxygen", "%"),
    RR(1..80, "Breath rate", " / min"),
}

internal data class Observation(val at: Long, val type: Vital, val value: Int)

internal fun Event.observation(): Observation? {
    if (type != EventType.IMPORT) return null
    val fields = note.split(':', limit = 3)
    if (fields.size != 3) return null
    val type = Vital.entries.firstOrNull { it.name.equals(fields.first(), true) } ?: return null
    val value = fields.last().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
    if (value < type.range.first || value > type.range.last) return null
    return Observation(at, type, value.roundToInt())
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

private fun Event.tag() = note.substringBefore(':').uppercase(Locale.ROOT)

internal fun Event.isVitalReading() = observation() != null

private fun String.stage() = ImportedStage.entries.firstOrNull { it.name == substringBefore('_') }

fun Event.importedLabel(): String? {
    if (type == EventType.NOTE) return null
    observation()?.let { return "${it.type.label} · ${it.value}${it.type.unit}" }
    val name = tag()
    val phase = name.stage()
    return when {
        phase != null && name == "${phase.name}_START" -> "${phase.label} started"
        phase != null && name == "${phase.name}_END" -> "${phase.label} ended"
        name == "ALARM_DISMISS" -> "Alarm dismissed"
        name == "ALARM_EARLIEST" -> "Wake window opened"
        name == "ALARM_LATEST" -> "Scheduled alarm time"
        type != EventType.IMPORT -> type.label
        else -> null
    }
}

/** Only matched, non-overlapping intervals from the original app. */
fun List<Event>.importedStages(): List<StageInterval> {
    val result = mutableListOf<StageInterval>()
    var pending: ImportedStage? = null
    var start = 0L
    for (event in sortedBy { it.at }) {
        if (event.type != EventType.IMPORT && event.type != EventType.WAKE) continue
        val name = event.tag()
        val stage = name.stage() ?: continue
        if (name == "${stage.name}_START") {
            pending = stage
            start = event.at
        } else if (name == "${stage.name}_END" && stage == pending) {
            if (event.at - start >= 1000) result += StageInterval(stage, start, event.at)
            pending = null
        }
    }
    return result
}
