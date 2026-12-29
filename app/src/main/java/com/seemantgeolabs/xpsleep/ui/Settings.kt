package com.seemantgeolabs.xpsleep.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.*
import com.seemantgeolabs.xpsleep.alarms.ScheduleProblem
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.*

@Composable
fun SettingsScreen(vm: SleepModel) {
    val prefs = LocalPrefs.current
    Body {
        ListRow(Icons.Rounded.Bedtime, "Sleep schedule", "${minutesText(prefs.goalMin)} goal · ${clockLabel(prefs.bedtime)} bedtime") { vm.go(Page.GOALS) }
        ListRow(Icons.Rounded.Sensors, "Tracking setup", sensorSummary(prefs)) { vm.go(Page.SENSORS) }
        ListRow(Icons.Rounded.Tune, "Alarm defaults", "Sound, snooze and wake-up tasks for new alarms") { vm.go(Page.ALARM_DEFAULTS) }
        ListRow(Icons.Rounded.Verified, "Alarm check", "Permissions, volume and test alarm") { vm.go(Page.HEALTH) }
        ListRow(Icons.Rounded.FolderOpen, "Your data", "Back up, restore, import or export CSV") { vm.go(Page.DATA) }
        ListRow(Icons.Rounded.Flight, "Travel plan", "Adjust your schedule across time zones") { vm.go(Page.TRAVEL) }
        ReportSettings(vm, prefs.reports)
        HorizontalDivider(color = palette.outlineVariant)
        Section("Appearance")
        ScreenSettings(vm, prefs.screens)
        Gap()
        Text("Theme", Modifier.revealResult("Theme"), style = face.titleMedium)
        Choices(ThemeMode.entries, prefs.theme, {
            when (it) {
                ThemeMode.DAY -> "Day"
                ThemeMode.NIGHT -> "Night"
                ThemeMode.BLACK -> "Black"
                ThemeMode.SYSTEM -> "System"
            }
        }) { mode -> vm.settings { it.copy(theme = mode) } }
        Gap()
        Text("Clock format", Modifier.revealResult("Clock format"), style = face.titleMedium)
        Choices(listOf(null, true, false), prefs.use24h, { when (it) {
            true -> "24-hour"; false -> "12-hour"; null -> "System"
        } }) { mode -> vm.settings { it.copy(use24h = mode) } }
        Gap()
        BedsideSettings(vm, prefs.bedside)
        Section("Privacy")
        Toggle("Hide screen contents", prefs.privacyScreen, "Block screenshots, casting and previews in recent apps.") { value ->
            vm.settings { it.copy(privacyScreen = value) }
        }
        Hint("Your journal stays in this app’s storage. Android backup is off. You choose where to save exported files.")
        Gap()
        ListRow(Icons.Rounded.Info, "About XP-Sleep", "How estimates work, privacy and licenses") { vm.go(Page.ABOUT) }
    }
}

@Composable
fun GoalsScreen(vm: SleepModel) {
    val prefs = LocalPrefs.current
    val plan = prefs.bedtimeStart()
    var auto by rememberReview(prefs.autoTrack to plan)
    var tagDraft by rememberReview<List<String>, String?>(prefs.favoriteTags, null)
    Body {
        SliderRow("Nightly goal", prefs.goalMin, 60..960, 15, minutesText(prefs.goalMin), ::minutesText) { value ->
            vm.settings { it.copy(goalMin = value) }
        }
        TimeRow("Bedtime", prefs.bedtime, Icons.Rounded.Bedtime) { value -> vm.settings { it.copy(bedtime = value) } }
        Hint("For ${minutesText(prefs.goalMin)} in bed, wake at ${clockLabel(prefs.bedtime + prefs.goalMin)}. Set a wake-up alarm separately.")
        Gap()
        Secondary("Set wake-up alarm", Icons.Rounded.AddAlarm) { vm.go(Page.ALARM_EDIT) }
        Gap()
        GoalLink(vm, prefs.personalGoal)
        Section("Evening routine")
        RoutineDays(vm, prefs)
        Gap()
        BedtimeReminder(vm, prefs)
        Toggle("Start at bedtime", prefs.autoTrack,
            if (prefs.timerOnly) "Run a sleep timer on scheduled nights." else "Track phone motion on scheduled nights.") { enabled ->
            if (enabled) auto = true else vm.settings { it.copy(autoTrack = false) }
        }
        if (prefs.autoTrack) StartConditions(vm, prefs)
        Gap()
        if (!prefs.timerOnly) SettlingTime(vm, prefs.delayMin)
        OvernightOptions(vm, prefs)
        val favorites = prefs.favoriteTags.joinToString(", ")
        ListRow(Icons.Rounded.Sell, "Favorite tags", favorites) { tagDraft = favorites }
        AutomaticTags(vm, prefs.autoTags)
    }
    tagDraft?.let { input ->
        AlertDialog(onDismissRequest = { tagDraft = null }, title = { Text("Favorite tags") },
            text = { OutlinedTextField(input, { tagDraft = it.limitedTo(1350) }, label = { Text("Separate with commas") }) },
            confirmButton = { TextButton({
                vm.settings { it.withFavorites(prefs.favoriteTags, input) }
                tagDraft = null
            }) { Text("Save") } })
    }
    if (auto) Confirm("Start tracking on scheduled nights?",
        "XP-Sleep shows a notification at bedtime. You can set a screen-off delay before recording. Unlock the phone once after restarting.",
        "Enable", { auto = false }) {
        vm.userAction = { vm.settings { it.enableAutoStart(plan) } }
        auto = false
    }
}

