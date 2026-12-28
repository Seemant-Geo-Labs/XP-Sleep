package com.seemantgeolabs.xpsleep.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.Page
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.audio.SoundService
import com.seemantgeolabs.xpsleep.core.*
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.*

private val mixIcons = mapOf(
    "rain" to Icons.Rounded.WaterDrop, "fire" to Icons.Rounded.LocalFireDepartment, "surf" to Icons.Rounded.Waves,
    "brown" to Icons.Rounded.GraphicEq, "pink" to Icons.Rounded.Equalizer, "white" to Icons.Rounded.Grain,
    "chimes" to Icons.Rounded.Notifications, "beat" to Icons.Rounded.Headphones, "fan" to Icons.Rounded.Air,
    "forest" to Icons.Rounded.Forest, "beat2" to Icons.Rounded.Headphones,
)

@Composable
fun SoundsScreen(vm: SleepModel) {
    val prefs = LocalPrefs.current
    val current by SoundService.current.collectAsStateWithLifecycle()
    val wind = prefs.windDown
    val selected = prefs.mix.filterValues { it > 0 }
    val label = (wind.saved + soundPresets).entries.firstOrNull { it.value == selected }?.key ?: "Your mix"
    fun adjust(values: Map<String, Int>) {
        vm.settings { it.copy(mix = values, autoSound = it.autoSound && values.isNotEmpty()) }
        if (current != null) SoundService.adjust(vm.context, values)
    }
    fun play(index: Int) {
        runCatching { SoundService.start(vm.context, prefs, index) }.onFailure { vm.show("Choose a sound and check media volume.") }
    }
    AdaptiveBody(overview = {
        SoundOverview(vm, prefs, label, selected, current) { play(0) }
        if (!wind.useFiles) {
            Section("Presets")
            Choices(soundPresets.keys.toList(), label, { it }) { adjust(soundPresets.getValue(it)) }
            SavedMixes(vm, wind, selected, ::adjust)
        }
    }) {
        if (wind.useFiles) TrackList(vm, wind.playlist, current, ::play)
        else Mixer(selected, ::adjust)
    }
}

@Composable
private fun SoundOverview(
    vm: SleepModel, prefs: Preferences, label: String, selected: Map<String, Int>, current: PlaybackTimer?, play: () -> Unit,
) {
    val problem by SoundService.problem.collectAsStateWithLifecycle()
    val wind = prefs.windDown
    val ready = if (wind.useFiles) wind.playlist.files.isNotEmpty() else selected.isNotEmpty()
    ListRow(Icons.Rounded.Air, "Guided breathing", "Relax with a paced exercise") { vm.go(Page.BREATH) }
    HorizontalDivider(color = palette.outlineVariant)
    SoundSource(vm, wind.useFiles, current != null)
    problem?.let { Banner(it, warn = true, action = "Dismiss", onClick = SoundService::clearProblem) }
    if (wind.useFiles) PlaylistSummary(vm, wind.playlist, current)
    else {
        Section(label)
        Hint(if (selected.isEmpty()) "Use a slider to add a sound." else selected.keys.mapNotNull { SOUNDS[it] }.joinToString(" · "))
    }
    if (ready || current != null || !wind.useFiles) {
        Playback(vm, if (wind.useFiles) "Play playlist" else "Play mix", ready, current, play)
        PlaybackOptions(vm, prefs, ready)
    }
}

@Composable
internal fun TrackingPlayback(vm: SleepModel) {
    val prefs = LocalPrefs.current
    val current by SoundService.current.collectAsStateWithLifecycle()
    val problem by SoundService.problem.collectAsStateWithLifecycle()
    val playing = current != null
    val playlist = prefs.windDown.useFiles
    val detail = if (playlist) "Local playlist" else "Sound mixer"
    ListRow(Icons.Rounded.GraphicEq, "Wind-down sounds", problem ?: detail, tail = {
        if (playing) PaddedIcon(Icons.Rounded.Stop, "Stop wind-down sounds") { SoundService.stop() }
        else PaddedIcon(Icons.Rounded.PlayArrow, "Play wind-down sounds") {
            runCatching { SoundService.start(vm.context, prefs) }.onFailure { vm.home(Page.SOUNDS) }
        }
    }) { vm.home(Page.SOUNDS) }
}

