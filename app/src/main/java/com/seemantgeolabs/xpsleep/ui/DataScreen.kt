package com.seemantgeolabs.xpsleep.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.ImportReview
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.platform.OpenLocalDocument
import com.seemantgeolabs.xpsleep.platform.SaveLocalDocument
import java.time.LocalDate

@Composable
fun DataScreen(vm: SleepModel, data: Library) {
    var includeClips by rememberSaveable { mutableStateOf(true) }
    var protect by rememberSaveable { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val date = LocalDate.now()
    val history = data.history
    val clips = history.sumOf { it.clipCount }
    val createBackup = rememberLauncherForActivityResult(SaveLocalDocument("application/zip")) {
        it?.let { uri -> vm.export(uri, csv = false, audio = includeClips) }
    }
    val createProtected = rememberLauncherForActivityResult(SaveLocalDocument("application/octet-stream")) {
        vm.exportProtected(it, includeClips)
    }
    val createCsv = rememberLauncherForActivityResult(SaveLocalDocument("text/csv")) {
        it?.let { uri -> vm.export(uri, csv = true, audio = false) }
    }
    val choose = rememberLauncherForActivityResult(OpenLocalDocument()) { it?.let(vm::prepare) }
    val idle = vm.operation == null && data.active == null
    Body {
        Text("${quantity(history.size, "entry", "entries")} · ${quantity(clips, "clip")}", style = face.titleLarge)
        Gap()
        Hint("Your data stays on this phone. Uninstalling removes it. Back up before replacing your phone or reinstalling.")
        Gap()
        Banner("CSV and plain ZIP files contain private data. Save them in a folder on this device.",
            Icons.Rounded.Lock, warn = true)
        if (data.active != null) { Gap(); Hint("Finish tracking to back up or import.") }
        Section("Full backup")
        Hint("Includes entries, sensor readings, events, preferences and regular alarms. Reconnect accessories and reselect external alarm files on a new phone.")
        if (clips > 0) Toggle("Include audio clips", includeClips) { includeClips = it }
        Toggle("Encrypt backup", protect, if (protect) "Protect the file with a passphrase." else "Save a plain ZIP.") { protect = it }
        Gap()
        Primary("Save backup", Icons.Rounded.FolderZip, enabled = idle) {
            if (protect) creating = true else createBackup.launch("XP-Sleep-$date.zip")
        }
        Section("Spreadsheet")
        Hint("One row per sleep entry, including times, sensor averages, tags and notes. Use a full backup for timelines and audio.")
        Gap()
        Secondary("Export CSV", Icons.Rounded.Download, Modifier.fillMaxWidth(),
            enabled = history.isNotEmpty() && vm.operation == null) { createCsv.launch("XP-Sleep-$date.csv") }
        Section("Import or restore")
        Hint("Choose an XP-Sleep backup or CSV. For Sleep as Android, choose sleep-export.zip or sleep-export.csv to import your history. Review the entries before saving.")
        Gap()
        Secondary("Choose file", Icons.Rounded.UploadFile, Modifier.fillMaxWidth(), enabled = idle) { choose.launch(arrayOf("*/*")) }
        vm.operation?.let { Gap(); Hint("$it…") }
        if (history.isNotEmpty()) Cleanup(vm, data, idle, clips)
    }
    if (creating) PassphraseDialog(true, false, "", { creating = false }) { password ->
        vm.protectExport(password)
        creating = false
        createProtected.launch("XP-Sleep-$date.xpsleep")
    }
    if (vm.needsPassphrase) PassphraseDialog(false, vm.operation != null, vm.unlockError, vm::cancelImport, vm::unlock)
    vm.review?.let { ImportPreview(vm, it, data) }
}

@Composable
private fun PassphraseDialog(create: Boolean, busy: Boolean, error: String, cancel: () -> Unit, accept: (CharArray) -> Unit) {
    // Keep the passphrase out of saved instance state, process recovery and screenshots.
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    val match = password.length <= ProtectedBackup.MAX_CHARS &&
        (!create || password.length >= ProtectedBackup.MIN_CHARS && password == repeat)
    val title = if (create) "Encrypt backup" else "Open encrypted backup"
    val action = if (create) "Choose folder" else "Open"
    AlertDialog(onDismissRequest = { if (!busy) cancel() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (create) Hint("Use at least ${ProtectedBackup.MIN_CHARS} characters. Save your passphrase separately. XP-Sleep can’t recover it.")
                PasswordField("Passphrase", password) { password = it }
                if (create) {
                    PasswordField("Repeat passphrase", repeat) { repeat = it }
                }
                PasswordFeedback(busy, error, repeat, password)
            }
        }, confirmButton = {
            Button({ accept(password.toCharArray()); password = ""; repeat = "" },
                enabled = !busy && match && password.isNotBlank()) { Text(action) }
        }, dismissButton = { TextButton(cancel, enabled = !busy) { Text("Cancel") } })
}

