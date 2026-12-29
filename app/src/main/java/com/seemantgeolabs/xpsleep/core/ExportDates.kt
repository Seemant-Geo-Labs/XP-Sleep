package com.seemantgeolabs.xpsleep.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.abs

/** Keep both possible instants when a Sleep as Android wall time falls in a repeated hour. */
internal class ExportDates(private val zone: ZoneId) {
    companion object {
        private val formats = listOf(
            "d.M.uuuu H:mm[:ss]", "d.M.uuuu. H:mm[:ss]", "uuuu-MM-dd H:mm[:ss]",
            "d/M/uuuu H:mm[:ss]", "M/d/uuuu h:mm[:ss] a",
        ).map { DateTimeFormatter.ofPattern(it, Locale.US).withResolverStyle(ResolverStyle.STRICT) }
        private val spaces = Regex("""\s+""")
        private val dateSpaces = Regex("""\.\s+(?=\d{1,4}\.|\d{4} )""")
        private val minuteTime = Regex("""\s\d{1,2}:\d\d(?:\s+[AP]M)?$""")
    }

    private fun candidates(raw: String): List<Long> {
        val text = raw.trim().replace(spaces, " ").replace(dateSpaces, ".")
        if (text.isEmpty()) return emptyList()
        val epoch = text.toLongOrNull()
        if (epoch != null) return when (epoch) {
            in 1_000_000_000L until 10_000_000_000L -> listOf(epoch * 1000)
            in 10_000_000_000L..LAST_START -> listOf(epoch)
            else -> emptyList()
        }
        runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()?.let { return listOf(it) }
        for (format in formats) {
            val time = runCatching { LocalDateTime.parse(text, format) }.getOrNull() ?: continue
            val offsets = zone.rules.getValidOffsets(time)
            if (offsets.isEmpty()) return listOf(time.atZone(zone).toInstant().toEpochMilli())
            return offsets.map { time.toInstant(it).toEpochMilli() }
        }
        return emptyList()
    }

    private class Endings(val times: List<Long>, val intervalStart: Long? = null) {
        fun fits(start: Long, duration: Long): Boolean {
            // A duration cannot move the start past the opening that identified the final interval.
            if (intervalStart != null && start > intervalStart) return false
            return times.any { it - start in 1000..MAX_NIGHT && abs(it - start - duration) < MINUTE }
        }
    }

    /** To is often truncated to a minute. Only recorded stops or interval ends can supply finer timing. */
    private fun endCandidates(start: Long, raw: String, markers: List<Event>): Endings {
        val times = candidates(raw)
        val reported = Endings(times)
        if (times.isEmpty() || markers.isEmpty() || !minuteTime.containsMatchIn(raw.trim())) return reported
        val stops = times.mapNotNull { minute ->
            val range = maxOf(start, minute) until minute + MINUTE
            val stop = markers.lastOrNull { it.type == EventType.STOP && it.at in range } ?: return@mapNotNull null
            // The source may write the final stage boundary a few milliseconds after the stop.
            markers.finalInterval(start, stop.at, minOf(stop.at + 1000, minute + MINUTE))?.last ?: stop.at
        }
        if (stops.isNotEmpty()) return Endings(stops)
        // A final interval in the repeated hour rules out an earlier ending. A duration can
        // still choose a later occurrence when the last interval belongs to the first hour.
        val pair = markers.finalInterval(start, times.first(), times.last() + MINUTE) ?: return reported
        if (times.none { pair.last in it until it + MINUTE }) return reported
        return Endings(listOf(pair.last) + times.filter { it > pair.last }, pair.first)
    }

    fun start(
        id: String, from: String, to: String = "", hours: Double? = null, markers: List<Event> = emptyList(),
    ): Long {
        val beginnings = candidates(from)
        val precise = candidates(id).firstOrNull()
        if (precise != null && (beginnings.isEmpty() || beginnings.any { abs(precise - it) < MINUTE })) return precise
        val first = requireNotNull(beginnings.firstOrNull())
        if (beginnings.size == 1 || hours == null) return first
        // Resolve a repeated hour only when the end and duration agree to the source's minute precision.
        val ends = endCandidates(first, to, markers)
        val duration = (hours * HOUR).toLong()
        return beginnings.firstOrNull { ends.fits(it, duration) } ?: first
    }

    fun end(start: Long, to: String, hours: Double?, markers: List<Event> = emptyList()): Long {
        val ends = endCandidates(start, to, markers).times
        val duration = hours?.let { (it * HOUR).toLong() }
        if (ends.isEmpty()) return start + requireNotNull(duration)
        val valid = ends.filter { it - start in 1000..MAX_NIGHT }
        return requireNotNull(valid.minByOrNull { abs(it - start - (duration ?: 0)) })
    }

    fun scheduled(raw: String, end: Long) = candidates(raw)
        .filter { it in 1..LAST_START }.minByOrNull { abs(it - end) }
}
