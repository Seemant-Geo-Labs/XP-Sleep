package com.seemantgeolabs.xpsleep.core

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveLimitsTest {
    private val cache = Files.createTempDirectory("xp-bounds").toFile()
    private val info = BackupInfo(records = 1, preferences = Preferences(), alarms = emptyList(), audio = true)
    private val single = Session(Night(1000, 61_000, id = "single"))
    private val manifest = "manifest.json" to json.encodeToString(info).toByteArray()
    private val record = "records/single.json" to single.encodedRecord()
    private val clip = File(cache, "sound.wav")

    @After fun cleanup() {
        assertTrue(cache.deleteRecursively())
    }

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, contents) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(contents)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun rejected(bytes: ByteArray) {
        val initial = cache.listFiles().orEmpty().toSet()
        invalid { Archive.prepare(bytes.inputStream(), cache) }
        assertEquals(initial, cache.listFiles().orEmpty().toSet())
    }

    private fun backup(vararg items: Session): ByteArray {
        val out = ByteArrayOutputStream()
        Archive.write(out, info.copy(records = items.size), items.asSequence()) { clip }
        return out.toByteArray()
    }

    @Test fun budgetsAcceptTheLastByteAndFileButNeverWrapOrSpendOnFailedChecks() {
        val budget = ArchiveBudget()
        for (bad in listOf(0L, -1L, Long.MAX_VALUE, Archive.MAX_BYTES + 1)) invalid { budget.include(bad) }
        budget.include(Archive.MAX_BYTES - 1)
        invalid { budget.include(2) }
        budget.include(1)
        invalid { budget.include(1) }
        ArchiveBudget().include(Archive.MAX_BYTES)
        val files = ArchiveBudget()
        repeat(Archive.MAX_FILES) { files.include(1) }
        invalid { files.include(1) }
    }

    @Test fun emptyFilesAndSummaryHeadersAloneCannotCreateAnEmptyRestore() {
        rejected(zip())
        rejected(zip("sleep-export.csv" to byteArrayOf()))
        val summary = ByteArrayOutputStream()
        SleepCsv.write(emptyList(), summary)
        rejected(summary.toByteArray())
        val out = ByteArrayOutputStream()
        Archive.write(out.buffered(), info.copy(records = 0), emptySequence()) { error("No audio expected") }
        Archive.prepare(out.toByteArray().inputStream().buffered(), cache, requireZip = true).use {
            assertTrue(it.nights.isEmpty())
            assertEquals(info.copy(records = 0), it.info)
        }
    }

    @Test fun onlyRegularAlarmsCanEnterABackupAndTheManifestHasABoundedSize() {
        val alarms = List(300) { Alarm(id = "alarm$it", days = 127) }
        info.copy(records = Archive.MAX_RECORDS, alarms = alarms).checked()
        info.copy(records = 0).checked()
        invalid { info.copy(alarms = alarms + Alarm()).checked() }
        for (kind in AlarmKind.entries.filterNot { it == AlarmKind.REGULAR }) {
            invalid { info.copy(alarms = listOf(Alarm(kind = kind, fixed = 1))).checked() }
        }
        val large = info.copy(alarms = alarms.map { it.copy(audioUri = "content://music/" + "अ".repeat(2020),
            token = "x".repeat(128), title = "奏".repeat(80),
            repeat = RepeatRule(exceptions = (0L..59L).associateWith { null })) })
        assertTrue(json.encodeToString(large.checked()).toByteArray().size > 2 * 1024 * 1024)
        invalid { Archive.write(ByteArrayOutputStream(), large, sequenceOf(single)) { clip } }
        rejected(zip("manifest.json" to ByteArray(2 * 1024 * 1024 + 1)))
        rejected(zip(manifest, record.first to ByteArray(Archive.MAX_RECORD_BYTES + 1)))
        rejected(zip(manifest, record, "clips/a.wav" to ByteArray(1024 * 1024 + 1)))
    }

    @Test fun recordAndAlarmCountsIncludeTheirUpperLimitsAndExplainOversizedFiles() {
        assertEquals(30_000, Archive.MAX_RECORDS)
        Archive.checkRecordCount(0)
        Archive.checkRecordCount(30_000)
        for (count in listOf(-1, 30_001, Int.MAX_VALUE)) {
            val error = assertThrows(IllegalArgumentException::class.java) { info.copy(records = count).checked() }
            assertEquals("A file can contain up to 30,000 sleep records.", error.message)
        }
        val alarms = List(301) { Alarm(id = "test$it") }
        assertEquals(300, info.copy(alarms = alarms.take(300)).checked().alarms.size)
        val error = assertThrows(IllegalArgumentException::class.java) { info.copy(alarms = alarms).checked() }
        assertEquals("A backup can contain up to 300 regular alarms.", error.message)
    }

    @Test fun aScheduleAtTheManifestByteLimitSurvivesBackupAndRestore() {
        val limit = 2 * 1024 * 1024
        val alarms = List(300) { Alarm(id = "alarm$it", tone = Tone.LOCAL, audioUri = "content://music/") }
        val base = info.copy(alarms = alarms)
        val remaining = limit - json.encodeToString(base).toByteArray().size
        val sized = base.copy(alarms = alarms.mapIndexed { index, alarm ->
            val bytes = remaining / alarms.size + if (index < remaining % alarms.size) 1 else 0
            alarm.copy(audioUri = alarm.audioUri + "曲".repeat(bytes / 3) + "a".repeat(bytes % 3))
        })
        fun write(schedule: BackupInfo): ByteArray {
            val out = ByteArrayOutputStream()
            Archive.write(out, schedule, sequenceOf(single)) { error("No audio clips") }
            return out.toByteArray()
        }
        assertEquals(limit, json.encodeToString(sized.checked()).toByteArray().size)
        Archive.prepare(write(sized).inputStream(), cache).use { batch ->
            assertEquals(sized, batch.info)
            assertEquals(single, batch.session(single.night))
        }
        val extra = sized.alarms.first().let { it.copy(audioUri = it.audioUri + "a") }
        val over = sized.copy(alarms = listOf(extra) + sized.alarms.drop(1))
        assertEquals(limit + 1, json.encodeToString(over.checked()).toByteArray().size)
        val error = assertThrows(IllegalArgumentException::class.java) { write(over) }
        assertEquals("The alarm schedule is too large to back up.", error.message)
    }

    @Test fun matchingRecordSizesUseTheActualUtf8BytesInBothDirections() {
        val base = single.copy(events = List(MAX_EVENTS) { Event(1100L, EventType.NOTE) })
        val remaining = Archive.MAX_RECORD_BYTES - base.encodedRecord().size
        val perEvent = remaining / MAX_EVENTS
        fun filled(extra: Int): Session {
            val tail = remaining % MAX_EVENTS + extra
            return base.copy(events = base.events.mapIndexed { i, event ->
                val bytes = perEvent + if (i < tail) 1 else 0
                event.copy(note = "ए".repeat(bytes / 3) + "x".repeat(bytes % 3))
            })
        }
        val maximum = filled(0).checked()
        assertEquals(Archive.MAX_RECORD_BYTES, maximum.encodedRecord().size)
        Archive.prepare(backup(maximum).inputStream(), cache).use {
            assertEquals(maximum, it.session(maximum.night))
        }
        val tooLarge = filled(1).checked()
        invalid { backup(tooLarge) }
        invalid { ImportBatch(cache).stage(tooLarge) }
    }

    @Test fun aBackupCannotContainRepeatedStartsOrShareARecordingBetweenEntries() {
        val same = single.copy(night = single.night.copy(id = "other"))
        invalid { backup(single, same) }
        val two = "manifest.json" to json.encodeToString(info.copy(records = 2)).toByteArray()
        rejected(zip(two, record, "records/other.json" to same.encodedRecord()))
        val audio = single.copy(night = single.night.copy(clipCount = 1), events = listOf(Event(2000, EventType.NOISE, clip = "a")))
        val other = audio.copy(night = audio.night.copy(id = "other", start = 1500, end = 61_500)).checked()
        val first = record.first to audio.encodedRecord()
        rejected(zip(two, first, "records/other.json" to other.encodedRecord()))
        rejected(zip(manifest, first))
        rejected(zip(manifest, record, "clips/invalid name.wav" to ByteArray(80)))
        rejected(zip(manifest, record, "clips/a" to ByteArray(80)))
        rejected(zip(manifest, record, "records/empty/" to single.encodedRecord()))
        val plain = "manifest.json" to json.encodeToString(info.copy(audio = false)).toByteArray()
        rejected(zip(plain, first, "clips/a.wav" to ByteArray(80)))
        Wav.save(clip, ShortArray(100))
        rejected(zip(manifest, record, "clips/a.wav" to clip.readBytes()))
    }

    @Test fun clipSizeAndPcmLayoutAreValidatedBeforeAndAfterWriting() {
        val audio = single.copy(night = single.night.copy(clipCount = 1), events = listOf(Event(2000, EventType.NOISE, clip = "a")))
        for (count in listOf(1, (1024 * 1024 - 44) / 2)) {
            Wav.save(clip, ShortArray(count) { it.toShort() })
            val original = clip.readBytes()
            assertTrue(Wav.valid(original))
            Archive.prepare(backup(audio).inputStream(), cache).use {
                assertArrayEquals(original, it.clip("a").readBytes())
                assertEquals(audio, it.session(audio.night))
                invalid { it.clip("../a") }
            }
            for (i in 0..43) {
                val before = original[i]
                original[i] = (before + 1).toByte()
                assertFalse("Header offset $i", Wav.valid(original))
                original[i] = before
            }
        }
        Wav.save(clip, ShortArray((1024 * 1024 - 44) / 2 + 1))
        invalid { backup(audio) }
        Wav.save(clip, ShortArray(0))
        assertFalse(Wav.valid(clip.readBytes()))
        invalid { backup(audio) }
    }

    @Test fun recordingsAreStandardLittleEndianMonoPcmFromTheFirstToTheLastSample() {
        val pcm = shortArrayOf(Short.MIN_VALUE, -1, 0, Short.MAX_VALUE)
        val expected = "RIFF".toByteArray() + byteArrayOf(44, 0, 0, 0) + "WAVEfmt ".toByteArray() +
            byteArrayOf(16, 0, 0, 0, 1, 0, 1, 0, -128, 62, 0, 0, 0, 125, 0, 0, 2, 0, 16, 0) +
            "data".toByteArray() + byteArrayOf(8, 0, 0, 0, 0, -128, -1, -1, 0, 0, -1, 127)
        Wav.save(clip, pcm)
        assertArrayEquals(expected, clip.readBytes())
        Wav.read(clip) { assertArrayEquals(expected, it) }
        assertFalse(Wav.valid(expected.copyOf(expected.size - 1)))
        assertFalse(Wav.valid(expected + byteArrayOf(0, 0)))
    }

    @Test fun aRecordingThatGrowsAfterTheSizeCheckCannotBeExportedAsAPartialClip() {
        Wav.save(clip, shortArrayOf(72, 43))
        val checkedSize = clip.length()
        val changed = object : File(clip.path) {
            override fun length() = checkedSize
        }
        clip.appendBytes(byteArrayOf(24, 1))
        assertTrue(Wav.valid(clip.readBytes().copyOf(checkedSize.toInt())))
        invalid { Wav.read(changed) { fail("Exported only the original prefix.") } }
        assertEquals(checkedSize + 2, clip.length())
    }

    @Test fun reviewedEntriesCannotChangeIdentityBeforeRestore() {
        Archive.prepare(backup(single).inputStream(), cache).use { batch ->
            invalid { batch.session(single.night.copy(id = "other")) }
            invalid { batch.session(single.night.copy(start = 999)) }
            val path = File(batch.dir, "single.json")
            path.writeBytes(single.copy(night = single.night.copy(note = "changed")).encodedRecord())
            invalid { batch.session(single.night) }
        }
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        File(cache, "single.json").writeText("previous")
        invalid { ImportBatch(cache).stage(single) }
        assertEquals("previous", File(cache, "single.json").readText())
    }

    @Test fun stagingChecksTheWholeReviewedTimelineAndRecordingBeforeCopying() {
        val event = Event(2000, EventType.NOISE, note = "abc", clip = "example")
        val audio = single.copy(night = single.night.copy(clipCount = 1), events = listOf(event))
        Wav.save(clip, shortArrayOf(100, -100))
        val original = clip.readBytes()
        Archive.prepare(backup(audio).inputStream(), cache).use { batch ->
            batch.recording("example") { assertArrayEquals(original, it) }
            invalid { batch.recording("missing") { fail() } }
            val staged = batch.clip("example")
            Wav.save(staged, shortArrayOf(101, -100))
            invalid { batch.recording("example") { fail() } }
            staged.writeBytes(original + 0)
            invalid { batch.recording("example") { fail() } }
            staged.writeBytes(original.copyOf(45))
            assertThrows(IOException::class.java) { batch.recording("example") { fail() } }
            val changed = audio.copy(events = listOf(event.copy(note = "def")))
            File(batch.dir, "single.json").writeBytes(changed.encodedRecord())
            invalid { batch.session(audio.night) }
        }
        assertArrayEquals(arrayOf("sound.wav"), cache.list())
    }

    @Test fun recordingBuffersAreClearedAfterSuccessfulAndFailedConsumers() {
        val event = Event(2000, EventType.NOISE, clip = "sound")
        val audio = single.copy(night = single.night.copy(clipCount = 1), events = listOf(event))
        val pcm = shortArrayOf(-16_384, 777, Short.MAX_VALUE)
        Wav.save(clip, pcm)
        val original = clip.readBytes()
        assertArrayEquals(shortArrayOf(-16_384, 777, Short.MAX_VALUE), pcm)
        Archive.prepare(backup(audio).inputStream(), cache).use { batch ->
            fun verify(read: ((ByteArray) -> Unit) -> Unit) {
                lateinit var retained: ByteArray
                read {
                    retained = it
                    assertArrayEquals(original, it)
                }
                assertArrayEquals(ByteArray(original.size), retained)
                assertThrows(IOException::class.java) {
                    read {
                        retained = it
                        assertArrayEquals(original, it)
                        throw IOException("Synthetic export failure")
                    }
                }
                assertArrayEquals(ByteArray(original.size), retained)
            }
            verify { Wav.read(clip, it) }
            verify { batch.recording("sound", it) }
            assertArrayEquals(original, batch.clip("sound").readBytes())
        }
        assertArrayEquals(original, clip.readBytes())
    }

    @Test fun incompleteOrUnwritableFilesNeverBecomeAReviewedImport() {
        rejected(zip())
        val csv = ByteArrayOutputStream()
        SleepCsv.write(listOf(single.night), csv)
        rejected(zip("sleep-export.csv" to csv.toByteArray()))
        rejected(csv.toString("UTF-8").substringBefore("\r\n").toByteArray())
        rejected("Plain text".toByteArray())
        val bad = zip(manifest, record.first to byteArrayOf(0xC3.toByte(), 0x28))
        assertThrows(IOException::class.java) { Archive.prepare(bad.inputStream(), cache) }
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        val file = File(cache, "file").apply { writeText("existing") }
        assertThrows(IllegalStateException::class.java) { Archive.prepare(bad.inputStream(), file) }
        assertEquals("existing", file.readText())
        val unavailable = object : OutputStream() {
            override fun write(value: Int) = throw IOException("Storage full")
        }
        assertThrows(IOException::class.java) { Archive.write(unavailable, info, sequenceOf(single)) { clip } }
        assertThrows(IOException::class.java) { SleepCsv.write(listOf(single.night), unavailable) }
    }
}
