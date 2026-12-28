package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.*

/** The caller can use these bytes only during the callback, including on failed reads and writes. */
private inline fun <T> withBytes(size: Int, action: (ByteArray) -> T): T {
    val bytes = ByteArray(size)
    return try { action(bytes) } finally { bytes.fill(0) }
}

@Serializable
data class BackupInfo(
    val format: String = "XP-Sleep",
    val version: Int = 1,
    val created: Long = now(),
    val records: Int,
    val preferences: Preferences,
    val alarms: List<Alarm>,
    val audio: Boolean,
) {
    fun checked(): BackupInfo = apply {
        require(format == "XP-Sleep" && version == 1) { "Unsupported backup version." }
        Archive.checkRecordCount(records)
        require(alarms.size <= 300) { "A backup can contain up to 300 regular alarms." }
        require(alarms.map { it.id }.distinct().size == alarms.size)
        preferences.checked()
        alarms.forEach { require(it.checked().kind == AlarmKind.REGULAR) }
    }
}

/** Entries are staged in private cache. Only apply() in the repository changes live data. */
class ImportBatch internal constructor(val dir: File) : Closeable {
    var format = ""
        internal set
    var info: BackupInfo? = null
        internal set
    private val entries = mutableListOf<Night>()
    private val recordings = mutableSetOf<String>()
    val nights: List<Night> get() = entries
    val clips: Set<String> get() = recordings
    private val starts = mutableSetOf<Long>()
    private val ids = mutableSetOf<String>()
    private val budget = ArchiveBudget()
    private data class StoredFile(val size: Int, val crc: Long)
    private val staged = mutableMapOf<String, StoredFile>()
    var repeated = 0
        private set

    internal fun stage(item: Session) {
        val record = item.checked().withRestEvidence()
        val n = record.night
        if (n.id in ids || n.start in starts) {
            require(info == null) { "Repeated sleep record in the backup." }
            repeated++
            return
        }
        Archive.checkRecordCount(entries.size + 1)
        ids.add(n.id)
        starts.add(n.start)
        record.events.mapNotNull { it.clip }.forEach { require(recordings.add(it)) }
        val encoded = record.encodedRecord()
        budget.include(encoded.size.toLong())
        store(File(dir, "${n.id}.json"), encoded)
        entries.add(n)
    }

    private fun store(path: File, bytes: ByteArray) {
        require(path.createNewFile()) { "Conflicting record names in this file." }
        path.writeBytes(bytes)
        staged[path.name] = StoredFile(bytes.size, CRC32().apply { update(bytes) }.value)
    }

    /** Cache files can disappear under storage pressure while the preview is open. */
    private fun <T> reviewed(file: File, consume: (ByteArray) -> T): T {
        val expected = requireNotNull(staged[file.name])
        return withBytes(expected.size) { bytes ->
            DataInputStream(file.inputStream()).use { input ->
                input.readFully(bytes)
                require(input.read() == -1 && CRC32().apply { update(bytes) }.value == expected.crc) {
                    "The import changed after review. Choose the file again."
                }
            }
            consume(bytes)
        }
    }

    fun session(night: Night): Session {
        require(night.id in ids)
        val text = reviewed(File(dir, "${night.id}.json")) { it.decodeToString(throwOnInvalidSequence = true) }
        val record = json.decodeFromString<Session>(text).checked()
        require(record.night == night) { "An entry changed after review. Choose the file again." }
        return record
    }
    internal fun stageClip(id: String, bytes: ByteArray) {
        require(Wav.valid(bytes)) { "The backup contains an invalid recording." }
        store(clip(id), bytes)
    }
    internal fun <T> recording(id: String, consume: (ByteArray) -> T): T = reviewed(clip(id), consume)
    internal fun clip(id: String): File {
        require(id.isId())
        return File(dir, "$id.wav")
    }
    override fun close() { dir.deleteRecursively() }
}

/** Both the journal and backups must be able to hold each saved record. */
internal fun Session.encodedRecord(): ByteArray {
    val encoded = json.encodeToString(this).toByteArray()
    require(encoded.size <= Archive.MAX_RECORD_BYTES) { "This entry is too large to back up." }
    return encoded
}

