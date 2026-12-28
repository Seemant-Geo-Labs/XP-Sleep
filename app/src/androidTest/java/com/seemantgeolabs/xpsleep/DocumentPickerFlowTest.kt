package com.seemantgeolabs.xpsleep

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercise the activity-result callbacks as well as the transfer model. Never publish a test document. */
@RunWith(AndroidJUnit4::class)
class DocumentPickerFlowTest : TransferFixture() {
    private val resolver get() = context.contentResolver
    private val phrase = "synthetic export fixture"
    private val entry = Night(morning - HOUR, morning, note = "Test, with a line\nbreak", rating = 3.5)
    private val emptyEmulator get() = previous.isEmpty() && shell("getprop ro.kernel.qemu").trim() == "1"

    private fun pick(type: String, uri: Uri?, action: String = Intent.ACTION_CREATE_DOCUMENT, choose: () -> Unit) {
        val filter = IntentFilter(action).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType(type)
        }
        val code = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
        val result = Instrumentation.ActivityResult(code, uri?.let { Intent().setData(it) })
        val monitor = instrument.addMonitor(filter, result, true)
        try {
            choose()
            ui.waitUntil(8000) { monitor.hits == 1 }
            ui.waitForIdle()
        } finally { instrument.removeMonitor(monitor) }
    }

    private fun protectedPicker(uri: Uri?) {
        tap("Encrypt backup")
        tap("Save backup")
        ui.onNodeWithText("Passphrase").performTextInput(phrase)
        ui.onNodeWithText("Repeat passphrase").performTextInput(phrase)
        pick("application/octet-stream", uri) { ui.onNodeWithText("Choose folder").performClick() }
        ui.onNodeWithText("Choose folder").assertDoesNotExist()
    }

    @Test fun cancellingOrReturningAFilePathNeverExportsOrOpensADocument() {
        store.save(Session(entry))
        val before = store.open().history
        val path = document("unselected.zip")
        pick("application/zip", null) { tap("Save backup") }
        pick("text/csv", path) { tap("Export CSV") }
        pick("*/*", path, Intent.ACTION_OPEN_DOCUMENT) { tap("Choose file") }
        protectedPicker(null)
        // A second result cannot reuse the passphrase from the cancelled document.
        perform { exportProtected(path, false) }
        assertFalse(File(folder, "unselected.zip").exists())
        ui.runOnIdle {
            assertNull(model.review)
            assertFalse(model.needsPassphrase)
        }
        assertEquals(before, store.open().history)
    }

    @Test fun incomingOverlapsAreReviewedBeforeImportAndRecomputedWhenTheJournalChanges() {
        val local = entry.copy(start = entry.start - 30 * MINUTE, end = entry.end - 30 * MINUTE, id = newId())
        store.save(Session(local))
        val incoming = File(folder, "incoming.csv")
        incoming.outputStream().use { SleepCsv.write(listOf(entry), it) }
        perform { prepare(Uri.fromFile(incoming)) }
        waitFor("1 new entry · 0 duplicates")
        val warning = ui.onNodeWithText("Incoming entries with overlapping times: 1.", substring = true)
        warning.assertExists()
        assertNull(store.session(entry.id))
        val excluded = local.copy(excluded = true)
        store.save(Session(excluded), Session(local))
        waitFor("Review again")
        ui.onNodeWithText("Import").assertIsNotEnabled()
        tap("Review again")
        warning.assertDoesNotExist()
        ui.onNodeWithText("Import").performClick()
        ui.waitUntil(8000) { store.session(entry.id) != null }
        assertEquals(Session(entry), store.session(entry.id))
        assertEquals(Session(excluded), store.session(local.id))
    }

    @Test fun anEmptyEmulatorCanRestoreAStarredClipAfterDeletingOnlyItsSyntheticHistory() {
        if (Build.VERSION.SDK_INT < 29 || !emptyEmulator) {
            // Never export an existing journal or confirm bulk deletion on a populated device.
            store.save(Session(entry))
            tap("Delete sleep history")
            waitFor("Delete your sleep history?")
            ui.onNodeWithText("Cancel").performClick()
            assertEquals(Session(entry), store.session(entry.id))
            return
        }
        val clip = newId()
        val event = Event(entry.start, EventType.NOISE, clip = clip, starred = true)
        val record = Session(entry.copy(clipCount = 1, starredCount = 1), events = listOf(event))
        Wav.save(store.clip(clip), shortArrayOf(120, -120, 15, -15))
        val bytes = store.clip(clip).readBytes()
        store.save(record)
        waitFor("1 entry · 1 clip")
        tap("Include audio clips")
        withDocument("zip", "application/zip") { uri ->
            pick("application/zip", uri) { tap("Save backup") }
            written(uri).use { Archive.prepare(it, folder, requireZip = true) }.use { batch ->
                assertFalse(requireNotNull(batch.info).audio)
                assertTrue(batch.clips.isEmpty())
                assertEquals(record.withoutClips(), batch.session(batch.nights.single()))
            }
        }
        withDocument("csv", "text/csv") { uri ->
            pick("text/csv", uri) { tap("Export CSV") }
            written(uri).use { Archive.prepare(it, folder) }.use { batch ->
                assertNull(batch.info)
                assertEquals(entry, batch.nights.single())
            }
        }
        tap("Include audio clips")
        withDocument("xpsleep", "application/octet-stream") { uri ->
            protectedPicker(uri)
            written(uri).buffered().use { assertTrue(ProtectedBackup.matches(it)) }
            clearSynthetic(record)
            pick("*/*", uri, Intent.ACTION_OPEN_DOCUMENT) { tap("Choose file") }
            waitFor("Open encrypted backup")
            ui.onNodeWithText("Passphrase").performTextInput(phrase)
            ui.onNodeWithText("Open").performClick()
            waitFor("Import 1 audio clip")
            ui.onNodeWithText("Import 1 audio clip").assertIsOn()
            assertTrue(store.open().history.isEmpty())
            ui.onNodeWithText("Import").performClick()
            waitFor("1 entry · 1 clip")
            val restored = requireNotNull(store.session(entry.id))
            val saved = requireNotNull(restored.events.single().clip)
            assertEquals(record.copy(events = listOf(event.copy(clip = saved))), restored)
            assertArrayEquals(bytes, store.clip(saved).readBytes())
        }
    }

    @Test fun aWavCopyContainsTheSelectedClipAndTheTimelineOmitsPrivateDetails() {
        val clip = newId()
        val event = Event(entry.start + MINUTE, EventType.TALK, "Private marker", clip)
        val record = Session(entry.copy(source = Source.TRACKED, clipCount = 1), events = listOf(event))
        Wav.save(store.clip(clip), ShortArray(1600) { (it - 800).toShort() })
        store.save(record)
        perform { report(entry.id) }
        waitFor("Events · 1")
        ui.waitUntil(5000) {
            ui.onAllNodes(hasContentDescription("Save clip") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        fun save(uri: Uri?) {
            ui.onNodeWithContentDescription("Save clip").performScrollTo().performClick()
            waitFor("Save a WAV copy?")
            pick("audio/wav", uri) { ui.onNodeWithText("Choose folder").performClick() }
        }
        fun timeline(uri: Uri?) {
            tap("Export timeline (CSV)")
            ui.onNodeWithText("Include dates and times").assertIsOff()
            ui.onNodeWithText("Include event types").assertIsOff()
            tap("Include event types")
            pick("text/csv", uri) { ui.onNodeWithText("Save CSV").performClick() }
        }
        save(null)
        timeline(null)
        if (Build.VERSION.SDK_INT >= 29 && emptyEmulator) {
            withDocument("wav", "audio/wav") { uri ->
                save(uri)
                assertArrayEquals(store.clip(clip).readBytes(), written(uri).use { it.readBytes() })
            }
            withDocument("csv", "text/csv") { uri ->
                timeline(uri)
                val lines = written(uri).bufferedReader().use { it.readLines() }
                assertEquals(2, lines.size)
                val fields = lines.first().split(',').zip(lines.last().split(',')).toMap()
                assertEquals("TALK", fields["event_type"])
                assertEquals("60000", fields["offset_ms"])
                assertEquals("", fields["local_start"])
                for (privateText in listOf(entry.id, clip, "Private marker", "Test,")) {
                    assertFalse(privateText in lines.last())
                }
            }
        }
        assertEquals(record, store.session(entry.id))
    }

    private fun clearSynthetic(record: Session) {
        require(previous.isEmpty() && store.open().history == listOf(record.night))
        afterFeedback("Backup saved", "Delete all audio clips")
        waitFor("Delete all clips?")
        ui.onNodeWithText("Permanently delete 1 clip, including starred clips?", substring = true).assertExists()
        ui.onNodeWithText("Delete").performClick()
        waitFor("1 entry · 0 clips")
        assertEquals(record.withoutClips(), store.session(entry.id))
        assertFalse(store.clip(requireNotNull(record.events.single().clip)).exists())
        afterFeedback("Deleted", "Delete sleep history")
        waitFor("Delete your sleep history?")
        ui.onNodeWithText("Permanently delete 1 entry,", substring = true).assertExists()
        ui.onNodeWithText("Delete").performClick()
        waitFor("0 entries · 0 clips")
        clearFeedback("Deleted")
    }

    private fun afterFeedback(message: String, action: String) {
        clearFeedback(message)
        ui.onNodeWithText(action).performScrollTo().assertIsEnabled().performClick()
    }

    private fun clearFeedback(message: String) {
        // A snackbar can cover the bottom action immediately after a successful write.
        waitFor(message)
        ui.mainClock.advanceTimeBy(5_000)
        ui.onNodeWithText(message).assertDoesNotExist()
    }

    private fun written(uri: Uri): java.io.InputStream {
        val vm = ui.runOnIdle { model }
        ui.waitUntil(30_000) {
            vm.operation == null && resolver.openFileDescriptor(uri, "r")?.use { it.statSize > 0 } == true
        }
        return requireNotNull(resolver.openInputStream(uri))
    }

    @androidx.annotation.RequiresApi(29)
    private fun withDocument(suffix: String, mime: String, action: (Uri) -> Unit) {
        require(previous.isEmpty() && store.open().history.single().id == entry.id)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${newId()}.$suffix")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try { action(uri) } finally { assertEquals(1, resolver.delete(uri, null, null)) }
    }
}
