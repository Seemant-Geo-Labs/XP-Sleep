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
        val both = original.copy(
            night = night.copy(id = "two", start = 1500, end = 9500, clipCount = 2, starredCount = 2),
            events = listOf("left", "right").map { original.events.last().copy(clip = it) },
        )
        batch.stage(both)
        for (id in listOf("left", "right")) batch.stageClip(id, local("chime").readBytes())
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
