package com.seemantgeolabs.xpsleep.core

import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.PushbackReader
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

object SleepCsv {
    const val SLEEP_EXPORT = "Sleep as Android CSV"
    private val columns = listOf(
        "xp_sleep_version", "id", "start", "end", "zone", "source", "nap", "goal_minutes",
        "sleep_seconds", "unknown_seconds", "latency_seconds", "awakenings", "snore_seconds",
        "noise_dbfs", "heart_bpm", "oxygen_percent", "breaths_per_minute", "rating", "tags",
        "note", "dream", "imported_cycles", "imported_deep", "imported_noise", "imported_snore",
    )

    // Prefix formula-like cells and literal leading apostrophes, reversibly.
    private fun protect(text: String): String =
        if (text.startsWith("'") || text.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$text" else text

    private fun literal(text: String): String =
        if (text.startsWith("'") && protect(text.drop(1)) == text) text.drop(1) else text

    fun write(nights: Iterable<Night>, output: OutputStream) {
        val writer = output.bufferedWriter(Charsets.UTF_8)
        writer.write(columns.joinToString(",") + ",hrv_rmssd_ms,light_lux," +
            "alarm_rings,snooze_count,snooze_requested_minutes,first_alarm_early_seconds," +
            "quiet_hrv_first_start_ms,quiet_hrv_first_rmssd_ms,quiet_hrv_last_end_ms,quiet_hrv_last_rmssd_ms," +
            "imported_scheduled_at_ms,imported_length_adjustment,imported_adjustment_applied,tags_json," +
            "has_sleep_estimate,rated_zero,excluded_from_trends\r\n")
        for (n in nights) {
            val tags = n.tags.joinToString(", ")
            val exact = if (parseTags(tags) != n.tags) json.encodeToString(n.tags) else null
            val row = listOf(
                1, protect(n.id), Instant.ofEpochMilli(n.start), Instant.ofEpochMilli(n.end), protect(n.zone), n.source,
                n.nap, n.goalMin, n.sleepSec, n.unknownSec, n.latencySec, n.awakeCount, n.snoreSec,
                n.noiseDb, n.avgBpm, n.avgOxygen, n.avgBreaths, n.rating,
                protect(tags), protect(n.note), protect(n.dream),
                n.importedCycles, n.importedDeep, n.importedNoise, n.importedSnore, n.avgRmssd, n.avgLux,
                n.wakeHistory?.rings, n.wakeHistory?.snoozes, n.wakeHistory?.requestedMin,
                n.wakeHistory?.firstEarlySec, n.quietHrv?.firstAt, n.quietHrv?.firstMs,
                n.quietHrv?.lastEnd, n.quietHrv?.lastMs, n.importedScheduledAt, n.importedLengthAdjustment,
                n.importedAdjustmentApplied, exact, n.hasSleepEstimate, n.ratedZero, n.excluded,
            )
            writer.write(row.joinToString(",") { "\"${it?.toString().orEmpty().replace("\"", "\"\"")}\"" })
            writer.write("\r\n")
        }
        writer.flush()
    }

    fun read(input: InputStream, accept: (Session) -> Unit): String {
        val rows = rows(input).filter { row -> row.any { it.isNotBlank() } }.iterator()
        require(rows.hasNext()) { "The CSV is empty." }
        val first = rows.next().map { it.trim().lowercase(Locale.ROOT) }
        require("xp_timeline_version" !in first) {
            "This timeline is for spreadsheet analysis. Import a summary CSV or a full backup instead."
        }
        if ("xp_sleep_version" in first) return readXp(first, rows, accept)
        require(isUrbandroid(first)) { "Choose an XP-Sleep backup, XP-Sleep CSV or Sleep as Android sleep-export.csv." }
        return readUrbandroid(first, rows, accept)
    }

    private fun readXp(first: List<String>, rows: Iterator<List<String>>, accept: (Session) -> Unit): String {
        require(first.containsAll(columns) && first.size == first.distinct().size) { "Missing or repeated XP-Sleep columns." }
        var index = 1
        while (rows.hasNext()) {
            index++
            val values = rows.next()
            val session = try {
                require(values.size == first.size)
                xp(first.zip(values).toMap()).checked()
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid XP-Sleep record $index. Check the dates and values.", e)
            }
            accept(session)
        }
        return "XP-Sleep CSV"
    }

    private fun readUrbandroid(first: List<String>, rows: Iterator<List<String>>, accept: (Session) -> Unit): String {
        var header = first
        var record = 0
        var next = if (rows.hasNext()) rows.next() else null
        while (next != null) {
            if (isUrbandroid(next)) {
                header = next.map { it.trim().lowercase(Locale.ROOT) }
                require(rows.hasNext()) { "The final Sleep as Android record is incomplete." }
                next = rows.next()
            }
            record++
            val data = next
            next = if (rows.hasNext()) rows.next() else null
            val noise = next?.let { noiseRow(header, it) }
            if (noise != null) next = if (rows.hasNext()) rows.next() else null
            val session = try {
                urbandroid(header, data, noise).checked()
            } catch (e: Exception) {
                throw IllegalArgumentException("Couldn’t read Sleep as Android record $record. Check its dates, time zone and length.", e)
            }
            accept(session)
        }
        require(record > 0) { "No sleep records found." }
        return SLEEP_EXPORT
    }

    private fun xp(fields: Map<String, String>): Session {
        fun get(key: String) = fields.getValue(key)
        fun number(key: String) = fields[key]?.takeIf { it.isNotBlank() }?.toInt()
        fun decimal(key: String) = get(key).takeIf { it.isNotBlank() }?.toDouble()
        require(get("xp_sleep_version") == "1")
        val rating = decimal("rating")
        val ratedZero = fields["rated_zero"]?.toBooleanStrict() ?: false
        require(!ratedZero || rating != null)
        return Session(Night(
            id = literal(get("id")), start = Instant.parse(get("start")).toEpochMilli(),
            end = Instant.parse(get("end")).toEpochMilli(), zone = literal(get("zone")), source = Source.valueOf(get("source")),
            nap = get("nap").toBooleanStrict(), goalMin = get("goal_minutes").toInt(),
            sleepSec = get("sleep_seconds").toInt(), unknownSec = get("unknown_seconds").toInt(),
            latencySec = number("latency_seconds"), awakeCount = number("awakenings"), snoreSec = number("snore_seconds"),
            noiseDb = number("noise_dbfs"), avgBpm = number("heart_bpm"), avgOxygen = number("oxygen_percent"),
            avgBreaths = number("breaths_per_minute"), rating = rating ?: 0.0, ratedZero = ratedZero,
            tags = readTags(literal(get("tags")), fields["tags_json"]), note = literal(get("note")), dream = literal(get("dream")),
            importedCycles = number("imported_cycles"), importedDeep = decimal("imported_deep"),
            importedNoise = decimal("imported_noise"), importedSnore = decimal("imported_snore"),
            excluded = fields["excluded_from_trends"]?.toBooleanStrict() ?: false,
            avgRmssd = number("hrv_rmssd_ms"), avgLux = number("light_lux"),
            wakeHistory = wakeSummary(::number),
            quietHrv = hrvSummary(fields),
            importedScheduledAt = fields["imported_scheduled_at_ms"]?.takeIf { it.isNotBlank() }?.toLong(),
            importedLengthAdjustment = fields["imported_length_adjustment"]?.takeIf { it.isNotBlank() }?.toDouble(),
            importedAdjustmentApplied = fields["imported_adjustment_applied"]?.toBooleanStrict() ?: false,
        )).also { session ->
            fields["has_sleep_estimate"]?.let { require(it.toBooleanStrict() == session.night.hasSleepEstimate) }
        }
    }

    /** A spreadsheet edit to the visible tag column takes priority over the optional exact spelling. */
    private fun readTags(text: String, saved: String?): List<String> {
        if (saved.isNullOrBlank()) return parseTags(text)
        val original = json.decodeFromString<List<String>>(saved)
        return if (original.joinToString(", ") == text) original else parseTags(text)
    }

    private fun hrvSummary(fields: Map<String, String>): QuietHrv? {
        fun field(key: String) = fields["quiet_hrv_$key"]?.takeIf { it.isNotBlank() }
        val first = field("first_start_ms")?.toLong()
        val early = field("first_rmssd_ms")?.toInt()
        val end = field("last_end_ms")?.toLong()
        val late = field("last_rmssd_ms")?.toInt()
        if (first == null && early == null && end == null && late == null) return null
        return QuietHrv(requireNotNull(first), requireNotNull(early), requireNotNull(end), requireNotNull(late))
    }

    private fun wakeSummary(number: (String) -> Int?): WakeHistory? {
        val rings = number("alarm_rings")
        val snoozes = number("snooze_count")
        val requested = number("snooze_requested_minutes")
        val early = number("first_alarm_early_seconds")
        if (rings == null && snoozes == null && requested == null && early == null) return null
        return WakeHistory(requireNotNull(rings), requireNotNull(snoozes), requireNotNull(requested), early)
    }

    private fun isUrbandroid(row: List<String>) = row.firstOrNull()?.trim().equals("id", ignoreCase = true) &&
        row.any { it.trim().equals("from", ignoreCase = true) } && row.any { it.trim().equals("to", ignoreCase = true) }

    private val sampleTime = Regex("""\d{1,2}:\d\d(?::\d\d)?""")

    /** An ID can be missing from a dated record. A noise row only carries measurements. */
    private fun noiseRow(header: List<String>, row: List<String>): List<String>? {
        if (row.first().isNotBlank()) return null
        if (row.indices.all { row[it].isBlank() || header.getOrNull(it)?.matches(sampleTime) == true }) return row
        // Some writers omit the two empty cells for LenAdjust and Geo. Require a whole row of bins.
        val prefix = 13
        if (header.getOrNull(prefix) != "lenadjust" || header.getOrNull(prefix + 1) != "geo") return null
        if (row.take(prefix).any { it.isNotBlank() }) return null
        val readings = row.drop(prefix)
        if (readings.size != header.drop(prefix + 2).takeWhile { it.matches(sampleTime) }.size) return null
        if (readings.any { it.isNotBlank() && it.decimal() == null }) return null
        return listOf("", "") + row
    }

    private fun String.decimal() = trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun urbandroid(header: List<String>, data: List<String>, noise: List<String>?): Session {
        fun field(key: String) = data.getOrNull(header.indexOf(key)).orEmpty()
        fun positive(key: String) = field(key).decimal()?.takeIf { it >= 0 }
        val zone = field("tz").trim().takeIf { it.isNotBlank() }?.let { ZoneId.of(it, ZoneId.SHORT_IDS) }
            ?: ZoneId.systemDefault()
        val dates = ExportDates(zone)
        val hours = positive("hours")?.takeIf { it <= 48 }
        val start = dates.start(field("id"), field("from"), field("to"), hours)
        val end = dates.end(start, field("to"), hours)
        require(end - start in 1000..MAX_NIGHT)
        val adjustment = field("lenadjust")
        val duration = ExportDuration(((end - start) / 1000).toInt(), hours, adjustment)
        val note = field("comment")
        val tags = hashtags(note)
        val night = Night(
            start = start, end = end, id = "saa-$start", zone = zone.id, source = Source.SLEEP_AS_ANDROID,
            nap = tags.any { it.equals("nap", true) }, sleepSec = duration.sleepSec,
            tags = tags, note = note,
            importedCycles = positive("cycles")?.toInt(), importedDeep = positive("deepsleep"),
            importedSnore = positive("snore"), importedNoise = positive("noise"),
            importedScheduledAt = dates.scheduled(field("sched"), end),
            importedLengthAdjustment = adjustment.decimal(), importedAdjustmentApplied = duration.adjusted,
        ).rated(positive("rating"))
        return importedSession(night, samples(night, header, data, noise), events(night, header, data))
    }

    private fun samples(night: Night, header: List<String>, data: List<String>, noise: List<String>?): List<Sample> {
        val indices = header.indices.filter { sampleTime.matches(header[it]) }
        val times = ExportTimes.boundaries(night, indices.map(header::get))
        return indices.mapIndexedNotNull { i, index ->
            val t = times[i]
            val seconds = times[i + 1] - t
            if (seconds < 1 || seconds > 86400) return@mapIndexedNotNull null
            val value = data.getOrNull(index)?.decimal()?.takeIf { it >= 0 }
            val level = noise?.getOrNull(index)?.decimal()?.takeIf { it >= 0 }
            if (value == null && level == null) return@mapIndexedNotNull null
            Sample(night.start + t * 1000, seconds, Phase.UNKNOWN, importedMotion = value, importedNoise = level)
        }
    }

    /** Some exports have fewer time or event cells than the header. Never scan a comment for events. */
    private fun events(night: Night, header: List<String>, data: List<String>): List<Event> =
        data.mapIndexedNotNull { i, raw ->
            val column = header.getOrElse(i) { header.last() }
            if (!column.startsWith("event") && !column.matches(sampleTime)) return@mapIndexedNotNull null
            val event = raw.exportEvent() ?: return@mapIndexedNotNull null
            if (event.at !in night.start..night.end) return@mapIndexedNotNull null
            val kind = when (event.name) {
                "PAUSED", "PAUSE", "TRACKING_PAUSED" -> EventType.PAUSE
                "RESUMED", "RESUME", "TRACKING_RESUMED" -> EventType.RESUME
                "TRACKING_STOPPED_BY_USER" -> EventType.STOP
                "LUCID_CUE" -> EventType.DREAM
                "ALARM_SNOOZE", "ALARM_SNOOZE_AFTER_KILL" -> EventType.SNOOZE
                "AWAKE_START", "AWAKE" -> EventType.WAKE
                "ALARM_STARTED", "ALARM" -> EventType.ALARM
                "SNORING", "SNORE" -> EventType.SNORE
                else -> EventType.IMPORT
            }
            Event(event.at, kind, raw)
        }.sortedBy { it.at }

    /** Stream quoted CSV records, including embedded newlines and escaped quotes. */
    private fun rows(input: InputStream): Sequence<List<String>> = sequence {
        val source = InputStreamReader(input, Charsets.UTF_8.newDecoder())
        val csv = CsvReader(PushbackReader(source.buffered()))
        while (true) {
            val row = csv.readRow() ?: break
            yield(row)
        }
    }
}

