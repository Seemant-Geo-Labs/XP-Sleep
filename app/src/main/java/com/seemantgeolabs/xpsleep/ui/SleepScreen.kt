package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.*
import com.seemantgeolabs.xpsleep.alarms.ClockState
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.platform.read
import com.seemantgeolabs.xpsleep.platform.timebase
import com.seemantgeolabs.xpsleep.tracking.Live
import com.seemantgeolabs.xpsleep.tracking.TrackingService

@Composable
fun SleepScreen(vm: SleepModel, data: Library, live: Live) {
    val clock by vm.clock.state.collectAsStateWithLifecycle()
    val running = live.running
    if (live.starting) Body {
        TimeScene()
        Gap()
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Gap()
        Hint("Starting sleep tracking…")
    }
    else if (running != null) key(running.id) { Tracking(vm, live, running.forDisplay(), clock) }
    else if (data.active != null) key(data.active.id) { Recover(vm, data.active, clock) }
    else key("ready") {
        var tags by rememberSaveable { mutableStateOf(listOf<String>()) }
        AdaptiveBody(overview = {
            TimeScene()
            Plan(vm, data.prefs, clock, live.waiting)
        }) {
            if (live.error != null) { Banner(live.error, warn = true); Gap() }
            AlarmWarning(vm, clock)
            LowBatteryHint(vm, data.prefs)
            SleepActions(vm, tags) { tags = it }
            Section("For tonight")
            ListRow(Icons.Rounded.Sensors, "Tracking setup", sensorSummary(data.prefs)) { vm.go(Page.SENSORS) }
            HorizontalDivider(color = palette.outlineVariant)
            GoalAlarmAction(vm, clock, tags)
            HorizontalDivider(color = palette.outlineVariant)
            ListRow(Icons.Rounded.GraphicEq, "Wind-down sounds",
                if (data.prefs.autoSound) "Play when tracking starts" else "Mix sounds or try guided breathing",
                color = palette.secondary) { vm.home(Page.SOUNDS) }
            data.prefs.personalGoal?.let { GoalLink(vm, it) }
            PreviousSleep(vm, data.history.firstOrNull())
        }
    }
}

/** Android may redraw the activity before the service has checkpointed a clock correction. */
@Composable
private fun Running.forDisplay(): Running {
    val current = clock ?: return this
    val shift = remember(current, clockShift, LocalClockRevision.current) { clockChange(current.read(), now()) }
    return if (shift == null) this else copy(clockShift = shift)
}

fun sensorSummary(p: Preferences): String {
    if (p.timerOnly) return "Timer only"
    val sensors = buildList {
        if (p.motion) add("Motion")
        if (p.sonar) add("Sonar")
        if (p.light) add("Light")
        if (p.usesBluetooth) add(when {
            p.oximeter == null -> "Bluetooth"
            p.bleAddress.isEmpty() -> "Oximeter"
            else -> "Bluetooth · Oximeter"
        })
        if (p.noise) add(if (p.clips) "Sound clips" else "Sound analysis")
    }
    return sensors.joinToString(" · ").ifEmpty { "No sensors selected" }
}

@Composable
private fun TimeScene(run: Running? = null) {
    val wall = tick(if (run == null) MINUTE else 1000)
    val at = run?.clock?.read() ?: (wall - (run?.clockShift ?: 0L))
    val progress = run?.let {
        val target = it.napMin.takeIf { minutes -> minutes > 0 } ?: it.prefs.goalMin
        ((at - it.start) / (target * MINUTE).toFloat()).coerceIn(0f, 1f)
    }
    var dim by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val available = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        val normal = minOf(maxWidth, 510.dp) / 1.57f
        val height = minOf(normal, maxOf(146.dp, available - 212.dp))
        val narrow = maxWidth < 348.dp || height < 215.dp
        Box(Modifier.widthIn(max = 510.dp).fillMaxWidth().heightIn(min = height)
            .clip(MaterialTheme.shapes.extraLarge).clickable(role = Role.Button, onClickLabel = "Open bedside clock") { dim = true }) {
            Horizon(Modifier.matchParentSize(), progress)
            SceneTime(run, at, narrow)
        }
    }
    if (dim) BedsideClock { dim = false }
}

