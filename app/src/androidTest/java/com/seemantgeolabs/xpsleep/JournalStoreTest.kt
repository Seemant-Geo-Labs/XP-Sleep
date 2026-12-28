package com.seemantgeolabs.xpsleep

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.SleepStore
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class JournalStoreTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "db-${newId()}").apply { mkdirs() }
    private val isolated = object : ContextWrapper(context) {
        override fun getDatabasePath(name: String) = File(root, name)
        override fun getFilesDir() = root
        override fun getCacheDir() = root
    }
    private val store = SleepStore(isolated)
    private val start = now() - 35 * DAY
    private val run = Running(start, Preferences())
    private val samples = (0..7).map { Sample(start + it * MINUTE, 60, Phase.STILL, movement = 4) }
    private val first = newId()
    private val last = newId()
    private val events = listOf(
        Event(start + MINUTE, EventType.SNORE, clip = first), Event(start + 5 * MINUTE, EventType.TALK, clip = last),
    )
    private val data = Analysis.finish(run, start + 8 * MINUTE, samples, events)
    private val wave = ShortArray(400) { it.toShort() }
    private lateinit var before: List<Night>
    private lateinit var files: Set<File>

    @Before fun prepare() {
        val initial = store.open()
        require(initial.active == null && initial.history.isEmpty())
        before = initial.history
        files = recordings()
        Wav.save(store.clip(first), wave)
        Wav.save(store.clip(last), wave.reversedArray())
    }

    @After fun cleanup() {
        try {
            if (!::before.isInitialized) return
            if (store.state.value.active?.id == run.id) store.end(run.id, null)
            store.state.value.history.forEach { store.delete(it.id) }
            store.clip(first).delete()
            store.clip(last).delete()
            assertEquals(before, store.state.value.history)
            assertEquals(files, recordings())
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    private fun recordings() = File(root, "clips").listFiles().orEmpty().toSet()

    @Test fun olderPauseOnlyRecordsLoseTheirScoreWithoutRewritingTheTimelineOrRecordings() {
        val original = data.copy(
            night = data.night.copy(sleepSec = 0, latencySec = null, awakeCount = 0, note = "Original", ratedZero = true),
            samples = samples.map { it.copy(phase = Phase.PAUSED, movement = null) },
        )
        val expected = original.copy(night = original.night.copy(awakeCount = null))
        val awakeAt = start - DAY
        val awake = Analysis.finish(Running(awakeAt, Preferences()), awakeAt + MINUTE,
            listOf(Sample(awakeAt, 60, Phase.AWAKE)), emptyList())
        val manual = Session(Night(start - 2 * DAY, start - 2 * DAY + HOUR))
        for (item in listOf(original, awake, manual)) store.save(item)
        val db = store.writableDatabase
        db.execSQL("DELETE FROM state WHERE k='restEvidence'")
        db.execSQL("UPDATE nights SET summary=? WHERE id=?", arrayOf(json.encodeToString(original.night), run.id))
        fun packed() = db.rawQuery("SELECT detail FROM nights WHERE id=?", arrayOf(run.id)).use {
            assertTrue(it.moveToFirst())
            it.getBlob(0)
        }
        val bytes = packed()
        val clips = recordings().associateWith { it.readBytes() }
        repeat(2) {
            SleepStore(isolated).use { opened ->
                val history = opened.open().history
                assertEquals(listOf(expected.night, awake.night, manual.night), history)
                assertNull(history.first().score())
                assertEquals(0, history[1].score())
                assertEquals(expected, opened.session(run.id))
                assertEquals(expected, opened.entry(run.id)?.session)
            }
            assertArrayEquals(bytes, packed())
            assertEquals(clips.keys, recordings())
            for ((file, content) in clips) assertArrayEquals(content, file.readBytes())
        }
    }

    @Test fun tagEditsKeepEveryObservationAndRecordingAndOnlyModifyTheReviewedLabels() {
        val record = data.copy(night = data.night.copy(tags = listOf("walk", "Sky", "Hike"),
            note = "Keep #walk", dream = "Walk", ratedZero = true))
        val earlier = Session(Night(start - DAY, start - HOUR, tags = listOf("WALK"), nap = true, excluded = true))
        val other = Session(Night(start - 2 * DAY, start - 2 * DAY + HOUR, tags = listOf("Sky")))
        listOf(record, earlier, other).forEach { store.save(it) }
        store.configure { it.copy(favoriteTags = listOf("Walk", "Raining", "HIKE")) }
        val contents = recordings().associateWith { it.readBytes() }
        val reviewed = store.open()
        store.configure { it.copy(soundMin = 20) }
        store.changeTag(reviewed, TagChange("Walk", "Hike"))
        val changed = store.open()
        assertEquals(reviewed.revision + 1, changed.revision)
        assertEquals(listOf("Hike", "Raining"), changed.prefs.favoriteTags)
        assertEquals(20, changed.prefs.soundMin)
        val updated = record.copy(night = record.night.copy(tags = listOf("Hike", "Sky")))
        assertEquals(updated, store.session(run.id))
        assertEquals(earlier.night.copy(tags = listOf("Hike")), changed.history[1])
        assertEquals(other, store.session(other.night.id))
        store.changeTag(changed, TagChange("Sky", null))
        assertEquals(updated.night.copy(tags = listOf("Hike")), store.session(run.id)?.night)
        assertEquals(emptyList<String>(), store.session(other.night.id)?.night?.tags)
        store.changeTag(store.open(), TagChange("Raining", "Rain"))
        assertEquals(listOf("Hike", "Rain"), store.open().prefs.favoriteTags)
        assertEquals(contents.keys, recordings())
        for ((file, bytes) in contents) assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun aFailedTagEditRollsBackAllEarlierRowsAndFavorites() {
        val first = Session(Night(start + DAY, start + DAY + HOUR, tags = listOf("Walk")))
        val last = data.copy(night = data.night.copy(tags = listOf("Walk")))
        store.save(first)
        store.save(last)
        store.configure { it.copy(favoriteTags = listOf("Walk")) }
        val initial = store.open()
        val db = store.writableDatabase
        db.execSQL("CREATE TEMP TRIGGER fail_tag BEFORE UPDATE ON nights WHEN OLD.start=$start " +
            "BEGIN SELECT RAISE(ABORT, 'tag edit interrupted'); END")
        try {
            assertThrows(android.database.sqlite.SQLiteException::class.java) {
                store.changeTag(initial, TagChange("Walk", null))
            }
            assertEquals(initial, store.open())
            assertEquals(first, store.session(first.night.id))
            assertEquals(last, store.session(last.night.id))
        } finally { db.execSQL("DROP TRIGGER fail_tag") }
    }

    @Test fun tagChangesRejectUnreviewedFavoritesJournalEditsAndLiveSessions() {
        val record = data.copy(night = data.night.copy(tags = listOf("Walk")))
        store.save(record)
        val initial = store.open()
        val change = TagChange("Walk", "Hike")
        fun reject(review: com.seemantgeolabs.xpsleep.data.Library) {
            assertThrows(IllegalArgumentException::class.java) { store.changeTag(review, change) }
            assertEquals(listOf("Walk"), store.session(run.id)?.night?.tags)
        }
        reject(initial.copy(ready = false))
        store.configure { it.copy(favoriteTags = listOf("Walk")) }
        reject(initial)
        val before = store.open()
        store.save(record.copy(events = events + Event(record.night.end, EventType.NOTE, "Marker")), record)
        reject(before)
        assertThrows(IllegalArgumentException::class.java) { store.changeTag(store.open(), TagChange("Absent", null)) }
        val idle = store.open()
        val active = Running(start + DAY, idle.prefs)
        store.begin(active)
        val tracking = store.open()
        try { reject(idle) } finally { store.end(active.id, null) }
        reject(tracking)
        assertEquals(idle.prefs, store.open().prefs)
    }

    @Test fun largeRecordCanBeEditedBackedUpAndRestoredBeyondTheCursorWindow() {
        val random = Random(421)
        val notes = List(3200) { index ->
            val text = CharArray(960) { random.nextInt(40, 123).toChar() }.concatToString()
            Event(start + index, EventType.NOTE, note = text)
        }
        val large = data.copy(events = events + notes)
        store.save(large)
        val size = store.readableDatabase.compileStatement("SELECT length(detail) FROM nights").use { it.simpleQueryForLong() }
        assertTrue("Compressed detail is $size bytes", size > 2 * 1024 * 1024)
        assertEquals(large, store.session(run.id))
        val updated = large.copy(night = large.night.copy(note = "Edited"))
        store.save(updated, large)
        val tooLarge = large.copy(events = List(MAX_EVENTS) { Event(start, EventType.NOTE, "夢".repeat(400)) })
        assertThrows(IllegalArgumentException::class.java) { store.save(tooLarge, updated) }
        assertEquals(updated, store.session(run.id))
        val backup = File(root, "large.zip")
        backup.outputStream().use { store.backup(it, emptyList(), audio = false) }
        store.clearHistory(store.open(), audioOnly = false)
        backup.inputStream().use { input ->
            Archive.prepare(input, root).use { batch -> assertEquals(1, store.applyBatch(batch, RestoreOptions())) }
        }
        assertEquals(updated.withoutClips(), store.session(run.id))
    }

    @Test fun splitJoinAndTrimKeepExactlyTheRecordingsInEachInterval() {
        store.save(data)
        val second = store.split(data, 4)
        assertEquals(data.events.take(1), store.session(run.id)?.events)
        assertEquals(data.events.drop(1), store.session(second.id)?.events)
        assertTrue(store.clip(first).isFile)
        assertTrue(store.clip(last).isFile)
        val original = requireNotNull(store.session(run.id))
        val latter = requireNotNull(store.session(second.id))
        val corrected = Timeline.correct(original, 2..2, Correction.AWAKE)
        store.save(corrected, original)
        assertThrows(IllegalArgumentException::class.java) { store.merge(original, latter) }
        assertThrows(IllegalArgumentException::class.java) { store.split(original, 1) }
        val modified = latter.copy(events = latter.events.map { it.copy(note = "Updated") })
        store.save(modified, latter)
        assertThrows(IllegalArgumentException::class.java) { store.merge(corrected, latter) }
        assertEquals(modified, store.session(second.id))
        store.save(latter, modified)
        val merged = store.merge(corrected, latter)
        assertEquals(2, merged.clipCount)
        assertNull(store.session(second.id))
        val joined = requireNotNull(store.session(merged.id))
        assertEquals(data, Timeline.correct(joined, 2..2, Correction.RESET))
        store.save(Analysis.trim(joined, start + 2 * MINUTE, merged.end), joined)
        assertFalse(store.clip(first).exists())
        assertTrue(store.clip(last).isFile)
        assertEquals(1, store.session(run.id)?.night?.clipCount)
    }

    @Test fun staleEditsCannotOverwriteMarkersOrReviveDeletedEntriesAndClips() {
        store.save(data)
        val edited = data.copy(events = data.events.map { it.copy(note = "Updated") })
        store.save(edited, data)
        assertEquals(data.night, edited.night)
        assertThrows(IllegalArgumentException::class.java) { store.save(data.star(first), data) }
        assertThrows(IllegalArgumentException::class.java) { store.save(data) }
        assertEquals(edited, store.session(run.id))
        store.clearHistory(store.open(), audioOnly = true)
        assertThrows(IllegalArgumentException::class.java) { store.save(edited.star(first), edited) }
        val expired = requireNotNull(store.session(run.id))
        assertEquals(edited.withoutClips(), expired)
        store.delete(run.id)
        assertThrows(IllegalArgumentException::class.java) { store.save(expired, expired) }
        assertNull(store.session(run.id))
        assertEquals(files, recordings())
    }

    @Test fun restoredArchiveCanReplaceCsvSummariesAndCanOmitAudio() {
        store.save(data)
        val csv = ByteArrayOutputStream()
        val backup = ByteArrayOutputStream()
        SleepCsv.write(listOf(data.night), csv)
        val password = "sample phrase for the test".toCharArray()
        ProtectedBackup.write(backup, password) { store.backup(it, emptyList(), true) }
        store.delete(run.id)
        Archive.prepare(csv.toByteArray().inputStream(), root).use { batch ->
            assertEquals(1, store.applyBatch(batch, RestoreOptions()))
            assertEquals(0, store.session(run.id)?.night?.clipCount)
            assertTrue(requireNotNull(store.session(run.id)).samples.isEmpty())
        }
        ProtectedBackup.prepare(backup.toByteArray().inputStream(), root, password).use { batch ->
            assertEquals(0, store.applyBatch(batch, RestoreOptions()))
            val replace = RestoreOptions(replaceMatches = true)
            assertEquals(before.size + 1, store.applyBatch(batch, replace))
            val restored = requireNotNull(store.session(run.id))
            assertEquals(data.samples, restored.samples)
            val clips = restored.events.map { store.clip(requireNotNull(it.clip)) }
            assertEquals(2, clips.count { it.isFile })
            store.prune(14)
            assertTrue(clips.all { it.isFile })
            val entry = requireNotNull(store.entry(run.id))
            val afterFirst = store.open()
            assertEquals(before.size + 1, store.applyBatch(batch, replace))
            assertEquals(afterFirst, store.open())
            assertArrayEquals(entry.version, requireNotNull(store.entry(run.id)).version)
            assertEquals(clips.toSet(), recordings())
            assertEquals(before.size + 1, store.applyBatch(batch, replace.copy(audio = false)))
            assertEquals(data.withoutClips(), store.session(run.id))
            assertTrue(clips.none { it.isFile })
        }
    }

    @Test fun restoringAnIdenticalLegacyEntryKeepsTheOriginalPayloadAndEditVersion() {
        val record = data.withoutClips()
        store.save(record)
        val field = ",\"importedAdjustmentApplied\":false"
        val legacy = json.encodeToString(record).replace(field, "")
        val summary = json.encodeToString(record.night).replace(field, "")
        assertNotEquals(json.encodeToString(record), legacy)
        val packed = ByteArrayOutputStream()
        GZIPOutputStream(packed).use { it.write(legacy.toByteArray()) }
        val db = store.writableDatabase
        db.execSQL("UPDATE nights SET detail=?,summary=? WHERE id=?", arrayOf(packed.toByteArray(), summary, run.id))
        val loaded = requireNotNull(store.entry(run.id))
        assertEquals(record, loaded.session)
        val backup = ByteArrayOutputStream()
        store.backup(backup, emptyList(), audio = true)
        Archive.prepare(backup.toByteArray().inputStream(), root).use { batch ->
            val originalRevision = store.open().revision
            assertEquals(1, store.applyBatch(batch, RestoreOptions(replaceMatches = true)))
            val restored = requireNotNull(store.entry(run.id))
            assertEquals(record, restored.session)
            assertArrayEquals(loaded.version, restored.version)
            assertEquals(originalRevision, store.open().revision)
            db.rawQuery("SELECT summary,detail FROM nights WHERE id=?", arrayOf(run.id)).use {
                assertTrue(it.moveToFirst())
                assertEquals(summary, it.getString(0))
                assertArrayEquals(packed.toByteArray(), it.getBlob(1))
            }
            val edited = record.copy(events = record.events + Event(start, EventType.NOTE, "New marker"))
            store.save(edited, record)
            assertEquals(1, store.applyBatch(batch, RestoreOptions(replaceMatches = true)))
            assertEquals(record, store.session(run.id))
            assertEquals(originalRevision + 2, store.open().revision)
        }
    }

    @Test fun identicalAudioKeepsItsIdentityButChangedAudioWithTheSameIdIsRestored() {
        store.save(data)
        val backup = ByteArrayOutputStream()
        store.backup(backup, emptyList(), audio = true)
        val originals = recordings().associateWith { it.readBytes() }
        val replace = RestoreOptions(replaceMatches = true)
        Archive.prepare(backup.toByteArray().inputStream(), root).use { batch ->
            val initial = store.open()
            assertEquals(1, store.applyBatch(batch, replace))
            assertEquals(initial, store.open())
            assertEquals(data, store.session(run.id))
            assertEquals(originals.keys, recordings())
            Wav.save(store.clip(last), wave)
            assertEquals(1, store.applyBatch(batch, replace))
            val restored = requireNotNull(store.session(run.id))
            assertEquals(data.withoutClips(), restored.withoutClips())
            assertEquals(initial.revision + 1, store.open().revision)
            assertEquals(first, restored.events.first().clip)
            assertNotEquals(last, restored.events.last().clip)
            assertTrue(store.clip(first).isFile)
            assertFalse(store.clip(last).exists())
            for ((old, new) in data.events.zip(restored.events)) {
                val expected = originals.getValue(store.clip(requireNotNull(old.clip)))
                assertArrayEquals(expected, store.clip(requireNotNull(new.clip)).readBytes())
            }
        }
    }

    @Test fun failedClipCopyRollsBackAllRowsAndFiles() {
        val out = ByteArrayOutputStream()
        val extra = Session(Night(start - DAY, start - DAY + HOUR))
        val info = BackupInfo(records = 2, alarms = emptyList(), preferences = Preferences(), audio = true)
        Archive.write(out, info, sequenceOf(extra, data), store::clip)
        val savedFiles = recordings()
        Archive.prepare(out.toByteArray().inputStream(), root).use { batch ->
            assertTrue(batch.clip(last).delete())
            assertThrows(IOException::class.java) { store.applyBatch(batch, RestoreOptions()) }
            assertNull(store.session(run.id))
            assertNull(store.session(extra.night.id))
            assertEquals(savedFiles, recordings())
            assertEquals(before, store.state.value.history)
        }
    }

    @Test fun damagedRecordingAfterPreviewCannotOverwriteExistingEntriesOrClips() {
        val previous = data.star(last)
        store.save(previous)
        val out = ByteArrayOutputStream()
        val info = BackupInfo(records = 1, alarms = emptyList(), preferences = Preferences(goalMin = 430), audio = true)
        Archive.write(out, info, sequenceOf(data), store::clip)
        val originals = recordings().associateWith { it.readBytes() }
        Archive.prepare(out.toByteArray().inputStream(), root).use { batch ->
            Wav.save(batch.clip(last), wave)
            val replace = RestoreOptions(replaceMatches = true, preferences = true)
            assertThrows(IllegalArgumentException::class.java) { store.applyBatch(batch, replace) }
            assertEquals(Preferences(), store.state.value.prefs)
            assertEquals(previous, store.session(run.id))
            assertEquals(originals.keys, recordings())
            originals.forEach { (file, contents) -> assertArrayEquals(contents, file.readBytes()) }
            assertEquals(1, store.applyBatch(batch, replace.copy(preferences = false, audio = false)))
            assertEquals(data.withoutClips(), store.session(run.id))
            assertTrue(recordings().isEmpty())
        }
    }

    @Test fun retentionPreservesNewImportsAndDropsOnlyExpiredClips() {
        store.save(data)
        assertTrue(store.clip(first).setLastModified(start + MINUTE))
        store.prune(14)
        assertEquals(data.removeClips(setOf(first)), store.session(run.id))
        assertFalse(store.clip(first).exists())
        assertTrue(store.clip(last).exists())
        store.clearHistory(store.open(), audioOnly = true)
        assertEquals(data.withoutClips(), store.session(run.id))
        assertFalse(store.clip(last).exists())
        assertThrows(IllegalArgumentException::class.java) { store.prune(-1) }
        assertThrows(IllegalArgumentException::class.java) { store.prune(0) }
        assertThrows(IllegalArgumentException::class.java) { store.prune(366) }
    }

    @Test fun favoritesSurviveExpiryAndFullBackupUntilExplicitlyRemoved() {
        val favorite = data.star(first)
        store.save(favorite)
        assertTrue(store.clip(first).setLastModified(start + MINUTE))
        assertTrue(store.clip(last).setLastModified(start + 5 * MINUTE))
        store.prune(1, orphans = true)
        assertTrue(store.clip(first).isFile)
        assertFalse(store.clip(last).exists())
        assertEquals(favorite.removeClips(setOf(last)), store.session(run.id))
        val out = ByteArrayOutputStream()
        store.backup(out, emptyList(), true)
        store.clearHistory(store.open(), audioOnly = false)
        Archive.prepare(out.toByteArray().inputStream(), root).use {
            assertEquals(1, store.applyBatch(it, RestoreOptions()))
        }
        val restored = requireNotNull(store.session(run.id))
        assertTrue(restored.events.first().starred)
        assertEquals(1, restored.night.starredCount)
        val clip = requireNotNull(restored.events.first().clip)
        assertNotEquals(clip, first)
        assertTrue(store.clip(clip).exists())
        store.clearHistory(store.open(), audioOnly = true)
        assertFalse(store.clip(clip).exists())
        assertEquals(data.withoutClips(), store.session(run.id))
    }

    @Test fun checkpointProtectsCurrentAudioUntilTheSessionEnds() {
        store.begin(run)
        store.append(run, samples.first(), events.take(1))
        for (audioOnly in listOf(false, true)) {
            assertThrows(IllegalArgumentException::class.java) { store.clearHistory(store.open(), audioOnly) }
        }
        assertThrows(IllegalArgumentException::class.java) { store.backup(ByteArrayOutputStream(), emptyList(), false) }
        assertThrows(IllegalArgumentException::class.java) { store.begin(run) }
        assertThrows(IllegalArgumentException::class.java) { store.end(newId(), null) }
        store.prune(14, orphans = true)
        assertTrue(store.clip(first).exists())
        assertFalse(store.clip(last).exists())
        assertEquals(events.first().at, store.checkpoint()?.lastTime)
        store.end(run.id, null)
        assertFalse(store.clip(first).exists())
        assertNull(store.checkpoint())
    }

    @Test fun bulkDeletionCannotRemoveNewOrChangedEntriesOrTheirAudio() {
        store.save(data)
        val reviewed = store.open()
        val changed = data.copy(events = data.events + Event(data.night.end, EventType.NOTE, "After review"))
        store.save(changed, data)
        assertEquals(reviewed.history, store.open().history)
        for (clips in listOf(false, true)) {
            assertThrows(IllegalArgumentException::class.java) { store.clearHistory(reviewed, clips) }
            assertEquals(changed, store.session(run.id))
            assertTrue(store.clip(first).isFile && store.clip(last).isFile)
        }
    }

    @Test fun conflictingStartsLeaveOriginalEntryUntouched() {
        store.save(data)
        val original = data.night
        val conflict = Session(Night(start + MINUTE, original.end))
        store.save(conflict)
        assertThrows(IllegalArgumentException::class.java) { store.split(data, 1) }
        assertThrows(IllegalArgumentException::class.java) { store.save(Session(original.copy(id = newId()))) }
        assertEquals(data, store.session(run.id))
        assertEquals(conflict, store.session(conflict.night.id))
    }

    @Test fun liveIdentityRemainsAvailableEvenWhenEditingAnOverlappingEntry() {
        val earlier = Analysis.finish(run.copy(id = newId(), start = start - MINUTE), start + 8 * MINUTE,
            listOf(Sample(start - MINUTE, 60, Phase.QUIET)) + samples, emptyList())
        store.save(earlier)
        assertThrows(IllegalArgumentException::class.java) { store.begin(run.copy(start = earlier.night.start)) }
        assertThrows(IllegalArgumentException::class.java) { store.begin(run.copy(id = earlier.night.id)) }
        assertThrows(IllegalArgumentException::class.java) { store.begin(run.copy(id = "")) }
        assertThrows(IllegalArgumentException::class.java) { store.begin(run.copy(start = -1)) }
        store.begin(run)
        assertThrows(IllegalArgumentException::class.java) { store.append(run.copy(start = earlier.night.start)) }
        assertThrows(IllegalArgumentException::class.java) { store.save(Session(Night(start, start + MINUTE))) }
        assertThrows(IllegalArgumentException::class.java) { store.save(Session(Night(start - DAY, start, id = run.id))) }
        assertThrows(IllegalArgumentException::class.java) { store.split(earlier, 1) }
        assertThrows(IllegalArgumentException::class.java) { store.end(run.id, earlier) }
        assertThrows(IllegalArgumentException::class.java) { store.end(run.id, Session(Night(start + 1, start + MINUTE, id = run.id))) }
        assertEquals(run, store.checkpoint()?.run)
        assertEquals(earlier, store.session(earlier.night.id))
        store.end(run.id, data)
        assertEquals(data, store.session(run.id))
        assertEquals(listOf(data.night, earlier.night), store.state.value.history)
        val nested = Night(start + MINUTE, start + 2 * MINUTE)
        store.save(Session(nested))
        assertEquals(listOf(data.night, earlier.night, nested), store.state.value.history)
    }
}