private class CsvReader(private val reader: PushbackReader) {
    private var count = 0L
    private var quoted = false
    private var closed = false
    private val cell = StringBuilder()

    fun readRow(): List<String>? {
        val fields = mutableListOf<String>()
        val start = count
        while (true) {
            val char = reader.read()
            if (char == -1) return finish(fields)
            if (++count == 1L && char == 0xfeff) continue
            require(count - start <= 2_000_000 && cell.length <= 65_536 && fields.size < 20_000) { "CSV row is too large." }
            require(count <= Archive.MAX_BYTES) { "CSV is too large." }
            val c = char.toChar()
            when {
                quoted -> quotedChar(c)
                c == ',' || c == '\r' || c == '\n' -> {
                    fields.add(takeCell())
                    if (c != ',') return fields
                }
                else -> regularChar(c)
            }
        }
    }

    private fun finish(fields: List<String>): List<String>? {
        require(!quoted) { "The CSV ends inside a quoted field." }
        require(cell.length <= 65_536) { "CSV field is too large." }
        return if (cell.isNotEmpty() || fields.isNotEmpty() || closed) fields + takeCell() else null
    }

    private fun takeCell(): String {
        val value = cell.toString()
        cell.clear()
        closed = false
        return value
    }

    private fun regularChar(c: Char) {
        if (c == '"') {
            require(cell.isEmpty() && !closed) { "Unexpected quote in the CSV." }
            quoted = true
        } else {
            require(!closed || c.isWhitespace()) { "Unexpected text after a CSV quote." }
            if (!closed) cell.append(c)
        }
    }

    private fun quotedChar(c: Char) {
        if (c != '"') { cell.append(c); return }
        val look = reader.read()
        if (look == '"'.code) cell.append('"') else {
            if (look >= 0) reader.unread(look)
            quoted = false
            closed = true
        }
    }
}
