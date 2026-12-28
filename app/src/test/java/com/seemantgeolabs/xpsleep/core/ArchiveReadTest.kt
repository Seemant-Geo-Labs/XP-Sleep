package com.seemantgeolabs.xpsleep.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchiveReadTest {
    @get:Rule val cache = TemporaryFolder()

    private val start = 1_789_000_000_000L
    private val info = BackupInfo(records = 0, preferences = Preferences(), alarms = emptyList(), audio = false)
    private val manifest = json.encodeToString(info)
    private val history = "Id,Tz,From,To,Hours\n$start,UTC,,,1"

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** These fixtures use short ASCII names, no ZIP64 fields and no archive comment. */
    private fun ByteArray.directory(): ByteBuffer {
        val bytes = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x06054b50, bytes.getInt(size - 22))
        val index = bytes.getInt(size - 6)
        assertEquals(0x02014b50, bytes.getInt(index))
        bytes.position(index)
        return bytes.slice().order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun reject(archive: ByteArray, message: String) {
        val error = assertThrows(IllegalArgumentException::class.java) {
            Archive.prepare(archive.inputStream(), cache.root)
        }
        assertEquals(message, error.message)
        assertTrue(cache.root.listFiles().orEmpty().isEmpty())
    }

    @Test fun previewIdentifiesTheSourceAndKeepsOnlyTheStagedRecords() {
        val original = Night(start, start + HOUR, id = "record", zone = "UTC")
        val summary = ByteArrayOutputStream().also { SleepCsv.write(listOf(original), it) }.toByteArray()
        val backup = zip("manifest.json" to json.encodeToString(info.copy(records = 1)),
            "records/record.json" to json.encodeToString(Session(original)))
        val imported = original.copy(source = Source.SLEEP_AS_ANDROID, id = "saa-$start")
        for ((bytes, format, expected) in listOf(
            Triple(history.toByteArray(), SleepCsv.SLEEP_EXPORT, imported),
            Triple(zip("data/SLEEP-EXPORT.CSV" to history), "Sleep as Android ZIP · history only", imported),
            Triple(summary, "XP-Sleep CSV", original),
            Triple(backup, "XP-Sleep backup", original),
        )) {
            Archive.prepare(bytes.inputStream(), cache.root).use { batch ->
                assertEquals(format, batch.format)
                assertEquals(listOf(expected), batch.nights)
                assertEquals(Session(expected), batch.session(expected))
                assertEquals(listOf("${expected.id}.json"), batch.dir.list().orEmpty().toList())
            }
            assertTrue(cache.root.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun damagedEntriesFailBeforeThePreviewAndLeaveNoStagedFiles() {
        val sources = listOf("manifest.json" to manifest, "sleep-export.csv" to history)
        for (source in sources) {
            val original = zip(source)
            Archive.prepare(original.inputStream(), cache.root).use { batch ->
                if (source.second == manifest) assertEquals(info, batch.info)
                else assertEquals(start, batch.nights.single().start)
            }
            val invalidCrc = original.copyOf()
            val index = invalidCrc.directory()
            index.putInt(16, index.getInt(16) + 1)
            reject(invalidCrc, "Damaged backup entry.")
            val truncated = original.copyOf()
            truncated.directory().putInt(24, source.second.length - 1)
            val error = if (source.second == manifest) "Damaged backup entry." else "File exceeds the import size limit."
            reject(truncated, error)
        }
        val incomplete = zip("sleep-export.csv" to history)
        incomplete.directory().putInt(24, history.length + 1)
        reject(incomplete, "Damaged backup entry.")
    }

    @Test fun theHistorySizeLimitAppliesBeforeExtractionEvenWhenCompressed() {
        val message = "The sleep history CSV must contain data and fit within 1 GiB."
        reject(zip("sleep-export.csv" to ""), message)
        val historyZip = zip("sleep-export.csv" to history)
        historyZip.directory().putInt(24, Archive.MAX_BYTES.toInt() + 1)
        reject(historyZip, message)
        historyZip.directory().putInt(24, Archive.MAX_BYTES.toInt())
        reject(historyZip, "Damaged backup entry.")
    }

    @Test fun theZipEntryLimitCountsEvenFilesNotExtractedFromASleepExport() {
        val file = cache.newFile("sleep-export.zip")
        fun export(count: Int) {
            ZipOutputStream(file.outputStream().buffered()).use { out ->
                out.putNextEntry(ZipEntry("sleep-export.csv"))
                out.write(history.toByteArray())
                out.closeEntry()
                repeat(count - 1) { i ->
                    out.putNextEntry(ZipEntry("omitted/$i").apply {
                        method = ZipEntry.STORED
                        size = 0
                        crc = 0
                    })
                    out.closeEntry()
                }
            }
        }
        export(100_000)
        file.inputStream().use { input ->
            Archive.prepare(input, cache.root).use { batch ->
                assertEquals(start, batch.nights.single().start)
                assertEquals(listOf("saa-$start.json"), batch.dir.list().orEmpty().toList())
            }
        }
        export(100_001)
        val error = assertThrows(IllegalArgumentException::class.java) {
            file.inputStream().use { Archive.prepare(it, cache.root) }
        }
        assertEquals("Invalid number of files in this backup.", error.message)
        assertEquals(listOf(file), cache.root.listFiles().orEmpty().toList())
    }

    @Test fun aRepeatedManifestCannotSilentlyReplaceTheFirstOne() {
        val repeated = zip("manifest.json" to manifest, "manifest.jso2" to manifest)
        val index = repeated.directory()
        val second = 46 + index.getShort(28) + index.getShort(30) + index.getShort(32)
        assertEquals(0x02014b50, index.getInt(second))
        val local = index.getInt(second + 42)
        index.put(second + 46 + 12, 'n'.code.toByte())
        repeated[local + 30 + 12] = 'n'.code.toByte()
        reject(repeated, "Duplicate backup entry.")
    }
}
