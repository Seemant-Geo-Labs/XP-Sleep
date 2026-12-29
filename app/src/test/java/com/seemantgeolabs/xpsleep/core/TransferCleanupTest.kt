package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TransferCleanupTest {
    @get:Rule val cache = TemporaryFolder()
    private val prefs = Preferences(privacyScreen = true, use24h = false, favoriteTags = listOf("Evening"))
    private val info = BackupInfo(records = 1, preferences = prefs, alarms = listOf(Alarm(days = 127)), audio = false)
    private val session = Session(Night(1000, 61_000, id = "morning", note = "Private note"))

    private fun backup() = ByteArrayOutputStream().also { output ->
        Archive.write(output, info, sequenceOf(session)) { error("Audio disabled") }
    }.toByteArray()

    /** The storage provider keeps a reference to the destination buffer even after a partial transfer. */
    private class Provider(data: ByteArray, private val interrupt: Boolean) : BufferedInputStream(data.inputStream()) {
        lateinit var destination: ByteArray
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val read = super.read(buffer, offset, length)
            if (read > 0) {
                destination = buffer
                if (interrupt) throw IOException("Provider disconnected")
            }
            return read
        }
    }

    @Test fun aSuccessfulCopyClearsTheTransferBufferAndKeepsOnlyTheReviewedRecordUntilClose() {
        val provider = Provider(backup(), false)
        provider.use {
            Archive.prepare(it, cache.root).use { batch ->
                assertArrayEquals(ByteArray(provider.destination.size), provider.destination)
                assertEquals(listOf("morning.json"), batch.dir.list().orEmpty().toList())
                assertEquals(info, batch.info)
                assertEquals(session, batch.session(session.night))
            }
        }
        assertTrue(cache.root.list().orEmpty().isEmpty())
    }

    @Test fun anInterruptedProviderGetsAClearedBufferAndLeavesNoPartialFiles() {
        val provider = Provider(backup(), true)
        provider.use {
            val error = assertThrows(IOException::class.java) { Archive.prepare(it, cache.root) }
            assertEquals("Provider disconnected", error.message)
        }
        assertArrayEquals(ByteArray(provider.destination.size), provider.destination)
        assertTrue(cache.root.list().orEmpty().isEmpty())
    }

    @Test fun aMissingManifestFieldCannotSilentlyResetSettingsOrAlarms() {
        val manifest = json.parseToJsonElement(json.encodeToString(info)).jsonObject
        for (field in listOf("records", "preferences", "alarms", "audio")) {
            val output = ByteArrayOutputStream()
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("records/morning.json"))
                zip.write(session.encodedRecord())
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(JsonObject(manifest - field).toString().toByteArray())
            }
            assertThrows(field, SerializationException::class.java) {
                Archive.prepare(output.toByteArray().inputStream(), cache.root, requireZip = true)
            }
            assertTrue(cache.root.list().orEmpty().isEmpty())
        }
    }
}
