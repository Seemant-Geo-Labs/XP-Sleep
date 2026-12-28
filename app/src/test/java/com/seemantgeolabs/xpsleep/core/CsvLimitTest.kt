package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class CsvLimitTest {
    private val prefix = "1798345600000,UTC,,,1,ok,"

    private fun read(suffix: String) = buildList {
        val csv = "Id,Tz,From,To,Hours,Comment\n$prefix$suffix"
        SleepCsv.read(csv.byteInputStream()) { add(it.night.note) }
    }.single()

    @Test fun finalEmptyFieldsCountTowardTheColumnLimitWithOrWithoutANewline() {
        val last = ",".repeat(20_000 - 7)
        for (terminator in listOf("", "\n", "\r\n")) {
            assertEquals("ok", read(last + terminator))
            assertEquals("ok", read(last + "x" + terminator))
            assertThrows(IllegalArgumentException::class.java) { read(last + "," + terminator) }
            assertThrows(IllegalArgumentException::class.java) { read(last + ",x" + terminator) }
        }
    }

    @Test fun bothCharactersOfADoubledQuoteCountTowardTheRowLimit() {
        val block = "\"" + "\"\"".repeat(40_000) + "\","
        val full = block.repeat(24)
        val rest = 2_000_000 - prefix.length - full.length
        val exact = full + "x".repeat(rest / 2) + "," + "y".repeat(rest - rest / 2 - 1)
        for (terminator in listOf("", "\n", "\r", "\r\n")) {
            assertEquals("ok", read(exact + terminator))
            assertThrows(IllegalArgumentException::class.java) { read(exact + "y" + terminator) }
        }
    }
}