@Composable
private fun SoundSource(vm: SleepModel, files: Boolean, active: Boolean) {
    Gap(8)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (local in listOf(false, true)) {
            FilterChip(files == local, {
                if (files != local) {
                    SoundService.clearProblem()
                    vm.settings { it.copy(windDown = it.windDown.copy(useFiles = local), autoSound = false) }
                }
            }, label = { Text(if (local) "Local files" else "Sound mixer") }, enabled = !active || files == local)
        }
    }
}

@Composable
private fun Playback(vm: SleepModel, label: String, ready: Boolean, current: PlaybackTimer?, play: () -> Unit) {
    Gap()
    val end = current?.end
    val remaining = if (end != null && end > 0) " · ${elapsed(end - tick(monotonic = true))}" else ""
    val icon = if (end == null) Icons.Rounded.PlayArrow else Icons.Rounded.Stop
    Primary(if (end == null) label else "Stop$remaining", icon, enabled = ready || end != null) {
        if (end == null) play() else SoundService.stop()
    }
    if (current?.fading == true) Hint("Quiet rest detected. Fading out…")
}

@Composable
private fun PlaybackOptions(vm: SleepModel, prefs: Preferences, ready: Boolean) {
    val wind = prefs.windDown
    fun update(change: (WindDown) -> WindDown) {
        vm.settings { it.copy(windDown = change(it.windDown)) }
        SoundService.levels(change(wind))
    }
    Gap()
    SliderRow("Playback volume", wind.level, 1..100, 1, "${wind.level}%", { "$it%" }) { value ->
        update { if (wind.useFiles) it.copy(fileVolume = value) else it.copy(volume = value) }
    }
    Hint("Relative to your phone’s media volume. Start low.")
    Gap()
    Text("Fade out after", style = face.titleMedium)
    Choices(listOf(5, 10, 20, 30, 45, 60, 90, 120, 0), prefs.soundMin, { if (it == 0) "Until stopped" else "$it min" }) { minutes ->
        vm.settings { it.copy(soundMin = minutes) }
        SoundService.changeTimer(minutes)
    }
    Toggle("Play at bedtime", prefs.autoSound, "Play when you start tracking manually.", enabled = ready) { on ->
        vm.settings { it.copy(autoSound = on) }
    }
    Toggle("Fade when I settle", wind.fadeOnRest,
        "While tracking, fade out after 5 quiet minutes. The timer still sets the latest stop time.") { enabled ->
        update { it.copy(fadeOnRest = enabled) }
    }
    if (wind.fadeOnRest) {
        Text("Wait at least", style = face.titleMedium)
        Choices(WindDown.minimums, wind.minimumMin, { "$it min" }) { minutes -> update { it.copy(minimumMin = minutes) } }
        if (prefs.soundMin in 1..wind.minimumMin) Hint("Your timer will finish first.", color = palette.tertiary)
    }
}

@Composable
private fun Mixer(selected: Map<String, Int>, adjust: (Map<String, Int>) -> Unit) {
    Section("Mixer") {
        TextButton({ adjust(emptyMap()) }, enabled = selected.isNotEmpty()) { Text("Clear") }
    }
    Hint("XP-Sleep generates these sounds on your phone. Playback can affect sound detection.")
    Gap()
    for ((key, name) in SOUNDS) {
        SoundSlider(key, name, selected[key] ?: 0) { value ->
            adjust(if (value == 0) selected - key else selected + (key to value))
        }
    }
    Hint("The 4 Hz pair plays 180 and 184 Hz. The 2 Hz pair plays 210 and 212 Hz. Use stereo headphones to hear the effect. Disconnect them for sonar.")
}

private val levelsSaver = draftSaver<Map<String, Int>?>()