@Composable
private fun SceneTime(run: Running?, at: Long, narrow: Boolean) {
    val large = LocalDensity.current.fontScale > 1.15f
    Column(Modifier.padding(start = 20.dp, top = if (narrow) 14.dp else 21.dp, end = 12.dp)) {
        if (run == null) WallClock(at.local(), large, narrow)
        else Text(elapsed(at - run.start), color = Color.White, style = if (large || narrow) face.headlineMedium else face.displaySmall)
        Text(sceneCaption(run, at), color = Color(0xFFE4EEFF), style = if (narrow) face.labelMedium else face.titleSmall,
            modifier = Modifier.padding(start = 2.dp))
    }
}

@Composable
private fun WallClock(local: java.time.ZonedDateTime, large: Boolean, narrow: Boolean) {
    val style = when {
        large -> face.displaySmall
        narrow -> face.displayMedium
        else -> face.displayLarge
    }
    Row(verticalAlignment = Alignment.Bottom) {
        Text(local.format(stamp(if (Local24.current) "HH:mm" else "h:mm")), color = Color.White,
            style = style)
        if (!Local24.current) Text(local.format(stamp("a")), color = Color.White, style = face.titleSmall,
            modifier = Modifier.padding(start = 7.dp, bottom = if (large) 4.dp else 10.dp))
    }
}

@Composable
private fun sceneCaption(run: Running?, at: Long) = when {
    run == null -> at.local().format(stamp("EEEE, MMM d"))
    run.resumeDue(at) -> "Timed pause ended"
    run.resumeAt != null -> "Resumes in ${elapsed(run.resumeAt - at)}"
    run.paused -> "Tracking paused"
    run.delayUntil > at -> "Settling in · ${elapsed(run.delayUntil - at)}"
    run.napMin > 0 -> "Nap · ${timeLabel(at + run.clockShift)}"
    else -> "Since ${timeLabel(run.start, java.time.ZoneId.of(run.zone))}"
}

@Composable
private fun Plan(vm: SleepModel, p: Preferences, clock: ClockState, waiting: BedtimeWindow?) {
    val now = tick(MINUTE)
    val next = clock.armed
    val plannedBed = p.schedule.next(now, p.bedtime)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 337.dp || LocalDensity.current.fontScale > 1.15f
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BedtimeItem(vm, p, next, plannedBed, compact)
            VerticalDivider(Modifier.height(46.dp), color = palette.outlineVariant)
            AlarmItem(vm, clock, now, compact)
        }
    }
    UpcomingTimes(next, p, now, plannedBed, waiting)
    waiting?.let { PendingBedtime(vm, it) }
}

@Composable
private fun RowScope.BedtimeItem(vm: SleepModel, p: Preferences, next: Due?, plannedBed: Long, compact: Boolean) {
    val wake = next?.takeIf { it.alarm.kind == AlarmKind.REGULAR }
    val plan = wake?.alarm?.bedtimePlan(p.bedtimeInputs())
    val goal = plan?.goal ?: p.goalMin
    val suggested = wake?.let { plan?.bedtime(it.at) ?: it.at - goal * MINUTE }
    val bedLabel = when {
        wake == null -> "Bedtime"
        wake.alarm.options.bedtimeRule == BedtimeRule.SMART -> "Smart bedtime"
        else -> "For ${minutesText(goal)}"
    }
    PlanItem(if (compact) null else Icons.Rounded.Bedtime, bedLabel, timeLabel(suggested ?: plannedBed),
        palette.secondary, Modifier.weight(1f)) {
        if (wake != null && plan != null) vm.go(Page.ALARM_EDIT, wake.alarm.id, "Bedtime reminder")
        else vm.go(Page.GOALS)
    }
}

