package com.seemantgeolabs.xpsleep.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.Page
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.alarms.ScanTask
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
fun AlarmsScreen(vm: SleepModel) {
    val clock by vm.clock.state.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val now = tick(MINUTE)
    val next = clock.planned
    val order = LocalPrefs.current.screens.alarmOrder
    val alarms = remember(clock.alarms, clock.deadlines, now, order) {
        clock.alarms.ordered(order, now, deadlines = clock.deadlines)
    }
    val exact = remember(vm.needsRefresh, clock.planned) { vm.clock.exact }
    var nap by rememberSaveable { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(start = Side, end = Side, top = 4.dp, bottom = 32.dp)) {
        item {
            NextAlarm(next, now, exact && clock.armed != null)
            Gap(18)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Primary("Add alarm", Icons.Rounded.Add, Modifier.weight(1.3f)) { vm.go(Page.ALARM_EDIT) }
                Secondary("Nap", Icons.Rounded.Timer, Modifier.weight(0.85f)) { nap = true }
            }
            Gap(10)
            AlarmWarning(vm, clock)
            if (library.active == null && alarms.none { it.kind == AlarmKind.GOAL }) GoalAlarmAction(vm, clock)
            AlarmWeek(vm, alarms, now, library.active, clock.deadlines)
        }
        items(alarms, key = { it.id }) { alarm ->
            AlarmItem(vm, alarm, now, clock.deadlines[alarm.id] ?: alarm.next(now), library.active)
            HorizontalDivider(color = palette.outlineVariant)
        }
        item {
            Section("Plan your wake-up")
            ListRow(Icons.Rounded.Verified, "Alarm check", "Review access and test the lock screen") { vm.go(Page.HEALTH) }
            ListRow(Icons.Rounded.NightsStay, "Bedtime reminders", "Schedule a reminder or start tracking automatically") { vm.go(Page.GOALS) }
            Gap()
            if (LocalPrefs.current.timerOnly) Hint("Timer only is on. Alarms ring at the scheduled time. Turn on sensor tracking for smart wake-up.")
            else Hint("With smart wake-up, renewed activity after a quiet spell can wake you early. Without tracking, the alarm rings at the scheduled time.")
        }
    }
    if (nap) NapDialog(vm) { nap = false }
}

@Composable
private fun NextAlarm(next: Due?, now: Long, exact: Boolean) {
    if (next == null) {
        Hint("Set a wake time, or start a nap with its own alarm.")
        return
    }
    Text(if (exact) next.countdown(now, "Next alarm") else "Alarm scheduling is off",
        style = face.titleMedium, color = if (exact) palette.primary else palette.tertiary)
    if (exact) Hint("${next.at.local().format(stamp("EEE, MMM d"))} at ${scheduledTime(next.at)} · ${next.alarm.label}")
}

@Composable
private fun AlarmItem(vm: SleepModel, a: Alarm, at: Long, next: Long?, run: Running?) {
    val regular = a.kind == AlarmKind.REGULAR
    val current = if (a.kind == AlarmKind.CHECK) tick() else at
    val edit = if (regular) Modifier.clickable(role = Role.Button) { vm.go(Page.ALARM_EDIT, a.id) } else Modifier
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).then(edit).padding(vertical = 6.dp)) {
                AlarmSummary(a, next, run)
            }
            if (regular) PaddedIcon(Icons.Rounded.ContentCopy, "Copy ${a.label}") { vm.go(Page.COPY_ALARM, a.id) }
            AlarmSwitch(vm, a, current)
        }
        if (next != null && next <= current) Hint("Due now", color = palette.tertiary)
        else if (a.days != 0 && next != null) SkipAction(vm, a, at, next)
        a.checkOpensAt?.takeIf { it > current }?.let { Hint("Confirm from ${scheduledTime(it)}") }
    }
}