@Composable
private fun SettlingTime(vm: SleepModel, minutes: Int) {
    Text("Time to settle in", style = face.titleMedium)
    Hint("Exclude these first minutes from sleep estimates.")
    Choices(listOf(0, 5, 10, 15, 20, 30, 45), minutes, { if (it == 0) "None" else "$it min" }) { value ->
        vm.settings { it.copy(delayMin = value) }
    }
}

@Composable
private fun BedtimeReminder(vm: SleepModel, prefs: Preferences) {
    Text("Remind me before bed", style = face.titleMedium)
    Choices(listOf(-1, 0, 15, 30, 45, 60), prefs.remindMin,
        { if (it == -1) "Off" else if (it == 0) "At bedtime" else "$it min" }) { value ->
        if (value < 0) vm.settings { it.copy(remindMin = value) }
        else vm.userAction = { vm.settings { it.copy(remindMin = value) } }
    }
}

@Composable
private fun OvernightOptions(vm: SleepModel, prefs: Preferences) {
    Section("During the night")
    Toggle("End tracking on dismissal", prefs.stopOnDismiss, "Snoozing keeps the session open.") { value ->
        vm.settings { it.copy(stopOnDismiss = value) }
    }
    AutoEnd(vm, prefs)
    Gap()
    if (prefs.timerOnly) {
        Hint("Settling time and dream cues are off while you use Timer only.")
        return
    }
    DreamOptions(vm, prefs)
}

@Composable
fun HealthScreen(vm: SleepModel) {
    val context = LocalContext.current
    val access = rememberAlarmAccess()
    val schedule by vm.clock.state.collectAsStateWithLifecycle()
    val restricted = !context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    fun system(action: String) {
        runCatching { context.startActivity(Intent(action)) }.onFailure { context.appSettings() }
    }
    Body {
        schedule.problem?.let { RetrySchedule(vm, it) }
        schedule.armed?.let { due -> CheckNextAlarm(vm, access, due) }
        Hint("Test the alarm on your phone with the screen locked before relying on it. Keep a backup alarm until you’ve tried an overnight session.")
        Gap()
        CheckRow("Exact alarms", access.exact, "Allow alarms and reminders") {
            if (Build.VERSION.SDK_INT >= 31 && !vm.clock.exact) context.appSettings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            else context.appSettings()
        }
        CheckRow("Alarm notifications", access.notifications,
            "Allow notifications and pop-ups") {
            context.notificationSettings(WAKE)
        }
        CheckRow("Full-screen alarms", access.fullScreen, "Allow on the lock screen") {
            if (Build.VERSION.SDK_INT >= 34) context.appSettings(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
            else context.appSettings()
        }
        CheckRow("Alarm volume", access.volume > 0, "Muted", "${access.volume} of ${access.maximum}") { system(Settings.ACTION_SOUND_SETTINGS) }
        CheckRow("Do Not Disturb", access.interruption == AlarmInterruption.ALLOWED,
            "Check that alarms are allowed", "Alarms allowed") { system(Settings.ACTION_SOUND_SETTINGS) }
        CheckRow("Battery limits", !restricted, "Review background use for overnight tracking", "Unrestricted") { context.appSettings() }
        Gap()
        Primary("Test alarm now", Icons.Rounded.AlarmOn) {
            vm.userAction = { vm.test(Alarm(fadeSec = 8, volume = 60)) }
        }
        Gap()
        Secondary("Schedule a 1-minute test", Icons.Rounded.Timer, Modifier.fillMaxWidth()) {
            vm.userAction = {
                if (!vm.clock.exact) vm.show("Allow exact alarms first.")
                else vm.editAlarm(Alarm(title = "Alarm check", kind = AlarmKind.TEST, fixed = now() + MINUTE,
                    fadeSec = 5, volume = 60, smartMin = 0, snoozes = 0))
            }
        }
        Gap()
        Hint("Lock your phone after scheduling. A test stops after one minute. Force-stopping the app cancels Android alarms until you open it again.")
    }
}

internal fun Context.notificationSettings(channel: String) {
    val action = if (notifications().areNotificationsEnabled()) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
        else Settings.ACTION_APP_NOTIFICATION_SETTINGS
    val intent = Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, channel)
    runCatching { startActivity(intent) }.onFailure { appSettings() }
}