@Composable
private fun RowScope.AlarmItem(vm: SleepModel, clock: ClockState, now: Long, compact: Boolean) {
    val next = clock.armed
    val alarmLabel = when {
        clock.planned == null -> "No alarm"
        next == null -> "Alarm off"
        next.at.local().toLocalDate() > now.local().toLocalDate().plusDays(1) -> next.at.local().format(stamp("EEE, MMM d"))
        else -> "Next alarm"
    }
    val alarmTime = when {
        next != null -> timeLabel(next.at)
        clock.planned == null -> "Set alarm"
        else -> "Check alarm"
    }
    PlanItem(if (compact) null else Icons.Rounded.Alarm, alarmLabel, alarmTime, palette.tertiary, Modifier.weight(1f)) {
        when {
            next != null -> vm.home(Page.ALARMS)
            clock.planned == null -> vm.go(Page.ALARM_EDIT)
            else -> vm.go(Page.HEALTH)
        }
    }
}

@Composable
private fun PendingBedtime(vm: SleepModel, waiting: BedtimeWindow) {
    val time = timeLabel(vm.context.timebase().at(waiting.closesAt))
    Banner("Waiting for ${waiting.minutes} min with the screen off. Auto-start expires at $time.",
        Icons.Rounded.HourglassTop, action = "Skip tonight") { TrackingService.skipWait(vm.context, waiting.id) }
    Gap()
}

@Composable
private fun UpcomingTimes(next: Due?, p: Preferences, now: Long, plannedBed: Long, waiting: BedtimeWindow?) {
    if (next != null) {
        val enabled = next.alarm.kind != AlarmKind.GOAL && next.alarm.smartMin > 0 && !p.timerOnly
        val smart = if (enabled) " · ${next.alarm.smartMin} min smart window" else ""
        AlarmSignal(next.alarm)
        Hint("${next.countdown(now)}$smart", Modifier.padding(bottom = 14.dp))
    }
    if (waiting == null && (p.autoTrack || p.remindMin >= 0)) {
        val whenNext = if (p.autoTrack) plannedBed else p.schedule.next(now, p.bedtime, p.remindMin)
        val kind = when {
            !p.autoTrack -> "Bedtime reminder"
            p.screenOffMin > 0 -> "Screen-off wait begins"
            else -> "Tracking starts"
        }
        val charging = if (p.autoTrack && p.chargeOnly) " if charging" else ""
        Hint("$kind ${whenNext.local().format(stamp("EEE"))} at ${timeLabel(whenNext)}$charging", Modifier.padding(bottom = 14.dp))
    }
}

@Composable
private fun PlanItem(icon: ImageVector?, label: String, time: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 8.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.size(23.dp), color)
        Column {
            Text(label, style = face.bodyMedium, color = palette.onSurfaceVariant)
            Text(time, style = if (icon == null) face.titleMedium else face.titleLarge)
        }
    }
}

@Composable
private fun SleepActions(vm: SleepModel, tags: List<String>, update: (List<String>) -> Unit) {
    var nap by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val timer = LocalPrefs.current.timerOnly
    Primary(if (timer) "Start sleep timer" else "Start sleep tracking", if (timer) Icons.Rounded.Timer else Icons.Rounded.Bedtime) {
        vm.requestStart(tags = tags)
    }
    Gap()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 315.dp || LocalDensity.current.fontScale > 1.35f
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Secondary("Take a nap", if (compact) null else Icons.Rounded.Timer, Modifier.weight(1f)) { nap = true }
            Secondary(if (tags.isEmpty()) "Add tags" else quantity(tags.size, "tag"),
                if (compact) null else Icons.Rounded.Sell, Modifier.weight(1f)) { choosing = true }
        }
    }
    if (nap) NapDialog(vm, tags) { nap = false }
    if (choosing) TagDialog(vm, tags, { choosing = false }, update)
}

