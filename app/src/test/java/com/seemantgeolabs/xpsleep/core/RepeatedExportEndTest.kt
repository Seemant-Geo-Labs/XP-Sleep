package com.seemantgeolabs.xpsleep.core

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** The two 01:30 readings in New York are an hour apart. Event times are absolute. */
class RepeatedExportEndTest {
    private val first = Instant.parse("2026-11-01T05:30:00Z").toEpochMilli()
    private val second = first + HOUR
    private val start = first - HOUR
    private val minute = "1.11.2026 01:30"

    private fun read(
        markers: String, from: String = start.toString(), to: String = minute, hours: String = "",
        zone: String = "America/New_York", id: String = "",
    ): Session {
        val csv = "Id,Tz,From,To,Hours,Event\n$id,$zone,$from,$to,$hours,$markers"
        val items = mutableListOf<Session>()
        assertEquals(SleepCsv.SLEEP_EXPORT, SleepCsv.read(csv.byteInputStream(), items::add))
        return items.single()
    }

    @Test fun aFinalPairedStageIdentifiesTheSecondOccurrenceEvenWithoutHours() {
        val open = second - 5 * MINUTE
        for (end in listOf(second, second + 1, second + MINUTE - 1)) {
            val item = read("HR:$open:72,LIGHT_START:$open,LIGHT_END:$end")
            assertEquals(end, item.night.end)
            assertEquals(start, item.night.start)
            assertEquals(72, item.night.avgBpm)
            assertEquals(3, item.events.size)
            assertEquals(listOf(StageInterval(ImportedStage.LIGHT, open, end)), item.events.importedStages())
        }
    }

    @Test fun aPairedGapAfterAnEarlierStageClosesTheRecordingOnce() {
        val firstEnd = first + 10_000
        val later = second + 15_000
        val early = listOf("DEEP_START:$start", "DEEP_END:$firstEnd")
        val late = listOf("BROKEN_START:${second - MINUTE}", "BROKEN_END:$later")
        val stages = listOf(StageInterval(ImportedStage.DEEP, start, firstEnd))
        for (events in listOf(early + late, late + early, (early + late).reversed())) {
            val record = read(events.joinToString(","))
            assertEquals(later, record.night.end)
            assertEquals(4, record.events.size)
            assertEquals(stages, record.events.importedStages())
        }
    }

    @Test fun pairedMarkersResolveBothAmbiguousTimesWhenTheDurationAgrees() {
        val begin = second - 20 * MINUTE
        val end = second + 20_000
        val record = read("REM_START:$begin,REM_END:$end", "1.11.2026 01:10", hours = "0.339")
        assertEquals(begin, record.night.start)
        assertEquals(end, record.night.end)
        assertEquals(1220, record.night.sleepSec)
        assertEquals(1220, record.events.importedStages().single().seconds)
    }

    @Test fun anExplicitStopOrExactEndStillOutranksAPairedStage() {
        val stop = first + 35_000
        val events = "REM_START:${second - MINUTE},REM_END:${second + 12_000}"
        assertEquals(stop, read("TRACKING_STOPPED_BY_USER:$stop,$events").night.end)
        assertEquals(stop, read(events, to = "$minute:35").night.end)
        assertEquals(stop, read(events, to = "$stop").night.end)
        assertEquals(second + 35_000, read(events, to = "$minute:35", hours = "2.0").night.end)
    }

    @Test fun unpairedOrConflictingMarkersLeaveTheFallbackChoiceAlone() {
        val open = second - MINUTE
        val end = second + 12_000
        val close = "LIGHT_END:$end"
        for (events in listOf(close, "HR:$end:72", "REM_START:$open,$close",
                "LIGHT_START:$open,$close,DEEP_START:$end", "LIGHT_START:$open,LIGHT_END:${second + MINUTE}",
                "BROKEN_START:${end - 999},BROKEN_END:$end")) {
            assertEquals(events, first, read(events).night.end)
            assertEquals(events, second, read(events, hours = "2.0").night.end)
        }
    }

    @Test fun anEarlierPairCanSupplySecondsWithoutOverrulingALaterReportedDuration() {
        val open = first - MINUTE
        val end = first + MINUTE - 1
        val markers = "DEEP_START:$open,DEEP_END:$end"
        assertEquals(end, read(markers).night.end)
        assertEquals(end, read(markers, hours = "1.0").night.end)
        assertEquals(second, read(markers, hours = "2.0").night.end)
        for (outside in listOf(first - 1, first + MINUTE, second - 1, second + MINUTE)) {
            val other = "REM_START:$open,REM_END:$outside"
            assertEquals(first, read(other).night.end)
            assertEquals(second, read(other, hours = "2.0").night.end)
        }
    }

    @Test fun aPreciseIdOutranksInferenceAndAnUncertainStartKeepsTheFirstOccurrence() {
        val from = "1.11.2026 01:10"
        val earlier = first - 20 * MINUTE
        val later = earlier + HOUR
        val end = second + 30_000
        val markers = "AWAKE_START:${later + MINUTE},AWAKE_END:$end"
        assertEquals(earlier, read(markers, from).night.start)
        assertEquals(earlier, read(markers, from, hours = "0.342", id = "$earlier").night.start)
        assertEquals(later, read(markers, from, hours = "1.342", id = "$later").night.start)
        assertEquals(later, read(markers, from, hours = "0.342").night.start)
        assertEquals(end, read(markers, from).night.end)
    }

    @Test fun aThirtyMinuteRollbackUsesTheLastPairedBoundaryInTheReportedMinute() {
        val early = Instant.parse("2026-04-04T14:45:00Z").toEpochMilli()
        val late = early + 30 * MINUTE
        val date = "5.4.2026 01:45"
        val zone = "Australia/Lord_Howe"
        val from = "${early - HOUR}"
        val firstPair = "LIGHT_START:${early - MINUTE},LIGHT_END:${early + 4000}"
        val secondPair = "REM_START:${late - MINUTE},REM_END:${late + 45_000}"
        assertEquals(early + 4000, read(firstPair, from, date, zone = zone).night.end)
        assertEquals(late, read(firstPair, from, date, "1.5", zone).night.end)
        val session = read("$secondPair,$firstPair", from, date, zone = zone)
        assertEquals(late + 45_000, session.night.end)
        assertEquals(listOf(64, 105), session.events.importedStages().map { it.seconds })
    }
}