@Composable
private fun PasswordFeedback(busy: Boolean, error: String, repeat: String, password: String) {
    when {
        busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
        maxOf(password.length, repeat.length) > ProtectedBackup.MAX_CHARS ->
            Hint("Use at most ${ProtectedBackup.MAX_CHARS} characters.", color = palette.error)
        error.isNotEmpty() -> Hint(error, color = palette.error)
        repeat.isNotEmpty() && password != repeat -> Hint("The passphrases differ.", color = palette.error)
    }
}

@Composable
private fun PasswordField(label: String, value: String, change: (String) -> Unit) {
    Gap()
    OutlinedTextField(value, change, Modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
}

@Composable
private fun Cleanup(vm: SleepModel, data: Library, idle: Boolean, clips: Int) {
    var confirm by remember(data.revision, idle) { mutableStateOf("") }
    Section("Storage")
    if (clips > 0) TextButton({ confirm = "clips" }, enabled = idle) { Text("Delete all audio clips", color = palette.error) }
    TextButton({ confirm = "history" }, enabled = idle) { Text("Delete sleep history", color = palette.error) }
    if (confirm.isNotEmpty()) {
        val audio = confirm == "clips"
        val recordings = quantity(clips, "clip")
        val entries = quantity(data.history.size, "entry", "entries")
        Confirm(if (audio) "Delete all clips?" else "Delete your sleep history?",
            if (audio) "Permanently delete $recordings, including starred clips? Your entries and event labels will stay."
            else "Permanently delete $entries, their notes and $recordings? Your settings and alarms will stay.",
            "Delete", { confirm = "" }, true) {
            confirm = ""
            vm.work("Deleting", { vm.store.clearHistory(data, audio) }) { vm.show("Deleted") }
        }
    }
}

@Composable
private fun ImportPreview(vm: SleepModel, review: ImportReview, data: Library) {
    val clock by vm.clock.state.collectAsStateWithLifecycle()
    val busy = vm.operation != null
    val canImport = !busy && review.canImport(data, clock.alarms)
    AlertDialog(onDismissRequest = { if (!busy) vm.cancelImport() }, title = { Text("Review import") },
        text = {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            else ReviewChanges(vm, review, data, clock.alarms)
        },
        confirmButton = { Button(vm::applyImport, enabled = canImport) { Text("Import") } },
        dismissButton = { TextButton({ vm.cancelImport() }, enabled = !busy) { Text("Cancel") } })
}

@Composable
private fun ReviewChanges(vm: SleepModel, review: ImportReview, data: Library, alarms: List<Alarm>) {
    val options = review.options
    Column(Modifier.verticalScroll(rememberScrollState())) {
        when {
            data.active != null -> Hint("Finish tracking before importing.", color = palette.error)
            data.changedSince(review.original, options.preferences) -> {
                Hint("Your data changed. Review the import again.", color = palette.error)
                TextButton(vm::refreshReview) { Text("Review again") }
            }
            vm.importError.isNotEmpty() -> Hint(vm.importError, color = palette.error)
        }
        ImportEntries(review)
        review.batch.info?.let { info ->
            Gap()
            Toggle("Restore settings", options.preferences, "Replace your current preferences.", onChange = review::preferences)
            Toggle("Replace alarm schedule", options.alarms, replacementText(alarms, info.alarms)) {
                review.alarms(if (it) alarms else null)
            }
            if (review.alarmsChanged(alarms)) {
                Hint("Your alarms changed. Review the schedule again or turn off replacement.", color = palette.error)
            }
            RestoreConsent(info, options, review::sensors, review::recordClips, review::automation)
        }
    }
}

@Composable
private fun ImportEntries(review: ImportReview) {
    val options = review.options
    val plan = review.plan
    Text(review.batch.format, style = face.titleMedium)
    Gap()
    ImportCounts(plan)
    if (plan.matches.isNotEmpty()) Toggle("Replace ${quantity(plan.matches.size, "matching entry", "matching entries")}",
        options.replaceMatches, "Overwrite entries with the same ID and start time. This replaces their notes, readings and recordings.",
        onChange = review::replace)
    val overlaps = remember(plan, options.replaceMatches) { plan.overlappingCount(options.replaceMatches) }
    if (overlaps > 0) {
        Gap()
        Hint("Incoming entries with overlapping times: $overlaps. Review them in Journal → Overlaps. Trends skip the affected days.",
            color = palette.tertiary)
    }
    val pending = remember(plan, options.replaceMatches) { plan.pending(options) }
    val recordings = remember(pending) { pending.sumOf { it.clipCount } }
    if (recordings > 0) Toggle("Import ${quantity(recordings, "audio clip")}", options.audio,
        "Retention starts today for new clips. Starred clips stay until you delete them.", onChange = review::audio)
    if (options.replaceMatches && plan.localClips > 0) {
        val count = quantity(plan.localClips, "saved audio clip")
        val audio = options.audio && remember(plan) { plan.matches.any { it.clipCount > 0 } }
        val warning = if (audio) "Matching entries contain $count. Only clips in the backup will remain."
            else "Replacing these entries will delete $count."
        Hint("$warning This includes starred clips.", color = palette.error)
    }
    val adjusted = remember(pending) { pending.count { it.importedAdjustmentApplied } }
    if (adjusted > 0) {
        Gap()
        Hint("Sleep time excludes settling, pauses and awake time in ${quantity(adjusted, "entry", "entries")} " +
            "based on the Sleep as Android adjustment.")
    }
}

private fun replacementText(current: List<Alarm>, saved: List<Alarm>): String {
    val timers = current.count { it.kind != AlarmKind.REGULAR }
    val load = "Load ${quantity(saved.size, "saved alarm")}."
    if (current.isEmpty()) return load
    val remove = "Remove ${quantity(current.size, "current alarm")}."
    val detail = if (timers == 0) "" else " This includes ${quantity(timers, "pending timer")}."
    return "$remove$detail $load"
}

@Composable
private fun ImportCounts(plan: RestorePlan) {
    val added = quantity(plan.additions.size, "new entry", "new entries")
    val skipped = plan.conflicts + plan.matches.size
    Text("$added · ${quantity(skipped, "duplicate")}")
    when {
        plan.matches.isNotEmpty() -> Hint("XP-Sleep skips duplicates unless you choose to replace matching entries.")
        skipped > 0 -> Hint("XP-Sleep will skip entries with the same ID or start time.")
    }
}

@Composable
private fun RestoreConsent(info: BackupInfo, options: RestoreOptions, sensors: (Boolean) -> Unit, clips: (Boolean) -> Unit,
                           automation: (Boolean) -> Unit) {
    val p = info.preferences
    if (options.preferences && (p.noise || p.sonar || p.bluetoothSelected)) {
        Toggle("Re-enable optional sensors", options.sensors,
            "Saved setup: ${sensorSummary(p.copy(timerOnly = false))}. Sonar emits a high-frequency tone. Ask everyone nearby before using the microphone.",
            onChange = sensors)
        if (options.sensors && p.clips) Toggle("Record new audio clips", options.recordClips,
            "Clips can contain conversations. Get permission from everyone nearby first.", onChange = clips)
    }
    val scheduled = p.autoTrack || p.autoSound || p.bedside.autoOpen || p.flipPause || p.lucidMin > 0 ||
        p.alarmDefaults.options.smartStart || p.nudge && options.sensors
    if (options.preferences && scheduled || options.alarms && info.alarms.any { it.options.smartStart }) {
        Toggle("Restore automatic starts", options.automation,
            "Allow saved settings for automatic tracking, wind-down sounds, the bedside clock, flip to pause, snore cues and dream cues.", onChange = automation)
    }
}
