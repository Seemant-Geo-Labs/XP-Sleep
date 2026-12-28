package com.seemantgeolabs.xpsleep.core

import java.io.InputStream
import java.io.InputStreamReader

/** Count the encoded bytes of both plain and archived CSV, including the optional UTF-8 BOM. */
internal class CsvBytes(private val source: InputStream, private var remaining: Long = Archive.MAX_BYTES) : InputStream() {
    override fun read(): Int = source.read().also { if (it >= 0) consume(1) }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        source.read(buffer, offset, length).also { if (it > 0) consume(it) }

    private fun consume(bytes: Int) {
        remaining -= bytes
        require(remaining >= 0) { "CSV is too large." }
    }
}

/** Read each character once, including both characters of an escaped quote and quoted line breaks. */
internal class CsvRecords(input: InputStream) {
    private val reader = InputStreamReader(CsvBytes(input), Charsets.UTF_8.newDecoder()).buffered()
    private enum class Mode { PLAIN, QUOTED, CLOSED, PADDED }
    private var mode = Mode.PLAIN
    // A byte order mark is optional at the start; a line feed is optional after an unquoted CR.
    private var prefix: Char? = '\uFEFF'
    private val cell = StringBuilder()

    private fun nextCode(): Int {
        val code = reader.read()
        val skip = prefix ?: return code
        prefix = null
        return if (code == skip.code) reader.read() else code
    }

    fun readRow(): List<String>? {
        val fields = mutableListOf<String>()
        var length = 0
        while (true) {
            val code = nextCode()
            if (code == -1) return finish(fields)
            val c = code.toChar()
            if (mode != Mode.QUOTED && (c == '\r' || c == '\n')) {
                if (c == '\r') prefix = '\n'
                takeCell(fields)
                return fields
            }
            require(++length <= 2_000_000) { "CSV row is too large." }
            when {
                c == '"' -> quote()
                mode == Mode.QUOTED -> append(c)
                c == ',' -> takeCell(fields)
                mode == Mode.PLAIN -> append(c)
                else -> {
                    require(c.isWhitespace()) { "Unexpected text after a CSV quote." }
                    mode = Mode.PADDED
                }
            }
        }
    }

    private fun quote() {
        mode = when (mode) {
            Mode.QUOTED -> Mode.CLOSED
            Mode.CLOSED -> { append('"'); Mode.QUOTED }
            Mode.PLAIN, Mode.PADDED -> {
                require(mode == Mode.PLAIN && cell.isEmpty()) { "Unexpected quote in the CSV." }
                Mode.QUOTED
            }
        }
    }

    private fun append(c: Char) {
        require(cell.length < 65_536) { "CSV field is too large." }
        cell.append(c)
    }

    private fun finish(fields: MutableList<String>): List<String>? {
        require(mode != Mode.QUOTED) { "The CSV ends inside a quoted field." }
        if (cell.isEmpty() && fields.isEmpty() && mode == Mode.PLAIN) return null
        takeCell(fields)
        return fields
    }

    private fun takeCell(fields: MutableList<String>) {
        require(fields.size < 20_000) { "CSV row is too large." }
        fields.add(cell.toString())
        cell.clear()
        mode = Mode.PLAIN
    }
}
