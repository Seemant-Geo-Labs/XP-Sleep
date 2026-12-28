package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.MalformedInputException
import kotlin.random.Random

class CsvRecordsTest {
    private fun rows(text: String): List<List<String>> {
        val reader = CsvRecords(text.byteInputStream())
        return generateSequence(reader::readRow).toList()
    }

    private fun quoted(row: List<String>) = row.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }

    @Test fun theFileLimitCountsUtf8BytesIncludingTheBomAcrossMixedReadSizes() {
        val text = "\uFEFF\"नींद\",🌙"
        val bytes = text.toByteArray()
        val exact = CsvBytes(bytes.inputStream(), bytes.size.toLong())
        assertEquals(0xef, exact.read())
        assertEquals(0, exact.read(ByteArray(0), 0, 0))
        val buf = ByteArray(bytes.size + 4)
        assertEquals(bytes.lastIndex, exact.read(buf, 3, bytes.size))
        assertArrayEquals(bytes.copyOfRange(1, bytes.size), buf.copyOfRange(3, 3 + bytes.lastIndex))
        assertEquals(-1, exact.read())
        assertEquals(-1, exact.read(buf))
        val short = CsvBytes(bytes.inputStream(), bytes.lastIndex.toLong())
        assertEquals(bytes.lastIndex, short.read(buf, 0, bytes.lastIndex))
        assertThrows(IllegalArgumentException::class.java) { short.read() }
        assertThrows(IllegalArgumentException::class.java) { CsvBytes(bytes.inputStream(), text.length.toLong()).read(buf) }
        assertEquals(listOf(listOf("नींद", "🌙")), rows(text))
    }

    @Test fun onlyAdjacentQuotesEscapeInsideAQuotedField() {
        assertEquals(listOf(listOf("a\"b", "c\nd", "", ""), listOf("e", "", "\"")),
            rows("\"a\"\"b\" \t,\"c\nd\",\"\",\ne,,\"\"\"\""))
        for (invalid in listOf("a\"b", "\"ok\"x", "\"\" \"other\"", "\"never closed", "\"\"\"")) {
            assertThrows(invalid, IllegalArgumentException::class.java) { rows(invalid) }
        }
        assertEquals(listOf(listOf("")), rows("\"\""))
        assertEquals(listOf(listOf("")), rows("\"\" "))
        assertEquals(listOf(listOf("x", "\uFEFF")), rows("\uFEFFx,\uFEFF\r"))
        assertEquals(listOf(listOf("a"), listOf("b\r\nc"), listOf(""), listOf("d")),
            rows("a\r\n\"b\r\nc\"\r\rd\r\n"))
        assertTrue(rows("\uFEFF").isEmpty())
        assertTrue(rows("").isEmpty())
    }

    @Test fun fieldLengthCountsDecodedTextAndRejectsTheFirstExtraCharacter() {
        val quotes = "\"".repeat(65_536)
        val encoded = "\"" + quotes.repeat(2) + "\""
        assertEquals(listOf(listOf(quotes)), rows(encoded))
        for (extra in listOf("\"\"", "a")) {
            assertThrows(IllegalArgumentException::class.java) { rows(encoded.dropLast(1) + extra + "\"") }
        }
    }

    @Test fun splitUtf8AndCrLfBoundariesPreserveTheExactFieldsAndRejectTruncatedText() {
        val values = listOf(listOf("₹", "🌙", "雪", "a\"b", "x\r\ny", ""), listOf("", "\uFEFF", "α"))
        val text = "\uFEFF" + values.joinToString("\r\n", transform = ::quoted)
        val bytes = text.toByteArray()
        for (chunk in 1..bytes.size) {
            val stream = object : ByteArrayInputStream(bytes) {
                override fun read(buffer: ByteArray, offset: Int, length: Int) =
                    super.read(buffer, offset, minOf(chunk, length))
            }
            val reader = CsvRecords(stream)
            assertEquals("chunk $chunk", values, generateSequence(reader::readRow).toList())
        }
        for (bad in listOf(byteArrayOf(-64, -128), byteArrayOf(-30, -126), byteArrayOf(-19, -96, -128))) {
            val reader = CsvRecords((bytes + bad).inputStream())
            assertThrows(MalformedInputException::class.java) { generateSequence(reader::readRow).toList() }
        }
    }

    @Test fun arbitraryQuotedCommasAndLineEndingsRoundTripWithoutSpuriousRows() {
        val source = Random(20261228)
        val pieces = listOf("a", "\r", "\n", "\t", " ", ",", "\"", "\uFEFF", "🛌", "é", "क")
        val expected = List(100) {
            List(source.nextInt(1, 12)) {
                List(source.nextInt(60)) { pieces.random(source) }.joinToString("")
            }
        }
        val raw = expected.joinToString("") { quoted(it) + listOf("\r\n", "\n", "\r").random(source) }
        assertEquals(expected, rows(raw))
    }
}
