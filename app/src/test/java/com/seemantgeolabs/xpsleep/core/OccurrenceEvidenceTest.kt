package com.seemantgeolabs.xpsleep.core

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class OccurrenceEvidenceTest {
    private val earlier = Instant.parse("2026-11-01T05:10:00Z").toEpochMilli()
    private val later = earlier + HOUR
    private val end = later + 20 * MINUTE + 25_000
    private val start = "1.11.2026 1:10"
    private val finish = "1.11.2026 1:30"

    private fun read(events: String, hours: String, id: String = "", to: String = finish): Session {
        val csv = "Id,Tz,From,To,Hours,Event\n$id,America/New_York,$start,$to,$hours,$events"
        return buildList { SleepCsv.read(csv.byteInputStream(), ::add) }.single()
    }

    @Test fun anInferredStartCannotRemoveTheIntervalThatIdentifiedTheEnd() {
        // The source interval spans the rollback. The duration fits the clock labels alone.
        for (name in listOf("REM", "LIGHT", "BROKEN")) {
            for (open in listOf(earlier, earlier + 1, later - 1)) {
                val markers = "${name}_START:$open,${name}_END:$end"
                val saved = read(markers, "0.3403")
                assertEquals(markers, earlier, saved.night.start)
                assertEquals(end, saved.night.end)
                assertEquals(listOf(open, end), saved.events.map { it.at })
                assertEquals(1225, saved.night.sleepSec)
            }
        }
    }

    @Test fun aBoundaryOnTheMinuteStillConstrainsTheStartInEitherColumnOrder() {
        val boundary = end - 25_000
        val startMarker = "LIGHT_START:$earlier"
        val endMarker = "LIGHT_END:$boundary"
        for (markers in listOf("$startMarker,$endMarker", "$endMarker,$startMarker")) {
            val record = read(markers, "0.3333")
            assertEquals(earlier, record.night.start)
            assertEquals(boundary, record.night.end)
            assertEquals(StageInterval(ImportedStage.LIGHT, earlier, boundary), record.events.importedStages().single())
        }
    }

    @Test fun aSingleWallTimeAfterTheRollbackMayAlsoNeedTheEarlierStart() {
        val after = end + HOUR
        val markers = "REM_START:$earlier,REM_END:$after"
        val short = read(markers, "1.3403", to = "1.11.2026 2:30")
        assertEquals(earlier, short.night.start)
        assertEquals(after, short.night.end)
        assertEquals(8425, short.events.importedStages().single().seconds)
        val precise = read(markers, "1.3403", to = "$after")
        assertEquals(later, precise.night.start)
        assertEquals(after, precise.night.end)
    }

    @Test fun markersSupportedByEitherStartCanResolveBothOccurrences() {
        for (open in listOf(later, later + 1, end - 1000)) {
            val markers = "LIGHT_START:$open,LIGHT_END:$end"
            val late = read(markers, "0.3403")
            assertEquals(later, late.night.start)
            assertEquals(end, late.night.end)
            assertEquals(StageInterval(ImportedStage.LIGHT, open, end), late.events.importedStages().single())
            val early = read(markers, "1.3403")
            assertEquals(earlier, early.night.start)
            assertEquals(end, early.night.end)
        }
    }

    @Test fun directEvidenceOutranksAnEarlierOpening() {
        val markers = "LIGHT_START:$earlier,LIGHT_END:$end"
        val stopped = read("$markers,TRACKING_STOPPED_BY_USER:$end", "0.3403")
        assertEquals(later, stopped.night.start)
        assertEquals(end, stopped.night.end)
        assertEquals(later, read(markers, "0.3403", to = "$end").night.start)
        assertEquals(later, read(markers, "1.3403", id = "$later").night.start)
    }

    @Test fun twoAbsoluteStopsKeepBothChoicesInEitherColumnOrder() {
        val early = end - HOUR
        val stops = listOf("TRACKING_STOPPED_BY_USER:$early", "TRACKING_STOPPED_BY_USER:$end")
        for (events in listOf(stops, stops.reversed())) {
            val row = events.joinToString(",")
            assertEquals(early, read(row, "").night.end)
            assertEquals(early, read(row, "0.3403").night.end)
            assertEquals(end, read(row, "1.3403").night.end)
            assertEquals(end, read(row, "0.3403", id = "$later").night.end)
        }
    }
}