@Composable
private fun SavedMixes(vm: SleepModel, settings: WindDown, selected: Map<String, Int>, apply: (Map<String, Int>) -> Unit) {
    var creating by rememberSaveable(stateSaver = levelsSaver) { mutableStateOf<Map<String, Int>?>(null) }
    val full = settings.saved.size >= WindDown.MAX_MIXES
    Section("Saved mixes") {
        TextButton({ creating = selected }, enabled = !full && selected.isNotEmpty()) { Text("Save mix") }
    }
    if (settings.saved.isEmpty()) Hint("Adjust the mixer, then save your favorite combinations here.")
    if (full) Hint("Remove a saved mix to make room for another.")
    for ((name, levels) in settings.saved) key(name) {
        var deleting by rememberReview(name to levels)
        val sounds = levels.keys.joinToString(" · ") { SOUNDS.getValue(it) }
        ListRow(if (selected == levels) Icons.Rounded.CheckCircle else Icons.Rounded.GraphicEq, name, sounds,
            tail = { PaddedIcon(Icons.Rounded.DeleteOutline, "Remove $name") { deleting = true } }) { apply(levels) }
        if (deleting) Confirm("Remove “$name”?", "This removes the saved mix. Your current sound levels stay the same.",
            "Remove", { deleting = false }, true) {
            vm.settings { it.copy(windDown = it.windDown.remove(name, levels)) }
            deleting = false
        }
    }
    creating?.let { levels ->
        NameMix(settings, { creating = null }) { name ->
            vm.settings { it.copy(windDown = it.windDown.save(name, levels)) }
            creating = null
        }
    }
}

@Composable
private fun NameMix(settings: WindDown, dismiss: () -> Unit, save: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val taken = (soundPresets.keys + settings.saved.keys).any { it.equals(name.trim(), true) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Save this mix") },
        text = {
            OutlinedTextField(name, { name = it.filterNot(Char::isISOControl).limitedTo(WindDown.NAME_LIMIT) },
                Modifier.fillMaxWidth(), label = { Text("Mix name") }, singleLine = true, isError = taken,
                supportingText = { if (taken) Text("You already have a mix with this name.") })
        },
        confirmButton = { Button({ save(name) }, enabled = name.isNotBlank() && !taken) { Text("Save") } },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } })
}

@Composable
private fun SoundSlider(id: String, name: String, level: Int, update: (Int) -> Unit) {
    var dragging by remember { mutableStateOf<Int?>(null) }
    val value = dragging ?: level
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(mixIcons.getValue(id), null, tint = if (value > 0) palette.primary else palette.onSurfaceVariant)
        Text(name, Modifier.weight(1f), style = face.titleMedium)
        Text(if (value > 0) "$value%" else "Off", style = face.labelMedium, color = palette.onSurfaceVariant)
    }
    Slider(value.toFloat(), { dragging = it.roundToInt() },
        modifier = Modifier.semantics { contentDescription = "$name level"; stateDescription = if (value == 0) "Off" else "$value%" },
        valueRange = 0f..100f,
        onValueChangeFinished = { dragging?.let(update); dragging = null })
}

private val routines = linkedMapOf(
    "Slow exhale" to listOf("Breathe in" to 4, "Breathe out" to 6),
    "Even" to listOf("Breathe in" to 5, "Breathe out" to 5),
    "Box" to listOf("Breathe in" to 4, "Hold" to 4, "Breathe out" to 4, "Rest" to 4),
)

@Composable
fun BreathingScreen() {
    var pattern by rememberSaveable { mutableStateOf("Slow exhale") }
    var cycles by rememberSaveable { mutableIntStateOf(6) }
    var active by rememberSaveable { mutableStateOf(false) }
    var complete by rememberSaveable { mutableStateOf(false) }
    var round by rememberSaveable { mutableIntStateOf(0) }
    var step by remember { mutableIntStateOf(0) }
    var seconds by remember { mutableIntStateOf(0) }
    val routine = routines.getValue(pattern)
    val actionLabel = if (active) "Stop exercise" else "Start breathing"
    val icon = if (active) Icons.Rounded.Stop else Icons.Rounded.Air
    LaunchedEffect(active, pattern, cycles) {
        if (!active) return@LaunchedEffect
        for (i in 1..cycles) {
            round = i
            for ((index, item) in routine.withIndex()) {
                step = index
                for (s in item.second downTo 1) { seconds = s; delay(1000) }
            }
        }
        active = false
        complete = true
    }
    val cue = routine.getOrNull(step) ?: routine.first()
    Body {
        if (!active) {
            Choices(routines.keys.toList(), pattern, { it }) { pattern = it; complete = false }
            Hint(routine.joinToString(" · ") { "${it.first} ${it.second} s" })
            Gap()
            Choices(listOf(3, 6, 12, 18), cycles, { "$it rounds" }) { cycles = it }
        } else Text("Round $round of $cycles", style = face.titleLarge)
        Gap(20)
        BreathCircle(active, complete, cue, seconds)
        Gap(16)
        Primary(actionLabel, icon) {
            complete = false
            active = !active
        }
        Gap()
        Hint("Keep your breathing comfortable. Stop if you feel dizzy or short of breath.")
    }
}