@Composable
private fun AlarmSummary(a: Alarm, next: Long?, run: Running?) {
    val time = a.fixed?.let { timeLabel(it) } ?: clockLabel(a.minute)
    val date = if (a.days == 0 && next != null) next.local().format(stamp("EEE, MMM d")) else a.repeatLabel()
    Text(time, color = if (a.enabled) palette.onSurface else palette.onSurfaceVariant, style = face.displaySmall)
    Text("${a.label} · $date", style = face.titleSmall)
    AlarmSignal(a)
    ScheduleLabel(a, next)
    if (a.hasSmartWindow(LocalPrefs.current, run)) Hint("Smart wake-up · ${a.smartMin} min")
}

@Composable
private fun ScheduleLabel(alarm: Alarm, next: Long?) {
    val resume = alarm.repeat.resumeDay
    if (resume != null && resume > LocalDate.now().toEpochDay()) {
        Hint("Paused until ${LocalDate.ofEpochDay(resume).format(stamp("MMM d"))}", color = palette.tertiary)
    }
    val local = next?.local(LocalZone.current) ?: return
    val shifted = alarm.fixed == null && local.toLocalTime().minutes() != alarm.minute
    if (shifted || local.repeatedTime || local.toLocalDate().toEpochDay() in alarm.repeat.exceptions) {
        Hint("Next · ${local.format(stamp("MMM d"))} at ${scheduledTime(next)}", color = palette.primary)
    }
}

@Composable
private fun AlarmSwitch(vm: SleepModel, a: Alarm, at: Long) {
    if (a.kind == AlarmKind.GOAL) {
        val deadline = requireNotNull(a.fixed)
        var reviewed by rememberSaveable(a.id, deadline) { mutableStateOf<Long?>(null) }
        TextButton({ reviewed = deadline }) { Text("Cancel") }
        if (reviewed == deadline) Confirm("Cancel sleep goal alarm?",
            "Remove the alarm for ${wakeTime(deadline)}. Tracking and other alarms will continue.", "Cancel alarm",
            { reviewed = null }, true, "Keep alarm") {
            reviewed = null
            vm.deleteAlarm(a)
        }
        return
    }
    if (a.kind != AlarmKind.REGULAR) {
        if (a.kind == AlarmKind.CHECK) WakeCheckAction(vm, a, at)
        else TextButton({ vm.deleteAlarm(a) }) { Text("Cancel") }
        return
    }
    Switch(a.enabled, { on ->
        val changed = a.copy(enabled = on, skipDay = null)
        if (!on) vm.editAlarm(changed, a)
        else if (vm.clock.exact) vm.userAction = { vm.editAlarm(changed, a) }
        else vm.go(Page.HEALTH)
    })
}

@Composable
private fun SkipAction(vm: SleepModel, a: Alarm, at: Long, next: Long) {
    val skipped = a.skipDay?.let { key ->
        val day = LocalDate.ofEpochDay(key)
        a.copy(skipDay = null).minuteOn(day)?.let { day.alarmAt(it, at) > at }
    } == true
    TextButton({
        vm.editAlarm(a.copy(skipDay = if (skipped) null else next.local().toLocalDate().toEpochDay()), a)
    }, contentPadding = PaddingValues(0.dp)) {
        Text(if (skipped) "Undo skip" else "Skip ${next.local().format(stamp("EEE, MMM d"))}")
    }
}

private val alarmSaver = draftSaver<Alarm>()

private fun initialAlarm(vm: SleepModel, id: String?, prefs: Preferences): Alarm {
    if (vm.route.page == Page.ALARM_DEFAULTS) return prefs.alarmDefaults
    vm.route.alarmRequest?.let { return it.draft(prefs) }
    val current = vm.clock.book.alarms.find { it.id == id } ?: return prefs.newAlarm()
    if (vm.route.page == Page.COPY_ALARM) return current.copy(
        id = newId(), date = null, skipDay = null, consumedDay = null, enabled = true,
    )
    return current
}

