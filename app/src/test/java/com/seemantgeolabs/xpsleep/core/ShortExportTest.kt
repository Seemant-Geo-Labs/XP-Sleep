package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class ShortExportTest {
    private val start = 1_800_000_000_000L
    private val header = "Id,Tz,From,To,Hours,Comment,Event"

    private fun readOne(csv: String): Session {
        val entries = mutableListOf<Session>()
        assertEquals(SleepCsv.SLEEP_EXPORT, SleepCsv.read(csv.byteInputStream(), entries::add))
        return entries.single()
    }

    @Test fun aOneSecondTrialKeepsBothMarkersAndDoesNotEnterTrends() {
        val end = start + 1000
        val entry = readOne("$header\n$start,UTC,,$end,,HR-$start-99,HR-$start-55,TRACKING_STOPPED_BY_USER-$end")
        assertEquals(start, entry.night.start)
        assertEquals(end, entry.night.end)
        assertEquals("HR-$start-99", entry.night.note)
        assertEquals(55, entry.night.avgBpm)
        assertFalse(entry.night.eligible)
        assertEquals(listOf(Sample(start, 1, Phase.UNKNOWN, bpm = 55)), entry.samples)
        assertEquals(listOf(Event(start, EventType.IMPORT, "HR-$start-55"),
            Event(end, EventType.STOP, "TRACKING_STOPPED_BY_USER-$end")), entry.events)
        assertThrows(IllegalArgumentException::class.java) {
            readOne("$header\n$start,UTC,,${end - 1},,Trial,HR-$start-55")
        }
    }

    @Test fun theByteLimitIncludesZerosWhetherReadInBulkOrIndividually() {
        val bytes = byteArrayOf(0, 42, 0)
        for (bulk in listOf(true, false)) {
            val source = CsvBytes(bytes.inputStream(), 2)
            if (bulk) {
                val buffer = ByteArray(2)
                assertEquals(2, source.read(buffer))
                assertArrayEquals(byteArrayOf(0, 42), buffer)
            } else {
                assertEquals(0, source.read())
                assertEquals(42, source.read())
            }
            assertThrows(IllegalArgumentException::class.java) { source.read() }
        }
    }

    @Test fun theFirstAndLastAllowedJournalStartTimesSurviveEditingAndCsvTransfer() {
        val original = Session(Night(start, start + MINUTE, zone = "UTC"))
        for (at in listOf(0L, LAST_START)) {
            val draft = original.night.copy(start = at, end = at + 1000)
            val saved = JournalEdit(original, draft, 0).save("", at + 1000)
            assertEquals(draft.copy(sleepSec = 1), saved.night)
            val bytes = java.io.ByteArrayOutputStream()
            SleepCsv.write(listOf(saved.night), bytes)
            val restored = mutableListOf<Session>()
            assertEquals("XP-Sleep CSV", SleepCsv.read(bytes.toByteArray().inputStream(), restored::add))
            assertEquals(listOf(saved), restored)
        }
    }

    @Test fun emptyTrailingFieldsAndQuotedEmptyCellsEndWithOneRecord() {
        for ((text, fields) in listOf(
            "" to null, "\uFEFF" to null, "\"\"" to listOf(""), "\"\" " to listOf(""),
            "," to listOf("", ""), "value," to listOf("value", ""), "value" to listOf("value"),
        )) {
            val rows = CsvRecords(text.byteInputStream())
            assertEquals(text, fields, rows.readRow())
            assertNull(text, rows.readRow())
            assertNull(text, rows.readRow())
        }
    }
}