@Composable
fun NapDialog(vm: SleepModel, tags: List<String> = emptyList(), close: () -> Unit) {
    val prefs = LocalPrefs.current
    val defaults = prefs.napDefaults
    val timer = prefs.timerOnly
    var duration by rememberSaveable { mutableIntStateOf(defaults.duration) }
    var power by rememberSaveable { mutableStateOf(defaults.waitForRest) }
    var smart by rememberSaveable { mutableIntStateOf(defaults.smartMin) }
    var custom by rememberSaveable { mutableStateOf(defaults.useDefaults) }
    val nap = NapSettings(duration, power, smart, custom)
    val start = tick(MINUTE)
    val alarm = remember(nap, prefs, start) { nap.forSession(timer).toAlarm(start, prefs) }
    val latest = requireNotNull(alarm.fixed)
    val clock by vm.clock.state.collectAsStateWithLifecycle()
    AlertDialog(onDismissRequest = close, title = { Text("Nap timer") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SliderRow("Duration", duration, 5..180, 5, minutesText(duration), ::minutesText) { duration = it }
                Choices(listOf(10, 20, 30, 60, 90), duration, { "$it min" }) { duration = it }
                if (timer) Hint("Timer only. Your nap alarm uses the duration above.")
                else {
                    Toggle("Wait for rest", power, "Allow up to 15 extra minutes to settle in.") { power = it }
                    Text("Power nap", style = face.titleMedium)
                    Hint("After your nap, allow extra time to wake with movement.")
                    Choices(listOf(0, 5, 10, 15, 30, 60), smart, { if (it == 0) "Off" else "$it min" }) { smart = it }
                }
                Toggle("Use alarm defaults", custom, "Include your sound, snooze and dismissal task.") { custom = it }
                Text("Alarm ${if (!timer && (power || smart > 0)) "by" else "at"} ${timeLabel(latest)}", style = face.titleMedium, color = palette.primary)
                val prior = clock.planned
                if (prior != null && prior.at < latest) Hint("Another alarm is set for ${timeLabel(prior.at)}.", color = palette.tertiary)
                ReviewAlarmPlayback(alarm, rememberAlarmAccess())
            }
        },
        confirmButton = { Button({ close(); vm.requestStart(nap, tags) }) { Text("Start nap") } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
private fun PreviousSleep(vm: SleepModel, n: Night?) {
    if (n == null) {
        HorizontalDivider(color = palette.outlineVariant)
        ListRow(Icons.Rounded.History, "Bring in past nights", "Import a CSV or restore a backup", color = palette.tertiary) {
            vm.go(Page.DATA)
        }
    } else {
        Section(if (n.nap) "Latest nap" else "Latest night")
        val duration = n.durationLabel()
        ListRow(Icons.Rounded.NightsStay, duration, "${n.date.format(stamp("MMM d"))} · ${timeLabel(n.start, n.zoneId)} – ${timeLabel(n.end, n.zoneId)}") {
            vm.report(n.id)
        }
    }
}

@Composable
private fun Recover(vm: SleepModel, run: Running, clock: ClockState) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    val boot = remember(run) { vm.context.timebase().boot }
    val current = run.clock?.takeIf { it.boot == boot && boot >= 0 }
    val reminder = alarmReminder(run, clock)
    Body {
        val wall = tick(if (run.resumeAt == null) MINUTE else 1000)
        val sessionTime = current?.read() ?: wall
        TimeScene(run.copy(clock = current, clockShift = wall - sessionTime))
        Section("Session in progress")
        Hint(when {
            run.prefs.timerOnly -> "Resume the timer or save elapsed time up to now. You can confirm sleep time in your report."
            run.resumeAt != null -> "Save the last readings and the time already spent on this break. Any later markers stay in the journal."
            else -> "If tracking was interrupted, resume it or save the readings up to the last checkpoint."
        })
        if (run.resumeAt != null) Hint(if (run.resumeDue(sessionTime)) "The timed pause has ended."
            else "Resuming this session keeps the rest of your timed pause.")
        if (reminder.isNotBlank()) {
            Gap()
            Hint(if (run.napAlarmId != null) "Saving or discarding this session cancels the nap alarm."
                else reminder.trim(), color = palette.tertiary)
        }
        Gap()
        val resumable = sessionTime - run.start in 0 until MAX_NIGHT
        if (resumable) Primary("Resume tracking", Icons.Rounded.PlayArrow) { vm.requestStart(resume = run) }
        else Hint("This session is outside the 48-hour tracking window. You can still save it.")
        Gap()
        Secondary("Save to journal", Icons.Rounded.Save, Modifier.fillMaxWidth()) { vm.recover(run, false) }
        TextButton({ confirm = true }) { Text("Discard session", color = palette.error) }
    }
    if (confirm) Confirm("Discard session?", "Delete this session and its recordings?$reminder", "Discard", { confirm = false }, true) {
        confirm = false
        vm.recover(run, true)
    }
}

@Composable
private fun Tracking(vm: SleepModel, live: Live, run: Running, clock: ClockState) {
    if (vm.openBedside && !run.auto) BedsideClock { vm.openBedside = false }
    var finish by rememberSaveable { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var mark by rememberSaveable { mutableStateOf(false) }
    var tagging by rememberSaveable { mutableStateOf(false) }
    fun send(command: String, text: String = "") = TrackingService.command(vm.context, command, text, run)
    AdaptiveBody(overview = {
        TimeScene(run)
        Gap(16)
        TrackingPlan(run, clock)
        AlarmWarning(vm, clock)
        BatteryReading(run, live.battery)
    }) {
        TrackingActions(run, { send(it) }) { finish = true }
        Gap()
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            if (!run.paused) TimedPause { send(TrackingService.PAUSE, it.toString()) }
            TextButton({ send(TrackingService.AWAKE); vm.show("Awake marker saved") }) { Text("I’m awake") }
            TextButton({ mark = true }) { Text("Add marker") }
        }
        if (run.resumeAt != null) Hint("Tap Resume to end the pause early. Android may delay automatic resume in battery saver.")
        ListRow(Icons.Rounded.Sell, "Session tags", run.tags.joinToString(", ").ifEmpty { "Add tags for tonight" }) { tagging = true }
        if (live.error != null) Banner(live.error, warn = true)
        LivePanel(run, live)
        if (!run.savingPower) TrackingPlayback(vm)
        LatestEvents(run, live)
        TextButton({ discard = true }) { Text("Discard session", color = palette.error) }
    }
    val reminder = if (finish || discard) alarmReminder(run, clock) else ""
    if (finish) Confirm("End sleep?", (if (run.prefs.timerOnly) "Save this interval to your journal."
        else "Save the timeline to your journal.") + reminder, "End & save", { finish = false }) {
        finish = false; send(TrackingService.STOP)
    }
    if (discard) Confirm("Discard session?", "This deletes the current readings and audio.$reminder", "Discard", { discard = false }, true) {
        discard = false; send(TrackingService.DISCARD)
    }
    if (mark) {
        var value by rememberSaveable { mutableStateOf("") }
        AlertDialog(onDismissRequest = { mark = false }, title = { Text("Add a marker") },
            text = { OutlinedTextField(value, { value = it.limitedTo(300) }, label = { Text("What happened?") }) },
            confirmButton = { TextButton({ send(TrackingService.MARK, value); mark = false }) { Text("Save") } },
            dismissButton = { TextButton({ mark = false }) { Text("Cancel") } })
    }
    if (tagging) TagDialog(vm, run.tags, { tagging = false }) {
        send(TrackingService.TAGS, it.joinToString(", "))
    }
}

@Composable
private fun TimedPause(select: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) {
            Text("Pause for")
            Icon(Icons.Rounded.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }) {
            for (length in pauseLengths) DropdownMenuItem(
                text = { Text(minutesText(length)) },
                onClick = { open = false; select(length) },
            )
        }
    }
}

