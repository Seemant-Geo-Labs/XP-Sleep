package com.seemantgeolabs.xpsleep

import android.app.AlarmManager
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class TransferFlowTest : TrackingFixture() {
    private val morning = LocalDate.now().minusDays(66).at(350)
    private val model get() = ViewModelProvider(ui.activity)[SleepModel::class.java]
    private val folder by lazy { File(context.cacheDir, "transfer-${newId()}").apply { mkdirs() } }
    private val original = Session(Night(morning - HOUR, morning, id = newId(), note = "Private fixture",
        rating = 4.0, tags = listOf("Berries"), sleepSec = 3522))
    private val trigger get() = context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime
    private val saved = Alarm(title = "Restored", days = 127, minute = (now() + 4 * HOUR).local().toLocalTime().minutes(),
        options = WakeOptions(smartStart = true))
    private val settings = Preferences(timerOnly = true, noise = true, clips = true, sonar = true, nudge = true,
        autoTrack = true, autoSound = true, lucidMin = 120, alarmDefaults = saved, bedtime = 1211,
        bleName = "Simulated band", bleAddress = "10:11:12:13:14:15",
        oximeter = BleSensor("Oxygen ring", "10:11:12:13:14:16"))

    @Before fun openPage() {
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Your data")
        waitFor("Save backup")
    }

    @After fun closePage() {
        try {
            ui.runOnIdle { model.cancelImport() }
        } finally { folder.deleteRecursively() }
    }

    private fun document(name: String) = Uri.fromFile(File(folder, name))

    private fun perform(action: SleepModel.() -> Unit) {
        val vm = ui.runOnIdle { model.also { it.action() } }
        ui.waitUntil(30_000) { vm.operation == null }
        ui.waitForIdle()
    }

    private fun loadExample() {
        val file = File(folder, "history.zip")
        val info = BackupInfo(records = 1, preferences = settings, alarms = listOf(saved), audio = false)
        file.outputStream().use { output ->
            Archive.write(output, info, sequenceOf(original)) { error("Unexpected audio") }
        }
        perform { prepare(Uri.fromFile(file)) }
        waitFor("Review import")
    }

    @Test fun reviewAndReportExplainTheSourceAdjustmentBeforeAndAfterImport() {
        val at = morning - HOUR
        val id = "saa-$at"
        val csv = File(folder, "sleep-export.csv")
        csv.writeText("Id,Tz,From,To,Hours,LenAdjust,Comment\n$at,UTC,,$morning,1.000,-12,Private fixture")
        perform { prepare(Uri.fromFile(csv)) }
        waitFor("Review import")
        ui.onNodeWithText("Sleep time excludes settling, pauses and awake time in 1 entry " +
            "based on the Sleep as Android adjustment.").assertExists()
        assertNull(store.session(id))
        perform { applyImport() }
        val saved = requireNotNull(store.session(id))
        assertEquals(48 * 60, saved.night.sleepSec)
        assertEquals(60 * 60, saved.night.totalSec)
        perform { report(id) }
        waitFor("Time deducted from sleep")
        ui.onNodeWithText("12 min").assertExists()
        ui.onNodeWithText("Original LenAdjust value").assertDoesNotExist()
    }

    @Test fun replacingFromABackupWithoutAudioWarnsAboutSavedAndStarredClips() {
        val id = newId()
        val entry = original.copy(night = original.night.copy(clipCount = 1, starredCount = 1),
            events = listOf(Event(morning, EventType.NOISE, clip = id, starred = true)))
        Wav.save(store.clip(id), shortArrayOf(30, -30))
        store.save(entry)
        loadExample()
        val replace = "Replace 1 matching entry"
        val message = "Replacing these entries will delete 1 saved audio clip. This includes starred clips."
        ui.onNodeWithText(message).assertDoesNotExist()
        tap(replace)
        ui.onNodeWithText(message).assertExists()
        tap(replace)
        ui.onNodeWithText(message).assertDoesNotExist()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(entry, store.session(entry.night.id))
        assertTrue(store.clip(id).isFile)
        val backup = document("audio.zip")
        perform { export(backup, csv = false, audio = true) }
        perform { prepare(backup) }
        val matches = previous.size + 1
        tap("Replace $matches matching " + if (matches == 1) "entry" else "entries")
        val retained = "Matching entries contain 1 saved audio clip. Only clips in the backup will remain. This includes starred clips."
        ui.onNodeWithText(retained).assertExists()
        tap("Import 1 audio clip")
        ui.onNodeWithText(message).assertExists()
        tap("Import 1 audio clip")
        ui.onNodeWithText(retained).assertExists()
    }

    @Test fun bulkDeletionNeedsNewConsentAfterTheJournalChangesOrTheScreenIsRecreated() {
        store.save(original)
        tap("Delete sleep history")
        waitFor("Delete your sleep history?")
        val changed = original.copy(events = listOf(Event(original.night.start, EventType.NOTE)))
        store.save(changed, original)
        ui.waitForIdle()
        ui.onNodeWithText("Delete your sleep history?").assertDoesNotExist()
        tap("Delete sleep history")
        waitFor("Delete your sleep history?")
        ui.activityRule.scenario.recreate()
        waitFor("Save backup")
        ui.onNodeWithText("Delete your sleep history?").assertDoesNotExist()
        assertEquals(changed, store.session(original.night.id))
    }

    @Test fun timelineChoicesArePrivateByDefaultAndChangesRequireAnotherReview() {
        val id = original.night.id
        val record = original.copy(night = original.night.copy(source = Source.TIMER),
            events = listOf(Event(morning, EventType.NOTE, "Private marker")))
        store.save(record)
        perform { report(id) }
        waitFor("Export timeline (CSV)")
        tap("Export timeline (CSV)")
        waitFor("Save CSV")
        ui.onNodeWithText("Save CSV").assertIsNotEnabled()
        ui.onNodeWithText("Include event types").assertIsOff()
        ui.onNodeWithText("Include dates and times").assertIsOff()
        tap("Include event types")
        tap("Include dates and times")
        ui.activityRule.scenario.recreate()
        waitFor("Save CSV")
        ui.onNodeWithText("Include event types").assertIsOn()
        ui.onNodeWithText("Include dates and times").assertIsOn()
        ui.onNodeWithText("Save CSV").assertIsEnabled()
        val updated = record.copy(events = record.events + Event(morning, EventType.WAKE))
        store.save(updated, record)
        ui.waitUntil(5000) { ui.onAllNodesWithText("Save CSV").fetchSemanticsNodes().isEmpty() }
        tap("Export timeline (CSV)")
        waitFor("Save CSV")
        ui.onNodeWithText("Include event types").assertIsOff()
        ui.onNodeWithText("Include dates and times").assertIsOff()
        ui.onNodeWithText("Cancel").performClick()
        waitFor("Export timeline (CSV)")
        assertEquals(updated, store.session(id))
    }

    @Test fun onlyTheReviewedTimelineCanReachTheChosenFile() {
        val id = original.night.id
        val start = original.night.start
        val record = original.copy(night = original.night.copy(source = Source.TRACKED),
            samples = listOf(Sample(start, 60, Phase.STILL, movement = 2)),
            events = listOf(Event(start, EventType.NOTE, "Private marker")))
        store.save(record)
        perform { report(id) }
        waitFor("Export timeline (CSV)")
        tap("Export timeline (CSV)")
        waitFor("Save CSV")
        ui.onNodeWithText("Save CSV").assertIsEnabled()
        ui.onNodeWithText("Cancel").performClick()
        val version = requireNotNull(store.entry(id)).version
        val format = TimelineCsv(clock = true, events = true)
        val uri = document("timeline.csv")
        val file = File(folder, "timeline.csv")
        perform { prepareTimeline(id, version, format); exportTimeline(null); exportTimeline(uri) }
        assertFalse(file.exists())
        perform { prepareTimeline(id, version, format); back(); report(id); exportTimeline(uri) }
        assertFalse(file.exists())
        perform { prepareTimeline(id, version, format) }
        val updated = record.copy(samples = listOf(Sample(start, 60, Phase.MOVING, movement = 40)))
        store.save(updated, record)
        perform { exportTimeline(uri) }
        assertFalse(file.exists())
        perform { prepareTimeline(id, requireNotNull(store.entry(id)).version, format); exportTimeline(uri) }
        val csv = file.readText()
        assertTrue(csv.startsWith("xp_timeline_version,"))
        assertTrue("MOVING" in csv && "NOTE" in csv && "GAP" in csv)
        assertFalse("Private" in csv || "Berries" in csv || id in csv)
        perform { exportTimeline(document("second.csv")) }
        assertFalse(File(folder, "second.csv").exists())
    }

    @Test fun restoredSettingsAndAlarmsNeedSeparatePermissionForSensorsAndAutomaticStarts() {
        val old = Alarm(days = 127, title = "Original")
        clock.schedule(old)
        loadExample()
        ui.onNodeWithText("Restore settings").assertIsOff()
        ui.onNodeWithText("Replace alarm schedule").assertIsOff()
        ui.onNodeWithText("Re-enable optional sensors").assertDoesNotExist()
        tap("Restore settings")
        tap("Replace alarm schedule")
        ui.onNodeWithText("Re-enable optional sensors").assertIsOff()
        ui.onNodeWithText("Restore automatic starts").assertIsOff()
        tap("Re-enable optional sensors")
        ui.onNodeWithText("Record new audio clips").assertIsOff()
        tap("Record new audio clips")
        tap("Re-enable optional sensors")
        ui.onNodeWithText("Record new audio clips").assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        waitFor("Review import")
        ui.onNodeWithText("Re-enable optional sensors").assertIsOff()
        ui.onNodeWithText("Restore automatic starts").assertIsOff()
        ui.onNodeWithText("Import").performClick()
        ui.waitUntil(10_000) { store.session(original.night.id) != null && clock.book.alarms.none { it.id == old.id } }
        waitFor("1 imported · 0 duplicates skipped")
        assertEquals(original, store.session(original.night.id))
        val options = RestoreOptions(preferences = true, alarms = true)
        assertEquals(options.restoredPreferences(settings), store.state.value.prefs)
        assertEquals(options.restoredAlarms(listOf(saved)), clock.book.alarms)
        assertEquals(saved.next(now()), trigger)
        assertFalse(clock.book.autoTrack)
        assertEquals(settings.bedtime, clock.book.bedtime)
        assertNull(TrackingService.live.value.running)
        assertEquals("Start sleep timer", widgetLabel())
        loadExample()
        ui.onNodeWithText("Import").assertIsNotEnabled()
        tap("Restore settings")
        tap("Replace alarm schedule")
        tap("Re-enable optional sensors")
        tap("Record new audio clips")
        tap("Restore automatic starts")
        ui.onNodeWithText("Import").performClick()
        ui.waitUntil(10_000) { store.state.value.prefs == settings && clock.book.autoTrack }
        assertEquals(listOf(saved), clock.book.alarms)
        assertEquals(previous + original.night.id, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun passphraseValidationAndCancellationDoNotLeaveSecretsInSavedState() {
        tap("Encrypt backup")
        tap("Save backup")
        val pass = ui.onNodeWithText("Passphrase")
        val repeat = ui.onNodeWithText("Repeat passphrase")
        val save = ui.onNodeWithText("Choose folder")
        save.assertIsNotEnabled()
        pass.performTextInput("a".repeat(257))
        ui.onNodeWithText("Use at most 256 characters.").assertExists()
        pass.performTextReplacement("example password")
        repeat.performTextInput("another password")
        ui.onNodeWithText("The passphrases differ.").assertExists()
        save.assertIsNotEnabled()
        repeat.performTextReplacement("example password")
        save.assertIsEnabled()
        ui.activityRule.scenario.recreate()
        waitFor("Choose folder")
        save.assertIsNotEnabled()
        ui.onNodeWithText("Cancel").performClick()
        val unused = "only for testing".toCharArray()
        perform { protectExport(unused); exportProtected(null, false) }
        assertTrue(unused.all { it == '\u0000' })
        val noFile = "no file selected".toCharArray()
        perform { unlock(noFile) }
        assertTrue(noFile.all { it == '\u0000' })
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun encryptedBackupRestoresAfterAFailedAttemptAndCanReplaceTheCsvSummary() {
        val at = original.night.start
        val record = Analysis.finish(Running(at, Preferences()), morning, listOf(Sample(at, 60, Phase.QUIET)),
            listOf(Event(at, EventType.START), Event(at + 5000, EventType.NOTE, "private marker")))
        store.save(record)
        val csv = document("entries.csv")
        val backup = document("journal.xpsleep")
        val phrase = "not a real password"
        val secret = phrase.toCharArray()
        perform { export(csv, csv = true, audio = false) }
        perform { protectExport(secret); exportProtected(backup, true) }
        assertTrue(secret.all { it == '\u0000' })
        assertTrue(File(folder, "journal.xpsleep").length() > 100)
        store.delete(record.night.id)
        perform { prepare(csv) }
        waitFor("Review import")
        ui.onNodeWithText("Restore settings").assertDoesNotExist()
        perform { applyImport() }
        val summary = Session(record.night)
        assertEquals(summary, store.session(record.night.id))
        perform { prepare(backup) }
        waitFor("Open encrypted backup")
        val wrong = "wrong".toCharArray()
        perform { unlock(wrong) }
        assertTrue(wrong.all { it == '\u0000' })
        ui.onNodeWithText("Couldn’t open the backup.", substring = true).assertExists()
        assertEquals(summary, store.session(record.night.id))
        val correct = phrase.toCharArray()
        perform { unlock(correct) }
        assertTrue(correct.all { it == '\u0000' })
        waitFor("Review import")
        ui.onNodeWithText("Import").assertIsNotEnabled()
        val matches = previous.size + 1
        val suffix = if (matches == 1) "entry" else "entries"
        val replace = "Replace $matches matching $suffix"
        ui.onNodeWithText(replace).assertIsOff()
        val saved = store.state.value.history.filter { it.id in previous }
        val versions = saved.associate { it.id to requireNotNull(store.entry(it.id)).version }
        tap(replace)
        ui.onNodeWithText("Import").performClick()
        ui.waitUntil(10_000) { store.session(record.night.id) == record }
        assertEquals(previous + record.night.id, store.state.value.history.map { it.id }.toSet())
        assertEquals(saved, store.state.value.history.filter { it.id in previous })
        versions.forEach { (id, version) -> assertArrayEquals(version, requireNotNull(store.entry(id)).version) }
    }

    @Test fun failedJournalCommitRestoresTheOriginalScheduleAndDeviceProtectedState() {
        val initial = Alarm(kind = AlarmKind.NAP, fixed = now() + 5 * MINUTE)
        clock.schedule(initial)
        val before = clock.book
        assertEquals(initial.fixed, trigger)
        val error = assertThrows(IOException::class.java) {
            clock.restore(listOf(saved), settings) {
                assertEquals(saved.next(now()), trigger)
                assertTrue(clock.book.autoTrack)
                throw IOException("Could not commit the journal")
            }
        }
        assertEquals("Could not commit the journal", error.message)
        assertEquals(before.alarms, clock.book.alarms)
        assertEquals(before.planned, clock.book.planned)
        assertEquals(before.autoTrack, clock.book.autoTrack)
        assertEquals(before.bedtime, clock.book.bedtime)
        assertEquals(initial.fixed, trigger)
        assertEquals(clock.book, AlarmClock(context).book)
        assertThrows(IllegalArgumentException::class.java) { clock.restore(listOf(initial), null) { fail() } }
        assertThrows(IllegalArgumentException::class.java) { clock.restore(listOf(saved, saved), null) { fail() } }
        assertEquals(initial.fixed, trigger)
    }

    @Test fun ringingHasPriorityOverAReviewedImportAndFailureLeavesTheJournalUntouched() {
        loadExample()
        val pending = ui.runOnIdle { requireNotNull(model.review).batch }
        val before = store.state.value
        clock.test(Alarm(tone = Tone.SILENT))
        try {
            ui.waitUntil(8000) { AlarmService.active.value != null }
            assertThrows(IllegalArgumentException::class.java) { store.applyBatch(pending, RestoreOptions(true, true)) }
            assertThrows(IllegalArgumentException::class.java) { clock.restore(listOf(saved), null) { fail() } }
            assertEquals(before, store.state.value)
            assertNull(store.session(original.night.id))
        } finally {
            clock.book.ringing.firstOrNull()?.let { AlarmService.respond(context, it, false) }
        }
        ui.waitUntil(8000) { AlarmService.active.value == null && clock.book.ringing.isEmpty() }
        perform { cancelImport() }
        ui.waitUntil(8000) { !pending.dir.exists() }
    }

    @Test fun aNewSnoozeDuringImportCannotBeErasedByAStaleScheduleReplacement() {
        val reviewed = clock.book.alarms
        val snooze = requireNotNull(saved.followUp(now(), snooze = true))
        clock.schedule(snooze)
        val before = clock.book
        val failure = assertThrows(IllegalArgumentException::class.java) {
            clock.restore(listOf(saved), settings, reviewed) { fail("Stale restore committed the journal") }
        }
        assertTrue(failure.message.orEmpty().contains("alarms changed"))
        assertEquals(before, clock.book)
        assertEquals(before, AlarmClock(context).book)
        assertEquals(snooze.fixed, trigger)
        var committed = false
        clock.restore(null, null, reviewed) { committed = true }
        assertTrue(committed)
        assertEquals(snooze.fixed, trigger)
    }

    @Test fun aSnoozeCreatedWhileReviewingAnImportNeedsFreshConsent() {
        loadExample()
        tap("Replace alarm schedule")
        tap("Restore automatic starts")
        ui.onNodeWithText("Import").assertIsEnabled()
        val snooze = requireNotNull(saved.followUp(now(), true))
        clock.schedule(snooze)
        val warning = "Your alarms changed. Review the schedule again or turn off replacement."
        waitFor(warning)
        ui.onNodeWithText("Import").assertIsNotEnabled()
        ui.activityRule.scenario.recreate()
        waitFor(warning)
        assertEquals(snooze.fixed, trigger)
        assertNull(store.session(original.night.id))
        tap("Replace alarm schedule")
        ui.onNodeWithText(warning).assertDoesNotExist()
        tap("Replace alarm schedule")
        ui.onNodeWithText("Restore automatic starts").assertIsOff()
        tap("Replace alarm schedule")
        ui.onNodeWithText("Import").performClick()
        waitFor("1 imported · 0 duplicates skipped")
        assertEquals(original, store.session(original.night.id))
        assertEquals(listOf(snooze), clock.book.alarms)
        assertEquals(snooze.fixed, trigger)
    }

    @Test fun failedRestoreExplainsTheProblemInsideTheReviewAndKeepsTheJournal() {
        loadExample()
        val batch = ui.runOnIdle { requireNotNull(model.review).batch }
        val staged = File(batch.dir, "${original.night.id}.json")
        assertTrue(staged.delete())
        tap("Replace alarm schedule")
        ui.onNodeWithText("Import").performClick()
        waitFor("Couldn’t read or write the file. Check the file and free space.")
        ui.onNodeWithText("Review import").assertExists()
        ui.onNodeWithText("Cancel").performClick()
        ui.waitUntil(8000) { !batch.dir.exists() }
        assertNull(store.session(original.night.id))
        assertTrue(clock.book.alarms.isEmpty())
        loadExample()
        ui.onNodeWithText("Couldn’t read or write the file.", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Replace alarm schedule").assertIsOff()
    }

    @Test fun aMarkerAddedAfterReviewRequiresFreshConsentEvenWhenTheSummaryIsUnchanged() {
        store.save(original)
        loadExample()
        val replace = "Replace 1 matching entry"
        tap(replace)
        tap("Replace alarm schedule")
        tap("Restore settings")
        val review = ui.runOnIdle { requireNotNull(model.review) }
        val updated = original.copy(events = listOf(Event(original.night.start, EventType.NOTE, "New marker")))
        store.save(updated, original)
        val warning = "Your data changed. Review the import again."
        waitFor(warning)
        ui.onNodeWithText("Import").assertIsNotEnabled()
        assertThrows(IllegalArgumentException::class.java) {
            store.applyBatch(review.batch, review.options, requireNotNull(review.reviewedAlarms), review.original)
        }
        assertEquals(updated, store.session(original.night.id))
        assertTrue(clock.book.alarms.isEmpty())
        ui.activityRule.scenario.recreate()
        waitFor(warning)
        tap("Review again")
        ui.onNodeWithText(replace).assertIsOff()
        ui.onNodeWithText("Replace alarm schedule").assertIsOff()
        ui.onNodeWithText("Restore settings").assertIsOff()
        ui.onNodeWithText("Import").assertIsNotEnabled()
        tap(replace)
        ui.onNodeWithText("Import").performClick()
        waitFor("1 imported · 0 duplicates skipped")
        assertEquals(original, store.session(original.night.id))
        assertTrue(clock.book.alarms.isEmpty())
    }

    @Test fun aPreferenceChangeOnlyBlocksReplacingThosePreferences() {
        loadExample()
        tap("Restore settings")
        tap("Re-enable optional sensors")
        tap("Record new audio clips")
        tap("Restore automatic starts")
        val changed = store.configure { it.copy(goalMin = 390) }
        val warning = "Your data changed. Review the import again."
        waitFor(warning)
        ui.onNodeWithText("Import").assertIsNotEnabled()
        tap("Restore settings")
        ui.onNodeWithText(warning).assertDoesNotExist()
        ui.onNodeWithText("Import").assertIsEnabled()
        val review = ui.runOnIdle { requireNotNull(model.review) }
        assertEquals(RestoreOptions(), review.options)
        ui.onNodeWithText("Import").performClick()
        waitFor("1 imported · 0 duplicates skipped")
        assertEquals(changed, store.state.value.prefs)
        assertEquals(original, store.session(original.night.id))
    }

    @Test fun staleOrCanceledExportResultsCannotSaveADifferentDiaryOrPlaintextBackup() {
        val uri = document("summary.pdf")
        val diary = Trends(listOf(original.night), 480, 7, original.night.date).diary()
        perform { pendingDiary = diary; exportDiary(null); exportDiary(uri) }
        assertFalse(File(folder, "summary.pdf").exists())
        perform { exportProtected(document("no-passphrase.xpsleep"), false) }
        assertFalse(File(folder, "no-passphrase.xpsleep").exists())
        perform { pendingDiary = diary; exportDiary(uri) }
        val header = ByteArray(5)
        File(folder, "summary.pdf").inputStream().use { assertEquals(5, it.read(header)) }
        assertEquals("%PDF-", header.decodeToString())
        perform { export(document("plain.zip"), csv = false, audio = false) }
        File(folder, "plain.zip").inputStream().use { input ->
            Archive.prepare(input, folder).use { batch ->
                assertEquals(previous, batch.nights.map { it.id }.toSet())
                assertFalse(requireNotNull(batch.info).audio)
            }
        }
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }
}