@Composable
private fun BreathCircle(active: Boolean, complete: Boolean, cue: Pair<String, Int>, seconds: Int) {
    val grow = cue.first == "Breathe in" || cue.first == "Hold"
    val color = palette.primary
    val factor by animateFloatAsState(if (active && grow) 1f else 0.62f,
        animationSpec = tween(if (active) cue.second * 1000 else 200, easing = LinearEasing), label = "Breath")
    Box(Modifier.fillMaxWidth().height(292.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(280.dp)) {
            drawCircle(color.copy(alpha = .22f), style = Stroke(1.dp.toPx()))
            drawCircle(color.copy(alpha = .14f), radius = size.minDimension / 2 * factor)
            drawCircle(color, radius = size.minDimension / 2 * factor, style = Stroke(2.dp.toPx()))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (active) cue.first else if (complete) "Complete" else "Ready", style = face.titleLarge)
            if (active) Text(seconds.toString(), style = face.displaySmall, color = color)
        }
    }
}

@Composable
fun TravelScreen() {
    val prefs = LocalPrefs.current
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var destination by rememberSaveable { mutableStateOf("") }
    var day by rememberSaveable { mutableLongStateOf(LocalDate.now().plusDays(7).toEpochDay()) }
    val zones = remember { ZoneId.getAvailableZoneIds().filter { '/' in it && !it.startsWith("Etc/") }.sorted() }
    val date = LocalDate.ofEpochDay(day)
    Body {
        Hint("Plan a gradual bedtime change before travel. Your alarms continue to follow the phone’s time zone.")
        ListRow(Icons.Rounded.DateRange, "Departure", date.format(stamp("EEE, MMM d yyyy"))) {
            context.pickDate(date) { if (!it.isBefore(LocalDate.now())) day = it.toEpochDay() }
        }
        OutlinedTextField(query, { query = it; destination = "" }, Modifier.fillMaxWidth(),
            singleLine = true, label = { Text("Destination city or time zone") }, placeholder = { Text("e.g. London") })
        Gap()
        if (destination.isEmpty()) {
            val matches = zones.filter { it.replace('_', ' ').contains(query, ignoreCase = true) }.take(10)
            if (matches.isEmpty()) Hint("Try a nearby city in the same time zone.")
            matches.forEach { zone ->
                ListRow(Icons.Rounded.Language, zone.replace('_', ' '), null) { destination = zone; query = zone.replace('_', ' ') }
            }
        } else TravelSummary(destination, date, prefs.bedtime)
    }
}

@Composable
private fun TravelSummary(destination: String, date: LocalDate, bedtime: Int) {
    val shift = Trends.travelShift(ZoneId.of(destination), date.at(720))
    val steps = ceil(abs(shift) / 30.0).toInt().coerceAtMost((date.toEpochDay() - LocalDate.now().toEpochDay()).toInt())
    Section(if (shift == 0) "Same time zone offset" else "${minutesText(abs(shift))} ${if (shift > 0) "ahead" else "behind"}")
    if (shift != 0) Hint("Shift bedtime ${if (shift > 0) "earlier" else "later"} by up to 30 minutes per night. Times below use your current zone.")
    for (i in 1..steps) {
        val minute = bedtime - shift.sign * (i * 30).coerceAtMost(abs(shift))
        StatLine(date.minusDays((steps - i + 1).toLong()).format(stamp("EEE, MMM d")), clockLabel(minute))
    }
    if (steps * 30 < abs(shift)) Hint("The remaining ${minutesText(abs(shift) - steps * 30)} will carry over to the trip.")
}