@Composable
fun AlarmEditor(vm: SleepModel, id: String?) {
    val prefs = LocalPrefs.current
    val defaults = vm.route.page == Page.ALARM_DEFAULTS
    val existing = id != null && vm.route.page == Page.ALARM_EDIT
    val state by vm.clock.state.collectAsStateWithLifecycle()
    val original = rememberSaveable(id, saver = alarmSaver) { initialAlarm(vm, id, prefs) }
    if (existing && (id != original.id || original !in state.alarms) && vm.operation == null) {
        Body {
            Banner("This alarm changed while you were editing. Reopen it to see the current schedule.",
                Icons.Rounded.Alarm, warn = true, action = "Go back", onClick = vm::back)
        }
        return
    }
    AlarmForm(vm, original, existing, defaults)
}

@Composable
private fun AlarmForm(vm: SleepModel, original: Alarm, existing: Boolean, defaults: Boolean) {
    val expected = original.takeIf { existing || defaults }
    var a by rememberSaveable(original.id, stateSaver = alarmSaver) { mutableStateOf(original) }
    var delete by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf("") }
    val change: (Alarm) -> Unit = { a = it; error = "" }
    val audio = rememberAlarmPicker(vm.audioDraft, original.id, { change(a.withSound(Tone.LOCAL, it)) }) {
        error = "Couldn’t keep access to that file. Your sound is unchanged. Choose another file on this phone."
    }
    Column(Modifier.fillMaxSize()) {
        Body(Modifier.weight(1f)) {
            AlarmHeading(vm.route.alarmRequest != null, defaults, a, change)
            AlarmFolds(vm, a, defaults, audio, change)
            Gap()
            Secondary("Test these settings", Icons.Rounded.PlayArrow, Modifier.fillMaxWidth(), audio != null) {
                error = validateAlarm(a)
                if (error.isEmpty()) vm.userAction = { vm.test(a) }
            }
            if (existing) {
                Toggle("Alarm enabled", a.enabled) { a = a.copy(enabled = it) }
                TextButton({ delete = true }) { Text("Delete alarm", color = palette.error) }
            }
            if (defaults) TextButton({ change(Preferences().alarmDefaults) }) { Text("Reset to original settings") }
        }
        if (audio == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else SaveBar(vm, a, expected, defaults, error) { error = it }
    }
    if (delete && expected != null) Confirm("Delete alarm?", "Remove this alarm and its snoozes?", "Delete", { delete = false }, true) {
        vm.deleteAlarm(expected)
    }
}

@Composable
private fun AlarmHeading(requested: Boolean, defaults: Boolean, alarm: Alarm, change: (Alarm) -> Unit) {
    if (requested) {
        Hint("Another app requested an alarm. Check the time and your wake-up settings before saving.")
        Gap()
    }
    if (defaults) Hint("These settings apply to new alarms. Existing alarms and nap timers keep their settings.")
    else AlarmTime(alarm, change)
}

@Composable
private fun SaveBar(vm: SleepModel, a: Alarm, expected: Alarm?, defaults: Boolean, error: String, update: (String) -> Unit) {
    HorizontalDivider(color = palette.outlineVariant)
    Column(Modifier.padding(horizontal = Side, vertical = 10.dp)) {
        if (error.isNotEmpty()) { Banner(error, warn = true); Gap() }
        else if (a.enabled && !defaults) {
            val next = a.next(tick(MINUTE))
            if (next != null) Hint("Next · ${next.local().format(stamp("EEE, MMM d"))} at ${scheduledTime(next)}",
                Modifier.padding(bottom = 8.dp))
        }
        AlarmSave(vm, a, expected, defaults, update)
    }
}

@Composable
private fun AlarmTime(a: Alarm, change: (Alarm) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val use24 = Local24.current
    Surface(onClick = {
        context.pickTime(a.minute, use24) { change(a.copy(minute = it, enabled = true, skipDay = null, consumedDay = null)) }
    }, color = palette.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 22.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(clockLabel(a.minute), Modifier.weight(1f), style = face.displayMedium, color = palette.primary)
            Icon(Icons.Rounded.Edit, "Change time", tint = palette.primary)
        }
    }
    Gap()
    OutlinedTextField(a.title, { change(a.copy(title = it.limitedTo(80))) }, Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        label = { Text("Alarm name") }, singleLine = true)
    Schedule(a, change)
}

