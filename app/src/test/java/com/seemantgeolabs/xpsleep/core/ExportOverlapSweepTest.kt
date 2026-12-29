package com.seemantgeolabs.xpsleep.core

import java.time.*
import java.time.format.DateTimeFormatter
import java.time.zone.ZoneOffsetTransition
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

/** Use both possible UTC instants for each repeated wall minute in the JDK database. */
class ExportOverlapSweepTest {
    private val label = DateTimeFormatter.ofPattern("d.M.uuuu H:mm", Locale.US)
    private val sample = mutableSetOf<Triple<LocalTime, Duration, ZoneOffset>>()
    private val spans = mutableSetOf<Duration>()
    private var count = 0

    @Test fun importedStopsAndStagesResolveEvenThePartialHourChanges() {
        val start = Instant.parse("1971-01-01T00:00:00Z")
        val end = Instant.parse("2099-12-30T00:00:00Z")
        for (name in ZoneId.getAvailableZoneIds().sorted()) {
            val zone = ZoneId.of(name)
            val jumps = generateSequence(zone.rules.nextTransition(start)) { zone.rules.nextTransition(it.instant) }
            for (jump in jumps.takeWhile { it.instant < end }) {
                if (!jump.isOverlap) continue
                val key = Triple(jump.dateTimeAfter.toLocalTime(), jump.duration, jump.offsetAfter)
                if (sample.add(key)) probe(zone, jump)
            }
        }
        println("${sample.size} distinct overlap shapes and offsets, $count comparisons, ${spans.size} lengths")
        assertTrue(spans.containsAll(listOf(Duration.ofHours(-1), Duration.ofMinutes(-30))))
    }

    private fun probe(zone: ZoneId, jump: ZoneOffsetTransition) {
        spans.add(jump.duration)
        val dates = ExportDates(zone)
        val minute = jump.dateTimeAfter.withSecond(0)
        val size = jump.duration.abs().toMinutes()
        for (n in setOf(0, 1, size / 2, size - 2, size - 1).filter { it in 0 until size }) {
            val local = minute.plusMinutes(n)
            val times = zone.rules.getValidOffsets(local).map { local.toInstant(it).toEpochMilli() }
            if (times.size < 2) continue
            val wall = local.format(label)
            val start = times.first() - HOUR
            for (occurrence in times) for (seconds in longArrayOf(0, 1, 999, 1000, 59_999)) {
                val end = occurrence + seconds
                val message = "$zone $wall ending at ${Instant.ofEpochMilli(end)}"
                val open = Event(end - 1000, EventType.IMPORT, "LIGHT_START:${end - 1000}")
                val close = Event(end, EventType.IMPORT, "LIGHT_END:$end")
                val hours = (end - start).toDouble() / HOUR
                assertEquals(message, end, dates.end(start, wall, hours, listOf(close, open)))
                assertEquals(message, end, dates.end(start, wall, null, listOf(open, close)))
                assertEquals(message, end, dates.end(start, wall, null, listOf(Event(end, EventType.STOP))))
                assertEquals(message, times.first(), dates.end(start, wall, null, listOf(close)))
                assertEquals(message, end, dates.start("$end", wall))
                count += 5
            }
        }
    }
}
