package com.seemantgeolabs.xpsleep.data

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RestoreFilesTest {
    @get:Rule val storage = TemporaryFolder()
    private val night = Night(1000, 9000, id = "weekend", clipCount = 1, starredCount = 1)
    private val original = Session(night, events = listOf(
        Event(1000, EventType.START), Event(2000, EventType.NOISE, clip = "chime", starred = true),
    ))
    private lateinit var batch: ImportBatch
    private lateinit var root: File
    private fun local(id: String) = File(root, "$id.wav")

    @Before fun stage() {
        root = storage.newFolder("clips")
        batch = ImportBatch(storage.newFolder("review"))
        batch.stage(original)
        Wav.save(local("chime"), shortArrayOf(30, -47))
        batch.stageClip("chime", local("chime").readBytes())
    }

    @Test fun aNewEntryGetsIndependentFilesAndRollbackDeletesOnlyThoseFiles() {
        val files = RestoreFiles(batch, true, ::local)
        val added = requireNotNull(files.prepare(night, null))
        val id = requireNotNull(added.events.last().clip)
        assertNotEquals("chime", id)
        assertEquals(original.events.first(), added.events.first())
        assertEquals(original.events.last().copy(clip = id), added.events.last())
        assertEquals(night, added.night)
        assertArrayEquals(local("chime").readBytes(), local(id).readBytes())
        files.rollback()
        assertFalse(local(id).exists())
        assertArrayEquals(batch.clip("chime").readBytes(), local("chime").readBytes())
    }

    @Test fun restoringTheSameArchiveAgainReusesTheRenamedFileAndItsRetentionDate() {
        val first = RestoreFiles(batch, true, ::local)
        val added = requireNotNull(first.prepare(night, null))
        first.commit()
        val file = local(requireNotNull(added.events.last().clip))
        assertTrue(file.setLastModified(1_700_000_000_000))
        val same = RestoreFiles(batch, true, ::local)
        assertNull(same.prepare(night, added))
        same.commit()
        assertEquals(1_700_000_000_000, file.lastModified())
        assertEquals(setOf(file, local("chime")), root.listFiles().orEmpty().toSet())
        val metadata = RestoreFiles(batch, true, ::local)
        val changed = added.copy(events = listOf(Event(1000, EventType.NOTE)) + added.events)
        assertEquals(added, metadata.prepare(night, changed))
        metadata.commit()
        assertEquals(1_700_000_000_000, file.lastModified())
        assertArrayEquals(batch.clip("chime").readBytes(), file.readBytes())
    }

    @Test fun twoEventsAtTheSameTimeMustKeepSeparateFilesEvenWithIdenticalAudio() {
        val both = pair(identical = true)
        val files = RestoreFiles(batch, true, ::local)
        val one = both.copy(night = both.night.copy(clipCount = 1, starredCount = 1), events = listOf(original.events.last()))
        val restored = requireNotNull(files.prepare(both.night, one))
        assertEquals("chime", restored.events.first().clip)
        val second = local(requireNotNull(restored.events.last().clip))
        assertNotEquals(local("chime"), second)
        files.commit()
        assertArrayEquals(local("chime").readBytes(), second.readBytes())
        val repeated = RestoreFiles(batch, true, ::local)
        assertNull(repeated.prepare(both.night, restored))
        repeated.commit()
        assertEquals(setOf(local("chime"), second), root.listFiles().orEmpty().toSet())
    }

    @Test fun aMissingClipCannotHideAnotherUnchangedRecordingAtTheSameTime() {
        val both = pair()
        val added = requireNotNull(RestoreFiles(batch, true, ::local).prepare(both.night, null))
        val first = local(requireNotNull(added.events.first().clip))
        val second = local(requireNotNull(added.events.last().clip))
        assertTrue(second.setLastModified(1_700_000_000_000))
        assertTrue(first.delete())
        val files = RestoreFiles(batch, true, ::local)
        val repaired = requireNotNull(files.prepare(both.night, added))
        files.commit()
        assertEquals(added.events.last(), repaired.events.last())
        assertEquals(1_700_000_000_000, second.lastModified())
        assertArrayEquals(batch.clip("right").readBytes(), second.readBytes())
        assertArrayEquals(batch.clip("left").readBytes(), local(requireNotNull(repaired.events.first().clip)).readBytes())
        assertNull(RestoreFiles(batch, true, ::local).prepare(both.night, repaired))
    }

    @Test fun reorderedClipsAreComparedByContentsAndEachExistingNameIsUsedAtMostOnce() {
        val both = pair()
        val added = requireNotNull(RestoreFiles(batch, true, ::local).prepare(both.night, null))
        val before = root.listFiles().orEmpty().toSet()
        val files = RestoreFiles(batch, true, ::local)
        val ordered = files.prepare(both.night, added.copy(events = added.events.reversed()))
        assertEquals(added, ordered)
        files.commit()
        assertEquals(before, root.listFiles().orEmpty().toSet())
    }

    @Test fun aRenamedClipCannotTakeTheExactNameOfALaterIdenticalClip() {
        val both = pair(identical = true)
        batch.clip("right").copyTo(local("right"))
        val renamed = both.copy(events = listOf(both.events.first().copy(clip = "chime"), both.events.last()))
        val files = RestoreFiles(batch, true, ::local)
        assertEquals(renamed, files.prepare(both.night, renamed.copy(events = renamed.events.reversed())))
        files.commit()
        assertEquals(setOf("chime.wav", "right.wav"), root.list().orEmpty().toSet())
    }

    @Test fun swappedNamesNeverLetTheWrongAudioWinOverAContentMatch() {
        val both = pair()
        batch.clip("left").copyTo(local("right"))
        batch.clip("right").copyTo(local("left"))
        val before = root.listFiles().orEmpty().toSet()
        val files = RestoreFiles(batch, true, ::local)
        val corrected = both.copy(events = both.events.reversed())
        assertEquals(corrected, files.prepare(both.night, both))
        files.commit()
        assertEquals(before, root.listFiles().orEmpty().toSet())
        assertNull(RestoreFiles(batch, true, ::local).prepare(both.night, corrected))
    }

    @Test fun aFailedSecondRepairRollsBackOnlyNewAudio() {
        val both = pair()
        val originalFile = local("chime")
        val before = originalFile.readBytes()
        val previous = both.copy(events = listOf(
            both.events.first().copy(at = 1999, clip = "chime"), both.events.last().copy(clip = "lost"),
        ))
        assertTrue(batch.clip("right").delete())
        val files = RestoreFiles(batch, true, ::local)
        assertThrows(IOException::class.java) { files.prepare(both.night, previous) }
        assertEquals(2, root.listFiles().orEmpty().size)
        files.rollback()
        assertArrayEquals(arrayOf(originalFile), root.listFiles())
        assertArrayEquals(before, originalFile.readBytes())
    }

    @Test fun renamedRecordingsBelongToTheSameEventTypeAndTime() {
        for (moved in listOf(original.events.last().copy(at = 2001), original.events.last().copy(type = EventType.SNORE))) {
            val old = local("renamed")
            local("chime").copyTo(old)
            val before = original.copy(events = listOf(moved.copy(clip = "renamed")))
            val files = RestoreFiles(batch, true, ::local)
            val changed = requireNotNull(files.prepare(night, before))
            val result = local(requireNotNull(changed.events.last().clip))
            assertNotEquals(old, result)
            files.commit()
            assertFalse(old.exists())
            assertArrayEquals(batch.clip("chime").readBytes(), result.readBytes())
        }
    }

    private fun pair(identical: Boolean = false): Session {
        val both = original.copy(
            night = night.copy(id = "two", start = 1500, end = 9500, clipCount = 2, starredCount = 2),
            events = listOf("left", "right").map { original.events.last().copy(clip = it) },
        )
        batch.stage(both)
        val right = storage.newFile()
        Wav.save(right, shortArrayOf(30, if (identical) -47 else -46))
        batch.stageClip("left", local("chime").readBytes())
        batch.stageClip("right", right.readBytes())
        return both
    }

    @Test fun aNameCollisionDoesNotOverwriteOrDeleteAnotherRecording() {
        val files = RestoreFiles(batch, true) { local("chime") }
        assertThrows(IllegalStateException::class.java) { files.prepare(night, null) }
        files.rollback()
        assertArrayEquals(batch.clip("chime").readBytes(), local("chime").readBytes())
    }

    @Test fun keepingOrRemovingAudioIsPartOfTheEqualityCheck() {
        val same = RestoreFiles(batch, true, ::local)
        assertNull(same.prepare(night, original))
        same.commit()
        val without = original.withoutClips()
        val files = RestoreFiles(batch, false, ::local)
        assertNull(files.prepare(night, without))
        assertEquals(without, files.prepare(night, original))
        assertArrayEquals(arrayOf("chime.wav"), root.list())
        files.commit()
        assertTrue(root.list().orEmpty().isEmpty())
        assertTrue(batch.clip("chime").isFile)
    }

    @Test fun unavailableOrChangedLocalAudioIsRepairedFromTheReviewedBackup() {
        for (problem in listOf("missing", "invalid", "changed", "unreadable")) {
            val old = local("chime")
            when (problem) {
                "missing" -> assertTrue(old.delete())
                "invalid" -> old.writeBytes(ByteArray(48))
                "changed" -> Wav.save(old, shortArrayOf(30, -46))
            }
            val files = RestoreFiles(batch, true) { id ->
                if (id == "chime" && problem == "unreadable") object : File(old.path) {
                    override fun length(): Long = throw IOException("Local storage unavailable")
                } else local(id)
            }
            val repaired = requireNotNull(files.prepare(night, original))
            val id = requireNotNull(repaired.events.last().clip)
            assertNotEquals("chime", id)
            files.commit()
            assertFalse(old.exists())
            assertArrayEquals(batch.clip("chime").readBytes(), local(id).readBytes())
            assertTrue(local(id).renameTo(old))
        }
    }

    @Test fun damagedStagingNeverLooksLikeARepairableLocalRecording() {
        val files = RestoreFiles(batch, true, ::local)
        val source = batch.clip("chime")
        val reviewed = source.readBytes()
        Wav.save(source, shortArrayOf(30, -46))
        assertThrows(IllegalArgumentException::class.java) { files.prepare(night, original) }
        assertTrue(source.delete())
        assertThrows(IOException::class.java) { files.prepare(night, original) }
        files.rollback()
        assertArrayEquals(arrayOf("chime.wav"), root.list())
        assertArrayEquals(reviewed, local("chime").readBytes())
    }
}