@Composable
private fun RetrySchedule(vm: SleepModel, issue: ScheduleProblem) {
    Banner(issue.message, warn = true, action = "Try again") {
        vm.work("Updating alarms", { vm.clock.reschedule(foreground = true) }) {
            if (vm.clock.book.problem == null) vm.show("Alarm schedule updated.")
        }
    }
    Gap()
}

@Composable
private fun CheckNextAlarm(vm: SleepModel, access: AlarmAccess, due: Due) {
    val alarm = due.alarm
    val output = if (alarm.tone == Tone.SILENT) alarm.tone.label else {
        val vibration = if (alarm.vibrate && access.vibrator) " · vibration" else ""
        "${alarm.soundLabel} · ${alarm.volume}%$vibration"
    }
    val edit: (() -> Unit)? = if (alarm.kind == AlarmKind.REGULAR) ({ vm.go(Page.ALARM_EDIT, alarm.id) }) else null
    ListRow(Icons.Rounded.Alarm, "Next alarm · ${scheduledTime(due.at)}", output, onClick = edit)
    PlaybackSummary(alarm)
    access.warning(alarm)?.let { Banner(it.message, warn = true) }
    Gap()
}

@Composable
private fun CheckRow(label: String, ok: Boolean, warning: String, ready: String = "Allowed", tap: () -> Unit) {
    ListRow(if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, label, if (ok) ready else warning,
        color = if (ok) palette.primary else palette.tertiary, onClick = tap)
}

@Composable
fun AboutScreen() {
    val context = LocalContext.current
    var license by rememberSaveable { mutableStateOf(false) }
    var font by rememberSaveable { mutableStateOf(false) }
    Body {
        Text("XP-Sleep ${BuildConfig.VERSION_NAME}", style = face.headlineSmall)
        Hint("Seemant Geo Labs · MIT License")
        Section("How tracking works")
        Text("Every 30 seconds, XP-Sleep combines motion, echoes and available heart readings. It labels rest, movement and likely awake time. Very still means several quiet minutes. A phone cannot confirm sleep stages.")
        Gap()
        Text("Your pulse can stay steady while you’re awake. With pulse alone, XP-Sleep can overestimate sleep and miss awakenings. Check the timeline against what you remember.")
        Gap()
        Text("A brief signal can appear on a chart without counting toward sleep. Motion and pulse each need readings covering at least half the interval. Sonar needs clear echoes in at least 80% of frames.")
        Gap()
        val weight = LocalPrefs.current.reports.durationWeight
        Text("A smart alarm can ring early after renewed activity in the wake window. The scheduled time remains the deadline. Your score gives up to $weight points for reaching your goal and ${100 - weight} for estimated sleep efficiency.")
        Section("Reading the results")
        Text("Breathing estimates use repeated changes in a stable sonar echo. Pulse and oxygen come from your sensor. HRV is the root mean square of successive differences between beat intervals.")
        Gap()
        Text("Sound recognition can confuse other people, pets and playback with your sounds. Levels are relative to the microphone’s digital range (dBFS). A value nearer zero is louder.")
        Gap()
        Banner("These are wellness estimates. XP-Sleep can’t diagnose sleep apnea, monitor emergencies or replace medical assessment.", Icons.Rounded.HealthAndSafety)
        Section("Data and licenses")
        Hint("The app has no internet permission. It stores the alarm schedule where Android can read it after a reboot. Your journal and clips require the phone’s first unlock.")
        Gap()
        Text(remember { context.assets.open("NOTICE.txt").bufferedReader().use { it.readText() } }, style = face.bodyMedium)
        TextButton({ license = !license }) { Text(if (license) "Hide license" else "Read Apache License 2.0") }
        if (license) SelectionContainer {
            Text(remember { context.assets.open("Apache-2.0.txt").bufferedReader().use { it.readText() } }, style = face.bodySmall)
        }
        TextButton({ font = !font }) { Text(if (font) "Hide font license" else "Read font license") }
        if (font) SelectionContainer {
            Text(remember { context.assets.open("Manrope-OFL.txt").bufferedReader().use { it.readText() } }, style = face.bodySmall)
        }
    }
}