internal class ArchiveBudget {
    private var bytes = 0L
    private var files = 0

    fun include(size: Long) {
        require(files < Archive.MAX_FILES) { "Too many files in this backup. Try a backup without audio." }
        require(size in 1..Archive.MAX_BYTES - bytes) { "The backup is too large. Try a backup without audio." }
        files++
        bytes += size
    }
}

object Archive {
    const val MAX_RECORDS = 30_000
    const val MAX_RECORD_BYTES = 4 * 1024 * 1024
    const val MAX_BYTES = 1024L * 1024 * 1024
    internal const val MAX_CLIP_BYTES = 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 2 * 1024 * 1024
    internal const val MAX_FILES = 100_000

    internal fun checkRecordCount(count: Int) {
        require(count in 0..MAX_RECORDS) { "A file can contain up to 30,000 sleep records." }
    }

    fun write(
        output: OutputStream, info: BackupInfo, records: Sequence<Session>, audioFile: (String) -> File,
    ) {
        info.checked()
        ZipOutputStream(output.buffered()).use { zip ->
            val budget = ArchiveBudget()
            fun entry(name: String, data: ByteArray) {
                budget.include(data.size.toLong())
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
            val manifest = json.encodeToString(info).toByteArray()
            require(manifest.size <= MAX_MANIFEST_BYTES) { "The alarm schedule is too large to back up." }
            entry("manifest.json", manifest)
            val starts = mutableSetOf<Long>()
            records.forEach { original ->
                val record = if (info.audio) original else original.withoutClips()
                val bytes = record.checked().encodedRecord()
                require(starts.add(record.night.start)) { "Two entries have the same start time." }
                entry("records/${record.night.id}.json", bytes)
                record.events.mapNotNull { it.clip }.forEach { id ->
                    Wav.read(audioFile(id)) { entry("clips/$id.wav", it) }
                }
            }
            require(starts.size == info.records) { "History changed. Export again." }
        }
    }

    fun prepare(input: InputStream, cache: File, requireZip: Boolean = false): ImportBatch {
        val dir = File(cache, "import-${newId()}")
        check(dir.mkdirs()) { "Can’t create temporary storage." }
        val batch = ImportBatch(dir)
        try {
            val stream = input.buffered()
            stream.mark(4)
            val zipped = stream.read() == 'P'.code && stream.read() == 'K'.code
            stream.reset()
            require(zipped || !requireZip) { "This file has no backup archive." }
            if (zipped) {
                val source = File(dir, "archive.zip")
                source.outputStream().use { stream.copyBounded(it, MAX_BYTES + 16 * 1024 * 1024) }
                ZipFile(source).use { archive ->
                    require(archive.size() in 1..MAX_FILES) { "Invalid number of files in this backup." }
                    if (!requireZip && archive.getEntry("manifest.json") == null) readSleepExport(archive, batch)
                    else {
                        readZip(archive, batch)
                        batch.format = "XP-Sleep backup"
                    }
                }
                source.delete()
            } else {
                batch.format = SleepCsv.read(stream, batch::stage)
                require(batch.nights.isNotEmpty()) { "No sleep records found." }
            }
            return batch
        } catch (failure: Throwable) {
            batch.close()
            throw failure
        }
    }

    /** Read only sleep history. Other apps' settings, alarms and recordings are never extracted. */
    private fun readSleepExport(archive: ZipFile, batch: ImportBatch) {
        val entry = requireNotNull(archive.entries().asSequence().singleOrNull {
            it.name.substringAfterLast('/').equals("sleep-export.csv", ignoreCase = true)
        }) { "Choose an XP-Sleep backup or a ZIP containing one sleep-export.csv." }
        require(entry.size in 1..MAX_BYTES) { "The sleep history CSV must contain data and fit within 1 GiB." }
        val csv = File(batch.dir, "sleep-export.csv")
        csv.outputStream().use { archive.extract(entry, it) }
        val format = csv.inputStream().use { SleepCsv.read(it, batch::stage) }
        require(format == SleepCsv.SLEEP_EXPORT) {
            "This ZIP needs a Sleep as Android history file."
        }
        csv.delete()
        batch.format = "Sleep as Android ZIP · history only"
    }

    private fun readZip(archive: ZipFile, batch: ImportBatch) {
        val budget = ArchiveBudget()
        val found = mutableSetOf<String>()
        fun <T> read(entry: ZipEntry, limit: Int, consume: (ByteArray) -> T): T {
            require(entry.size in 1..limit.toLong() && !entry.isDirectory)
            budget.include(entry.size)
            return withBytes(entry.size.toInt()) { bytes ->
                val crc = CRC32()
                DataInputStream(CheckedInputStream(archive.getInputStream(entry), crc)).use { input ->
                    input.readFully(bytes)
                    require(input.read() == -1 && crc.value == entry.crc) { "Damaged backup entry." }
                }
                consume(bytes)
            }
        }
        val manifest = requireNotNull(archive.getEntry("manifest.json")) { "This ZIP has no XP-Sleep manifest." }
        val info = read(manifest, MAX_MANIFEST_BYTES) {
            json.decodeFromString<BackupInfo>(it.decodeToString(throwOnInvalidSequence = true)).checked()
        }
        batch.info = info
        val names = mutableSetOf<String>()
        for (entry in archive.entries()) {
            val name = entry.name
            require(names.add(name)) { "Duplicate backup entry." }
            when {
                name == "manifest.json" -> Unit
                name.startsWith("records/") -> {
                    val item = read(entry, MAX_RECORD_BYTES) {
                        json.decodeFromString<Session>(it.decodeToString(throwOnInvalidSequence = true))
                    }
                    require(name == "records/${item.night.id}.json")
                    batch.stage(item)
                }
                name.startsWith("clips/") -> {
                    val id = name.removePrefix("clips/").removeSuffix(".wav")
                    // Canonical names are unique because the archive entry check above rejects duplicates.
                    require(info.audio && id.isId() && name == "clips/$id.wav")
                    read(entry, MAX_CLIP_BYTES) { batch.stageClip(id, it) }
                    found += id
                }
                else -> throw IllegalArgumentException("Unexpected file in this backup.")
            }
        }
        require(info.records == batch.nights.size && found == batch.clips) { "The backup is missing records or clips." }
    }

    private fun ZipFile.extract(entry: ZipEntry, output: OutputStream) {
        val crc = CRC32()
        val length = CheckedInputStream(getInputStream(entry), crc).use { it.copyBounded(output, entry.size) }
        require(length == entry.size && crc.value == entry.crc) { "Damaged backup entry." }
    }

    private fun InputStream.copyBounded(output: OutputStream, max: Long): Long {
        return withBytes(32_768) { buf ->
            var size = 0L
            while (true) {
                val count = read(buf)
                if (count == -1) break
                size += count
                require(size <= max) { "File exceeds the import size limit." }
                output.write(buf, 0, count)
            }
            size
        }
    }
}

object Wav {
    private fun header(size: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + size); put("WAVEfmt ".toByteArray())
        putInt(16); putShort(1); putShort(1); putInt(16_000); putInt(32_000)
        putShort(2); putShort(16); put("data".toByteArray()); putInt(size)
    }.array()

    fun valid(bytes: ByteArray) = bytes.size > 44 && bytes.size % 2 == 0 &&
        bytes.copyOfRange(0, 44).contentEquals(header(bytes.size - 44))

    fun <T> read(file: File, consume: (ByteArray) -> T): T {
        val size = file.length()
        require(size in 46L..Archive.MAX_CLIP_BYTES.toLong()) { "A clip is missing. Try a backup without audio." }
        return withBytes(size.toInt()) { bytes ->
            DataInputStream(file.inputStream()).use { input ->
                input.readFully(bytes)
                require(input.read() == -1 && valid(bytes)) { "A recording is damaged. Try a backup without audio." }
            }
            consume(bytes)
        }
    }

    fun save(file: File, pcm: ShortArray) {
        file.outputStream().use { out ->
            val size = Math.multiplyExact(pcm.size, 2)
            out.write(header(size))
            withBytes(size) { data ->
                ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm)
                out.write(data)
            }
        }
    }
}
