package com.seemantgeolabs.xpsleep.core

import com.seemantgeolabs.xpsleep.sensors.SensorWindow
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile
import kotlin.math.roundToLong
import org.junit.Assert.*
import org.junit.Test

/** See quality/motion-replay.md for the source, unit assumptions and limits of this sensitivity check. */
class MattressReplayTest {
    private val data = File(requireNotNull(System.getenv("XP_SLEEP_SMC")) { "Set XP_SLEEP_SMC to Dataset.zip." })
    private val manifest = "6df0d23e04796723dc10efec871cefe765191b7343c5b17a7dce078ee11d40f0"
    private val start = 1_790_000_000_000L
    private val prefs = Preferences(light = false).checked()

    private fun files() = buildList {
        for (person in 1..11) {
            val id = person.toString().padStart(2, '0')
            for (edge in 1..2) {
                add("Dataset/SMC/MOV/$id/acc$edge.csv")
                for (position in 1..3) add("Dataset/SMC/HR/$id/P$position/acc$edge.csv")
            }
        }
    }.sorted()

    private fun contents(zip: ZipFile, path: String): ByteArray {
        val entry = requireNotNull(zip.getEntry(path)) { "Missing $path" }
        require(entry.size in 1..2_000_000)
        return zip.getInputStream(entry).use { it.readNBytes(2_000_001) }.also {
            require(it.size.toLong() == entry.size)
        }
    }

    private fun verify(zip: ZipFile, paths: List<String>) {
        val total = MessageDigest.getInstance("SHA-256")
        val item = MessageDigest.getInstance("SHA-256")
        for (path in paths) {
            total.update(path.toByteArray(Charsets.US_ASCII))
            total.update(item.digest(contents(zip, path)))
        }
        require(HexFormat.of().formatHex(total.digest()) == manifest) { "Unexpected accelerometer data." }
    }

    private data class Reading(val at: Long, val x: Int, val y: Int, val z: Int) {
        val repeatedTriple get() = x == -16356 && y == -16356 && z == -16356
    }

    // Only parse original, verified files. Minutes and sensor counts are hypotheses about these CSVs.
    private fun parse(bytes: ByteArray): List<Reading> {
        val rows = bytes.inputStream().bufferedReader(Charsets.US_ASCII).useLines { lines ->
            lines.drop(1).map {
                val (t, x, y, z) = it.split(',')
                Reading((t.toDouble() * 60_000).roundToLong(), x.toInt(), y.toInt(), z.toInt())
            }.toList()
        }
        require(rows.first().at == 0L)
        for (i in 1..rows.lastIndex) require(rows[i].at - rows[i - 1].at in 11L..30L)
        return rows
    }

    /** Use an actual observation at or after each 50 ms grid point. Never interpolate. */
    private fun grid(rows: List<Reading>, offset: Int, end: Long): List<Reading> {
        var next = offset.toLong()
        return rows.filter { row ->
            if (row.at < next || row.at >= end) false else {
                next += 50
                true
            }
        }
    }

    private fun replay(rows: List<Reading>, count: Int, omitTriple: Boolean): List<Sample> {
        var elapsed = 0L
        val window = SensorWindow { elapsed }
        val samples = mutableListOf<Sample>()
        val scale = 0.061 * 9.80665 / 1000 // Assumed 0.061 mg per count, converted to m/s².
        var next = 0
        repeat(count) { index ->
            val end = (index + 1) * 30_000L
            while (next < rows.size && rows[next].at < end) {
                val r = rows[next++]
                if (omitTriple && r.repeatedTriple) continue
                elapsed = r.at
                window.acceleration(r.x * scale, r.y * scale, r.z * scale)
            }
            elapsed = end
            val raw = window.sample(start + index * 30_000L, 30)
            assertNull(raw.activityPulse)
            assertNull(raw.echo)
            samples += Analysis.classify(raw, samples, prefs)
        }
        assertEquals(rows.size, next)
        return samples
    }

    private class Result {
        private var readings = 0
        private var repeats = 0
        private var files = 0
        private var changed = 0
        private var changedFiles = 0
        private val raw = mutableListOf<Sample>()
        private val filtered = mutableListOf<Sample>()

        fun record(selected: List<Reading>, all: List<Sample>, skipped: List<Sample>) {
            files++
            readings += selected.size
            val omitted = selected.count { it.repeatedTriple }
            repeats += omitted
            assertEquals(all.size, skipped.size)
            val differences = all.indices.count { all[it].phase != skipped[it].phase }
            changed += differences
            if (differences != 0) changedFiles++
            if (omitted == 0) assertEquals(all, skipped)
            raw += all
            filtered += skipped
        }

        private fun show(label: String, samples: List<Sample>) {
            val phases = samples.groupingBy { it.phase }.eachCount()
            println("$label: ${samples.size} intervals, $phases")
        }

        fun report(condition: String) {
            val stillProtocol = condition.startsWith("HR ")
            assertEquals(if (stillProtocol) 66 else 22, files)
            assertEquals(if (stillProtocol) 734 else 440, raw.size)
            assertEquals(raw.size, filtered.size)
            println("$condition: $files files; selected $readings rows, $repeats repeated triples; " +
                "activity label changed in $changed intervals across $changedFiles files")
            show("All", raw)
            show("Omitted", filtered)
        }
    }

    @Test fun compareSensitivityToRepeatedValues() {
        val paths = files()
        val results = sortedMapOf<String, Result>()
        var total = 0
        var repeats = 0
        ZipFile(data).use { zip ->
            verify(zip, paths)
            for (path in paths) {
                val readings = parse(contents(zip, path))
                val count = (readings.last().at / 30_000).toInt()
                total += readings.size
                repeats += readings.count { it.repeatedTriple }
                for (offset in listOf(0, 12, 25, 37)) {
                    val selected = grid(readings, offset, count * 30_000L)
                    val label = path.split('/')[2] + " offset=$offset"
                    val result = results.getOrPut(label) { Result() }
                    result.record(selected, replay(selected, count, false), replay(selected, count, true))
                }
            }
        }
        assertEquals(3_016_986, total)
        assertEquals(7_198, repeats)
        assertEquals(8, results.size)
        println("Rows $total, repeated triples $repeats")
        for ((name, result) in results) result.report(name)
    }
}
