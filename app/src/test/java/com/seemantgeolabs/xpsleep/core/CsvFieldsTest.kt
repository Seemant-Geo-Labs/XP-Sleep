package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class CsvFieldsTest {
    private val start = 1_798_345_600_000L
    private val plain = Night(start, start + HOUR, id = "summary", zone = "UTC")
    private val hrv = QuietHrv(start, 0, start + HOUR, 38)
    private val wake = WakeHistory(2, 1, 5, 0)

    /** These test summaries have no commas, quotes or line breaks in fields. */
    private fun fields(night: Night = plain): Map<String, String> {
        val out = ByteArrayOutputStream()
        SleepCsv.write(listOf(night), out.buffered())
        val (head, row) = out.toString("UTF-8").lines()
        val names = head.split(',')
        val values = row.split(',')
        assertEquals(names.size, values.size)
        return names.zip(values).toMap()
    }

    private fun Map<String, String>.text() = keys.joinToString(",") + "\n" + values.joinToString(",")

    private fun restored(data: Map<String, String>): Night {
        val nights = mutableListOf<Night>()
        val result = SleepCsv.read(data.text().byteInputStream().buffered()) { nights += it.night }
        assertEquals("XP-Sleep CSV", result)
        return nights.single()
    }

    @Test fun olderFilesWithoutOptionalColumnsRetainTheirOriginalValues() {
        val original = plain.copy(note = "Clear", tags = listOf("morning"))
        val legacy = fields(original).entries.takeWhile { it.key != "hrv_rmssd_ms" }.associate { it.toPair() }
        assertEquals(original, restored(legacy))
        assertEquals(original, restored(legacy + ("rating" to "")))
        assertEquals("'clear", restored(legacy + ("note" to "'clear")).note)
        assertEquals("=value", restored(legacy + ("note" to "'=value")).note)
        assertEquals("''", restored(legacy + ("note" to "'''")).note)
    }

    @Test fun partialHeartAndAlarmSummariesAreRejectedIncludingJustOneEnteredField() {
        val complete = plain.copy(quietHrv = hrv, wakeHistory = wake)
        val row = fields(complete)
        val empty = fields()
        assertEquals(complete, restored(row))
        val saved = row.keys.filter { row[it] != empty[it] }
        assertEquals(8, saved.size)
        for (key in saved) {
            val only = empty + (key to row.getValue(key))
            assertThrows(key, IllegalArgumentException::class.java) { restored(only) }
            val missing = row + (key to "")
            if (key == "first_alarm_early_seconds") {
                assertEquals(complete.copy(wakeHistory = wake.copy(firstEarlySec = null)), restored(missing))
            } else {
                assertThrows(key, IllegalArgumentException::class.java) { restored(missing) }
            }
        }
    }

    @Test fun aDamagedLaterRowIdentifiesItsPositionAndStopsBeforePublishingIt() {
        val row = fields()
        val bad = row + ("sleep_seconds" to "-1")
        val input = row.text() + "\r\n" + bad.values.joinToString(",") + "\r\n" + row.values.joinToString(",")
        val received = mutableListOf<Night>()
        val error = assertThrows(IllegalArgumentException::class.java) {
            SleepCsv.read(input.byteInputStream()) { received += it.night }
        }
        assertTrue(error.message.orEmpty().contains("record 3."))
        assertEquals(listOf(plain), received)
        val repeated = row.text().replaceFirst("xp_sleep_version", "ID,xp_sleep_version")
        assertThrows(IllegalArgumentException::class.java) { SleepCsv.read(repeated.byteInputStream()) { fail() } }
    }

    @Test fun sourceHeadersNeedBothDatesAndCannotBeMistakenForBareData() {
        val values = "$start,UTC,,${start + HOUR},1"
        for (header in listOf("Id,Tz,To,Hours", "Id,Tz,From,Hours", "From,Id,To,Tz", "Id")) {
            assertThrows(IllegalArgumentException::class.java) {
                SleepCsv.read("$header\n$values".byteInputStream()) { fail() }
            }
        }
        val header = "  id  , tz , FROM, to, hours ,Event,Event"
        val input = "$header\n$values,HR:${start + HOUR + 1}:62\n$header\n$values,HR:$start:74"
        val received = mutableListOf<Session>()
        assertEquals("Sleep as Android CSV", SleepCsv.read(input.byteInputStream()) { received += it })
        assertEquals(2, received.size)
        assertTrue(received.first().events.isEmpty())
        assertEquals(74, received.last().night.avgBpm)
        assertEquals(1, received.last().events.size)
    }

    @Test fun durationCanFillAMissingEndOnlyWithinTheSupportedRange() {
        fun read(to: String, hours: String) = buildList {
            val source = "Id,Tz,From,To,Hours\n$start,UTC,,$to,$hours"
            SleepCsv.read(source.byteInputStream()) { add(it.night) }
        }.single()
        assertEquals(1, read("", "0.00028").totalSec)
        assertEquals(172800, read("", "48").totalSec)
        for (value in listOf("", "48.001", "-1", "Infinity", "NaN")) {
            assertThrows(IllegalArgumentException::class.java) { read("", value) }
            assertEquals(3600, read("${start + HOUR}", value).sleepSec)
        }
        for (value in listOf("0", "0.00027")) assertThrows(IllegalArgumentException::class.java) { read("", value) }
    }

    @Test fun readLimitsAlsoApplyToLargeRowsWithSmallIndividualCells() {
        val prefix = "Id,Tz,From,To,Hours,Comment\n$start,UTC,,,1,ok,"
        fun read(suffix: String) = buildList {
            SleepCsv.read((prefix + suffix).byteInputStream()) { add(it.night.note) }
        }
        val block = "a".repeat(49_999) + ","
        val remaining = 2_000_000 - prefix.substringAfter('\n').length - 39 * block.length
        val exact = block.repeat(39) + "x".repeat(remaining)
        assertEquals(listOf("ok"), read(exact))
        assertThrows(IllegalArgumentException::class.java) { read(exact + "x") }
        assertEquals(listOf("ok"), read("x".repeat(65_536) + ",next"))
        assertEquals(listOf("ok"), read("\"" + "x".repeat(65_536) + "\""))
        assertThrows(IllegalArgumentException::class.java) { read("x".repeat(65_537) + ",next") }
        assertThrows(IllegalArgumentException::class.java) { read("\"value\"\u0000") }
        assertThrows(IllegalArgumentException::class.java) { read("\"value\" \"other\"") }
        assertThrows(IllegalArgumentException::class.java) { read("\"\" \"other\"") }
        assertEquals(listOf("ok"), read("\"\""))
        assertEquals(listOf("ok"), read("ignored\n\"\""))
    }
}