@Composable
private fun alarmReminder(run: Running, clock: ClockState): String {
    val alarm = clock.alarms.firstOrNull { it.id == run.goalAlarmId || it.id == run.napAlarmId } ?: return ""
    if (alarm.kind == AlarmKind.NAP) return " This also cancels the nap alarm."
    return " Your sleep goal alarm stays set for ${wakeTime(requireNotNull(alarm.fixed))}."
}

@Composable
private fun TrackingActions(run: Running, send: (String) -> Unit, finish: () -> Unit) {
    if (run.delayUntil + run.clockShift > tick(1000)) {
        ListRow(Icons.Rounded.HourglassTop, "End settling period", "Count readings from now") { send(TrackingService.DELAY) }
    }
    Gap()
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Secondary(if (run.paused) "Resume" else "Pause", if (run.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
            Modifier.weight(1f).heightIn(min = 58.dp)) { send(TrackingService.PAUSE) }
        Primary("End sleep", Icons.Rounded.Stop, Modifier.weight(1f), onClick = finish)
    }
}

@Composable
private fun LatestEvents(run: Running, live: Live) {
    val zone = java.time.ZoneId.of(run.zone)
    Section("Latest events")
    live.markers.takeLast(5).reversed().forEach {
        StatLine(it.note.ifBlank { it.type.label }, timeLabel(it.at, zone))
    }
}