@Composable
private fun AlarmSave(vm: SleepModel, a: Alarm, expected: Alarm?, defaults: Boolean, invalid: (String) -> Unit) {
    Primary(if (defaults) "Save defaults" else "Save alarm", Icons.Rounded.Check, enabled = vm.operation == null) {
        val error = validateAlarm(a)
        invalid(error)
        if (error.isEmpty()) {
            if (defaults) vm.saveDefaults(a, requireNotNull(expected))
            else if (a.enabled && !vm.clock.exact) vm.go(Page.HEALTH)
            else vm.userAction = { vm.editAlarm(a, expected) }
        }
    }
}

private fun validateAlarm(a: Alarm) = when {
    a.tone == Tone.LOCAL && a.audioUri.isBlank() -> "Choose an audio file first."
    a.challenge.needsScan && a.token.isBlank() -> "Scan your code or tag first."
    a.enabled && a.days == 0 && a.date != null && a.next(now()) == null -> "Choose a future date or select Next occurrence."
    else -> ""
}

/** Keep the picker at form level so folding the sound controls cannot lose its result. */
@Composable
private fun rememberAlarmPicker(draft: AudioDraft, id: String, apply: (String) -> Unit, failed: () -> Unit): (() -> Unit)? {
    val resolver = LocalContext.current.contentResolver
    var pending by rememberSaveable(id) { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(OpenLocalDocument()) { uri ->
        if (uri != null) pending = uri.toString()
    }
    val file = pending ?: return {
        runCatching { picker.launch(arrayOf("audio/*")) }.onFailure { failed() }
    }
    LaunchedEffect(file) {
        val granted = withContext(Dispatchers.IO) {
            runCatching { draft.select(resolver, file.toUri()) }.isSuccess
        }
        if (granted) apply(file) else failed()
        pending = null
    }
    return null
}

@Composable
private fun AlarmTone(a: Alarm, pick: () -> Unit, change: (Alarm) -> Unit) {
    Choices(Tone.entries, a.tone, { it.label }) { tone ->
        if (tone == Tone.LOCAL) pick()
        else change(a.withSound(tone))
    }
    if (a.tone == Tone.LOCAL) AlarmFileHint(a.audioUri)
    if (a.tone == Tone.SHUFFLE) Hint("Each alarm picks one of six built-in sounds. Backup alarms always use Pulse.")
    if (a.tone.supportsBeat) WakeTones(a, change)
}

@Composable
private fun AlarmFileHint(file: String) {
    val resolver = LocalContext.current.contentResolver
    val names by key(file) {
        produceState<List<String?>>(emptyList()) {
            value = withContext(Dispatchers.IO) { resolver.trackNames(Playlist(listOf(file))) }
        }
    }
    val name = names.firstOrNull()
    when {
        names.isEmpty() -> Hint("Checking the selected file…")
        name == null -> Hint("Check this file with Test these settings. If it can’t open, a built-in tone will play.", color = palette.tertiary)
        else -> Hint("$name · Tap Audio file to choose another.")
    }
}

@Composable
fun AlarmAudio(a: Alarm, pick: (() -> Unit)?, change: (Alarm) -> Unit) {
    if (pick == null) Hint("Checking file access…") else AlarmTone(a, pick, change)
    if (a.tone != Tone.SILENT) {
        SliderRow("Volume", a.volume, 5..100, 5, "${a.volume}%") { change(a.copy(volume = it)) }
        Hint("Relative to the phone’s alarm volume.")
        PlaybackTime("Fade in", a.fadeSec, allowOff = true) { change(a.copy(fadeSec = it)) }
    }
    Toggle("Vibrate", a.vibrate, enabled = a.tone != Tone.SILENT) {
        change(a.copy(vibrate = it, options = a.options.copy(soundDelaySec = 0)))
    }
    if (a.vibrate) VibrationSettings(a, change)
    RingLength(a, change)
    Toggle("Sunrise screen", a.sunrise, "Brighten the alarm screen gradually as it rings.") { change(a.copy(sunrise = it)) }
}

@Composable
fun Snoozing(a: Alarm, change: (Alarm) -> Unit) {
    SliderRow("Snooze limit", a.snoozes, 0..10, 1, if (a.snoozes == 0) "Off" else a.snoozes.toString()) {
        change(a.copy(snoozes = it))
    }
    if (a.snoozes > 0) {
        Choices(listOf(1, 3, 5, 7, 10, 15, 20), a.snoozeMin, { "$it min" }) { change(a.copy(snoozeMin = it)) }
        SnoozeRules(a, change)
        Toggle("Flip to snooze", a.options.flip, "Turn the phone over and leave it flat.") {
            change(a.copy(options = a.options.copy(flip = it)))
        }
        Toggle("Volume keys snooze", a.options.volumeKeys, "While the alarm screen is open.") {
            change(a.copy(options = a.options.copy(volumeKeys = it)))
        }
    }
    WakeCheckSettings(a, change)
}

@Composable
fun TaskSettings(a: Alarm, change: (Alarm) -> Unit) {
    Choices(Challenge.entries, a.challenge, { it.label }) {
        if (it != a.challenge) change(a.firstTask(it))
    }
    if (a.challenge.needsScan) {
        if (a.token.isEmpty()) {
            val item = when (a.challenge) {
                Challenge.BARCODE -> "Choose an EAN, UPC, Code 39 or Code 128 label."
                Challenge.NFC -> "Choose an NFC tag."
                else -> "Choose a QR code."
            }
            Hint("$item Keep it within safe reach in the morning. XP-Sleep saves only a fingerprint.")
            Gap()
            ScanTask(a.challenge) { change(a.copy(token = it)) }
        } else ListRow(Icons.Rounded.CheckCircle, "Saved · ${a.challenge.label}", "Tap to scan again") { change(a.copy(token = "")) }
    }
    if (a.challenge != Challenge.NONE) {
        ExtraTasks(a, change)
        Hint("Use the emergency stop if you can’t complete a task.")
    }
    if (a.tasks.any { it in additionalTasks }) {
        Choices(listOf(1, 2, 3), a.options.difficulty, { listOf("Easy", "Medium", "Hard")[it - 1] }) {
            change(a.copy(options = a.options.copy(difficulty = it)))
        }
    }
    if (a.challenge != Challenge.NONE && a.tone != Tone.SILENT) {
        Toggle("Offer lower volume", a.options.lowerDuringTask,
            "While solving a task, tap Lower sound once for up to 30 seconds. Vibration and backup alarms stay the same.") {
            change(a.copy(options = a.options.copy(lowerDuringTask = it)))
        }
    }
    Toggle("Hold to dismiss", a.options.hold, "Prevent a quick tap from stopping the alarm.") {
        change(a.copy(options = a.options.copy(hold = it)))
    }
}

@Composable
private fun ExtraTasks(alarm: Alarm, change: (Alarm) -> Unit) {
    val more = alarm.options.extraTasks
    fun update(list: List<Challenge>) = change(alarm.copy(options = alarm.options.copy(extraTasks = list)))
    if (more.isNotEmpty()) {
        Gap()
        Text("Task order", style = face.titleMedium)
        Hint("1. ${alarm.challenge.label} · Change above")
        more.forEachIndexed { index, task ->
            ListRow(null, "${index + 2}. ${task.label}", null, tail = {
                PaddedIcon(Icons.Rounded.RemoveCircleOutline, "Remove task ${index + 2}") {
                    update(more.toMutableList().apply { removeAt(index) })
                }
            })
        }
    }
    if (more.size == MAX_EXTRA_TASKS) return
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) {
            Icon(Icons.Rounded.Add, null)
            Spacer(Modifier.width(8.dp))
            Text("Add another task")
        }
        DropdownMenu(open, { open = false }) {
            for (task in additionalTasks) {
                DropdownMenuItem({ Text(task.label) }, onClick = {
                    open = false
                    update(more + task)
                })
            }
        }
    }
}
