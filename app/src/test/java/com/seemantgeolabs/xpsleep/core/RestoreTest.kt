package com.seemantgeolabs.xpsleep.core

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class RestoreTest {
    private val cache = Files.createTempDirectory("xpsleep-transfer").toFile()
    private val alarm = Alarm(days = 127, repeat = RepeatRule(20500), options = WakeOptions(smartStart = true))
    private val settings = Preferences(sonar = true, noise = true, nudge = true, clips = true,
        bleAddress = "01:23:45:67:89:AB", bleName = "Test", autoTrack = true, autoSound = true,
        lucidMin = 180, alarmDefaults = alarm)
    private val master = BackupInfo(records = 1, preferences = settings, alarms = listOf(alarm), audio = true)
    private val item = Session(Night(1000L, 5000L, note = "Private example"))
    private val password = "an example passphrase ☾".toCharArray()
    private val clip = File(cache, "sample.wav")

    @Before fun before() {
        assertTrue(cache.isDirectory)
    }

    @After fun clear() {
        assertTrue(cache.deleteRecursively())
    }

    @Test fun consentIsSpecificAndOptInWhenRestoring() {
        val restore = RestoreOptions(preferences = true, alarms = true)
        val safe = restore.restoredPreferences(settings).checked()
        assertFalse(safe.usesMic)
        assertFalse(safe.clips || safe.nudge || safe.sonar || safe.noise)
        assertEquals("", safe.bleAddress)
        assertEquals("", safe.bleName)
        assertFalse(safe.autoTrack || safe.autoSound || safe.alarmDefaults.options.smartStart)
        assertEquals(0, safe.lucidMin)
        assertEquals(listOf(alarm.copy(options = WakeOptions())), restore.restoredAlarms(master.alarms))
        val microphone = restore.copy(sensors = true)
        assertEquals(settings.copy(clips = false), microphone.copy(automation = true).restoredPreferences(settings))
        val all = microphone.copy(recordClips = true, automation = true)
        assertEquals(settings, all.restoredPreferences(settings))
        assertTrue(all.restoredPreferences(settings).autoSound)
        assertFalse(microphone.restoredPreferences(settings).autoSound)
        assertEquals(master.alarms, all.restoredAlarms(master.alarms))
        assertFalse(all.restoredPreferences(settings.copy(clips = false)).clips)
        assertThrows(IllegalArgumentException::class.java) { RestoreOptions().restoredAlarms(master.alarms) }
        assertThrows(IllegalArgumentException::class.java) { RestoreOptions().restoredPreferences(settings) }
    }

    @Test fun matchRequiresAnIdenticalIdAndStartOnlyForZips() {
        val first = item.night
        val duplicate = Night(2000, 4000)
        val conflict = Night(3000, 5000)
        val addition = Night(4000, 6000)
        val existing = listOf(first.copy(note = "Edited", clipCount = 3), duplicate.copy(start = 1900, clipCount = 4),
            conflict.copy(id = newId(), clipCount = 7))
        val options = RestoreOptions(replaceMatches = true)
        val batch = ImportBatch(cache)
        listOf(first, duplicate, conflict, addition, addition).forEach { batch.stage(Session(it)) }
        val csv = RestorePlan(existing, batch)
        assertEquals(4, csv.conflicts)
        assertEquals(listOf(addition), csv.pending(options))
        assertTrue(csv.matches.isEmpty())
        assertEquals(0, csv.localClips)
        batch.info = master
        val zip = RestorePlan(existing, batch)
        assertEquals(3, zip.conflicts)
        assertEquals(listOf(first), zip.matches)
        assertEquals(3, zip.localClips)
        assertEquals(listOf(addition), zip.additions)
        assertEquals(listOf(addition), zip.pending(RestoreOptions()))
        assertEquals(listOf(addition, first), zip.pending(options))
    }

    @Test fun skippedCsvEntryDoesNotReserveTheIdOfALaterEntry() {
        val batch = ImportBatch(cache)
        batch.stage(item)
        batch.stage(item.copy(night = item.night.copy(id = "second")))
        batch.stage(Session(Night(6000, 8000, id = "second")))
        assertEquals(1, batch.repeated)
        assertEquals(2, batch.nights.size)
        assertEquals(6000L, batch.nights.last().start)
    }

    @Test fun passphraseBackupIncludesMultipleStreamingSegmentsAndCleansUp() {
        val random = Random(123)
        Wav.save(clip, ShortArray(300_000) { random.nextInt().toShort() })
        val session = item.copy(night = item.night.copy(clipCount = 2), events = listOf(
            Event(2000, EventType.NOISE, clip = "clipA"), Event(3000, EventType.SNORE, clip = "clipB")))
        val out = ByteArrayOutputStream()
        ProtectedBackup.write(out, password) { Archive.write(it, master, sequenceOf(session)) { clip } }
        val data = out.toByteArray()
        assertTrue(data.size > 1 shl 20)
        val src = data.inputStream().buffered()
        assertTrue(ProtectedBackup.matches(src))
        assertTrue(ProtectedBackup.matches(src))
        ProtectedBackup.prepare(src, cache, password).use {
            assertEquals(master, it.info)
            assertEquals(session, it.session(session.night))
            assertEquals(setOf("clipA", "clipB"), it.clips)
            assertArrayEquals(clip.readBytes(), it.clip("clipB").readBytes())
        }
        assertArrayEquals(arrayOf("sample.wav"), cache.list())
    }

    @Test fun eachExportUsesAFreshSaltAndClosesItsStreamEvenOnFailure() {
        val version = "XP-SLEEP/1\n".toByteArray()
        fun export(): ByteArray {
            val out = ClosingOutput()
            ProtectedBackup.write(out, password) { Archive.write(it, master, sequenceOf(item)) { clip } }
            assertTrue(out.closed)
            val contents = out.toByteArray()
            assertArrayEquals(version, contents.copyOf(version.size))
            val input = object : ByteArrayInputStream(contents) {
                var closed = false
                override fun close() { closed = true; super.close() }
            }
            ProtectedBackup.prepare(input, cache, password).use { assertEquals(item, it.session(item.night)) }
            assertTrue(input.closed)
            return contents.copyOfRange(version.size, version.size + 16)
        }
        assertFalse(export().contentEquals(export()))
        val out = ClosingOutput()
        val failure = IOException("No space left")
        assertSame(failure, assertThrows(IOException::class.java) {
            ProtectedBackup.write(out, password) { throw failure }
        })
        assertTrue(out.closed)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    private class ClosingOutput : ByteArrayOutputStream() {
        var closed = false
        override fun close() { closed = true; super.close() }
    }

    @Test fun openingAShortLegacyPassphraseChecksTheFileAndReleasesIt() {
        val out = ByteArrayOutputStream()
        ProtectedBackup.write(out, password) { Archive.write(it, master, sequenceOf(item)) { clip } }
        val source = out.toByteArray().inputStream()
        val error = assertThrows(IllegalArgumentException::class.java) {
            ProtectedBackup.prepare(source, cache, charArrayOf('x'))
        }
        assertTrue(error.cause is IOException)
        assertEquals(0, source.available())
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test fun passwordFailureAndTruncationDoNotReturnPartialEntries() {
        val out = ByteArrayOutputStream()
        ProtectedBackup.write(out, password) { Archive.write(it, master, sequenceOf(item)) { clip } }
        val bytes = out.toByteArray()
        assertFalse(ProtectedBackup.matches("PK".byteInputStream().buffered()))
        assertFalse(ProtectedBackup.matches(byteArrayOf().inputStream().buffered()))
        assertThrows(IllegalArgumentException::class.java) { ProtectedBackup.prepare(bytes.inputStream(), cache, "other".toCharArray()) }
        assertThrows(IllegalArgumentException::class.java) { ProtectedBackup.prepare(bytes.inputStream(), cache, charArrayOf()) }
        assertThrows(IllegalArgumentException::class.java) { ProtectedBackup.prepare(bytes.copyOf(bytes.size - 5).inputStream(), cache, password) }
        assertThrows(IllegalArgumentException::class.java) { ProtectedBackup.prepare("Plain document".byteInputStream(), cache, password) }
        assertThrows(IllegalArgumentException::class.java) { ProtectedBackup.prepare(bytes.inputStream(), cache, CharArray(257)) }
        for (invalid in listOf("x".repeat(11), "x".repeat(257), " ".repeat(12))) {
            assertThrows(IllegalArgumentException::class.java) { ProtectedBackup.write(out, invalid.toCharArray()) { fail() } }
        }
        for (size in listOf(12, 256)) {
            val text = "a".repeat(size).toCharArray()
            val encrypted = ByteArrayOutputStream()
            ProtectedBackup.write(encrypted, text) { Archive.write(it, master, sequenceOf(item)) { clip } }
            ProtectedBackup.prepare(encrypted.toByteArray().inputStream(), cache, text).use { assertEquals(master, it.info) }
        }
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test fun zipValidationRejectsDamagedIncompleteOrUnsupportedContents() {
        val manifest = "manifest.json" to json.encodeToString(master)
        val record = "records/${item.night.id}.json" to json.encodeToString(item)
        invalidZip(record)
        invalidZip(manifest)
        invalidZip(manifest, "unexpected" to "test")
        invalidZip(manifest, "records/bad.json" to record.second)
        invalidZip(manifest, record, "clips/missing.wav" to "RIFF")
        invalidZip(manifest, record, "clips/clip.bin" to "snd")
        invalidZip(manifest, record, "clips/a.wav" to "")
        invalidZip("manifest.json" to json.encodeToString(master.copy(version = 2)))
        invalidZip("manifest.json" to json.encodeToString(master.copy(records = -1)))
        invalidZip("manifest.json" to json.encodeToString(master.copy(records = 30_001)))
        invalidZip("manifest.json" to json.encodeToString(master.copy(alarms = listOf(alarm, alarm))))
        invalidZip("manifest.json" to json.encodeToString(master.copy(format = "other")))
        assertThrows(IllegalArgumentException::class.java) { Archive.prepare("plain".byteInputStream(), cache, requireZip = true) }
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test fun sleepExportArchiveReadsOnlyTheHistoryAndSkipsRepeatedRows() {
        val header = "Id,Tz,From,To,Hours,Comment\r\n"
        val data = "0,Asia/Kolkata,27.12.2026 23:00,28.12.2026 7:00,7.65,\"Tea, #book\"\r\n"
        val csv = header + data + header + data
        for (name in listOf("sleep-export.csv", "folder/sleep-export.csv")) {
            val input = archive(name to csv, "alarms.xml" to "unused", "preferences.xml" to "unused")
            Archive.prepare(input, cache).use { batch ->
                assertEquals("Sleep as Android ZIP · history only", batch.format)
                assertNull(batch.info)
                assertTrue(batch.clips.isEmpty())
                assertEquals(1, batch.repeated)
                val night = batch.nights.single()
                assertEquals(Source.SLEEP_AS_ANDROID, night.source)
                assertEquals(listOf("book"), night.tags)
                assertEquals(night, batch.session(night).night)
                assertEquals(listOf("${night.id}.json"), batch.dir.list()?.toList())
            }
        }
        invalidZip("sleep-export.csv" to csv, "other/sleep-export.csv" to csv)
        invalidZip("sleep-export.csv" to "")
        invalidZip("sleep-export.csv" to "not a sleep record")
        invalidZip("unrelated.csv" to csv)
        invalidZip("sleep-export.csv" to csv, "manifest.json" to "corrupt")
        assertThrows(IllegalArgumentException::class.java) {
            Archive.prepare(archive("sleep-export.csv" to csv), cache, requireZip = true)
        }
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    private fun archive(vararg entries: Pair<String, String>): java.io.InputStream {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { file ->
            for ((name, text) in entries) {
                file.putNextEntry(ZipEntry(name))
                file.write(text.toByteArray())
                file.closeEntry()
            }
        }
        return zip.toByteArray().inputStream()
    }

    private fun invalidZip(vararg entries: Pair<String, String>) {
        assertThrows(IllegalArgumentException::class.java) { Archive.prepare(archive(*entries), cache) }
    }

    @Test fun audioFreeArchiveDropsReferencesAndInvalidAudioFailsExport() {
        val session = item.copy(night = item.night.copy(clipCount = 1), events = listOf(Event(2000, EventType.TALK, clip = "a")))
        val output = ByteArrayOutputStream()
        Archive.write(output, master.copy(audio = false), sequenceOf(session)) { error("should not access files") }
        Archive.prepare(output.toByteArray().inputStream(), cache).use { result ->
            assertTrue(result.clips.isEmpty())
            assertEquals(session.withoutClips(), result.session(item.night))
        }
        clip.writeBytes(ByteArray(46))
        assertThrows(IllegalArgumentException::class.java) { Archive.write(output, master, sequenceOf(session)) { clip } }
        clip.delete()
        assertThrows(IllegalArgumentException::class.java) { Archive.write(output, master, sequenceOf(session)) { clip } }
        assertThrows(IllegalArgumentException::class.java) { Archive.write(output, master, emptySequence()) { clip } }
        Wav.save(clip, shortArrayOf(-1))
        assertTrue(Wav.valid(clip.readBytes()))
        assertFalse(Wav.valid(ByteArray(44)))
        assertFalse(Wav.valid(ByteArray(45)))
    }
}