@Composable
private fun TrackingPlan(run: Running, clock: ClockState) {
    val next = clock.armed
    val alarmTime = when {
        clock.planned == null -> "None"
        next == null -> "Not scheduled"
        next.at - tick(MINUTE) >= DAY -> "${next.at.local().format(stamp("MMM d"))} · ${timeLabel(next.at)}"
        else -> timeLabel(next.at)
    }
    val goal = clock.alarms.firstOrNull { it.id == run.goalAlarmId }
    val nextIsGoal = goal != null && goal == next?.alarm
    StatLine(if (nextIsGoal) "Sleep goal alarm" else "Next alarm", alarmTime, palette.tertiary)
    if (next != null) AlarmSignal(next.alarm)
    if (goal != null && !nextIsGoal && next != null) StatLine("Sleep goal alarm", timeLabel(requireNotNull(goal.fixed)))
    if (run.clockShift != 0L) Hint("The phone clock changed. Elapsed time and your recorded timeline stay continuous.")
    if (run.prefs.endRule.limitMin > 0 && run.napMin == 0) {
        StatLine("Automatic finish", timeLabel(run.start + run.clockShift + run.prefs.endRule.limitMin * MINUTE))
    }
    if (run.powerNap && !run.savingPower && !run.paused && clock.alarms.any { it.id == run.napAlarmId }) {
        val message = when {
            run.powerAdjusted -> "Nap timer adjusted after a quiet period."
            tick(MINUTE) - run.clockShift - run.start >= 15 * MINUTE -> "The settling window ended. The original alarm time applies."
            else -> "Waiting for 2 quiet minutes. Your latest wake time stays set."
        }
        Hint(message)
    }
}

@Composable
private fun LivePanel(run: Running, live: Live) {
    if (run.prefs.timerOnly) {
        Hint("Timer only. Sensors are off. Pauses appear as markers. Confirm your sleep time after you finish.")
        return
    }
    if (run.savingPower) return
    if (run.paused) { Hint("Sensors are paused. Scheduled alarms can still ring."); return }
    Section("Live readings")
    SensorReadings(live.signals, run.prefs)
    if (run.prefs.clips) StatLine("Saved clips", "${live.clipCount} / $MAX_CLIPS")
    if (live.recent.isNotEmpty()) {
        Section("Recent activity")
        PhaseStrip(live.recent, live.recent.first().at, live.recent.last().at + live.recent.last().seconds * 1000)
    }
}
