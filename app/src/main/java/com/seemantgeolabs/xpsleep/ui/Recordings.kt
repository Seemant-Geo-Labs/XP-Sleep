package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.Page
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.sqrt

@Composable
fun RecordingsScreen(vm: SleepModel, library: Library) {
    var starred by rememberSaveable { mutableStateOf(false) }
    var type by rememberSaveable { mutableStateOf<EventType?>(null) }
    var date by rememberSaveable { mutableStateOf<Long?>(null) }
    val filter = RecordingFilter(starred, type, date)
    var page by rememberSaveable(filter) { mutableIntStateOf(0) }
    val results = remember(filter, page) { mutableStateOf<RecordingPage?>(null) }
    val player = rememberClipPlayback(vm)
    val export = rememberClipExport(vm)
    val list = key(filter, page) { rememberLazyListState() }
    LaunchedEffect(filter, page, library.revision) {
        val index = page
        val loaded = withContext(Dispatchers.IO) {
            filter.page(library.history, index) { id -> runCatching { vm.store.session(id) }.getOrNull() }
        }
        if (player.current != null && loaded.clips.none { it.id == player.current }) player.stop()
        if (loaded.clips.isEmpty() && index > 0) page = if (library.history.none { it.clipCount > 0 }) 0 else index - 1
        else results.value = loaded
    }
    val count = remember(library.revision) { library.history.sumOf { it.clipCount } }
    val found = results.value
    if (count == 0) {
        Body { NoRecordings(vm) }
        return
    }
    // Mount the list only once the saved scroll position can point to a real item.
    if (found == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    LazyColumn(state = list, contentPadding = PaddingValues(start = Side, end = Side, top = 4.dp, bottom = 36.dp)) {
        item {
            RecordingFilters(filter) {
                player.stop()
                starred = it.starred
                type = it.type
                date = it.wakeDay
            }
        }
        item { RecordingSummary(found, count, library.prefs.clipDays, player) }
        items(found.clips, key = { it.id }) { clip ->
            ClipRow(vm, clip, player, export)
        }
        if (page > 0 || found.more) item {
            RecordingPages(page, found.more) { player.stop(); page = it }
        }
    }
}

@Composable
private fun NoRecordings(vm: SleepModel) {
    Section("No saved clips")
    Hint("To save short clips, turn on Analyze sounds and Save short clips in Tracking setup. Ask everyone nearby first.")
    Gap()
    Secondary("Tracking setup", Icons.Rounded.Mic, Modifier.fillMaxWidth()) { vm.go(Page.SENSORS, target = "Analyze sounds") }
}

@Composable
private fun RecordingFilters(filter: RecordingFilter, change: (RecordingFilter) -> Unit) {
    val context = LocalContext.current
    val date = filter.wakeDay?.let(LocalDate::ofEpochDay)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(filter.starred, { change(filter.copy(starred = !filter.starred)) },
            label = { Text("Starred") }, leadingIcon = { Icon(Icons.Rounded.Star, null) })
        TypeFilter(filter.type) { change(filter.copy(type = it)) }
        if (date == null) FilterChip(false, {
            context.pickDate(LocalDate.now()) { change(filter.copy(wakeDay = it.toEpochDay())) }
        }, label = { Text("Wake date") }, leadingIcon = { Icon(Icons.Rounded.CalendarMonth, null) })
        else InputChip(true, { change(filter.copy(wakeDay = null)) }, label = { Text(date.format(stamp("MMM d yyyy"))) },
            trailingIcon = { Icon(Icons.Rounded.Close, "Clear date") })
    }
}

private val categories = SoundCategory.entries.associate { it.type to it.label } + (EventType.NOISE to "Loud sounds")

@Composable
private fun TypeFilter(type: EventType?, change: (EventType?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(type != null, { open = true }, label = { Text(categories[type] ?: "All sounds") },
            trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, "Filter sounds") })
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("All sounds") }, { open = false; change(null) })
            for ((key, label) in categories) DropdownMenuItem({ Text(label) }, { open = false; change(key) })
        }
    }
}

@Composable
private fun RecordingSummary(found: RecordingPage, count: Int, days: Int, player: ClipPlayback) {
    Gap(8)
    Hint("${quantity(count, "saved clip")} · Unstarred clips expire ${quantity(days, "day")} after recording or import.")
    Gap()
    if (found.unreadable > 0) Hint("Couldn’t read ${quantity(found.unreadable, "entry", "entries")}.", color = palette.tertiary)
    when {
        found.clips.isEmpty() -> Hint("No matching clips. Try another sound, date or star filter.")
        player.current != null -> Secondary("Stop listening", Icons.Rounded.Stop, Modifier.fillMaxWidth(), onClick = player::stop)
        found.clips.size > 1 -> Secondary("Play ${found.clips.size} clips", Icons.Rounded.PlayArrow, Modifier.fillMaxWidth()) {
            player.play(found.clips.map { it.id })
        }
    }
    if (found.clips.isNotEmpty()) {
        Gap()
        Hint("Tap a sound to open its report. A label is an estimate and can reflect anyone nearby.")
    }
}

@Composable
private fun RecordingPages(index: Int, more: Boolean, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        PaddedIcon(Icons.Rounded.ChevronLeft, "Newer clips", index > 0) { change(index - 1) }
        Text("Page ${index + 1}", style = face.titleSmall)
        PaddedIcon(Icons.Rounded.ChevronRight, "Older clips", more) { change(index + 1) }
    }
}

@Composable
private fun ClipRow(vm: SleepModel, clip: Recording, player: ClipPlayback, export: (Recording) -> Unit) {
    val event = clip.event
    val pattern = if (Local24.current) "MMM d yyyy · HH:mm:ss" else "MMM d yyyy · h:mm:ss a"
    val whenRecorded = event.at.local(clip.night.zoneId).format(stamp(pattern))
    val label = event.type.label + (event.confidence?.let { " · $it% match" } ?: "")
    ListRow(null, label, whenRecorded) { vm.go(Page.DETAIL, clip.night.id) }
    RecordingAudio(vm, clip, player, export, showWaveform = true)
    HorizontalDivider(color = palette.outlineVariant)
}

@Composable
internal fun RecordingAudio(
    vm: SleepModel, clip: Recording, player: ClipPlayback, export: (Recording) -> Unit, showWaveform: Boolean = false,
) {
    val id = clip.id
    var result by remember(id) { mutableStateOf<Result<ClipWaveform>?>(null) }
    LaunchedEffect(id, vm.needsRefresh) {
        result = withContext(Dispatchers.IO) { runCatching { ClipWaveform.load(vm.store.clip(id)) } }
    }
    val wave = result?.getOrNull()
    when {
        result?.isFailure == true -> Hint("Recording unavailable. You can still remove the audio from this entry.", color = palette.tertiary)
        showWaveform && wave != null -> Waveform(id, wave, player)
        showWaveform -> Gap(56)
    }
    ClipActions(vm, clip, player, export, wave != null)
}

@Composable
private fun Waveform(id: String, wave: ClipWaveform, player: ClipPlayback) {
    val played = palette.primary
    val remaining = palette.outline
    Canvas(Modifier.fillMaxWidth().height(34.dp)) {
        val step = size.width / wave.peaks.size
        val width = minOf(step * 0.56f, 4.dp.toPx())
        val progress = if (player.current == id) player.progress else 0f
        wave.peaks.forEachIndexed { i, magnitude ->
            val x = step * (i + 0.5f)
            val half = (center.y - width / 2) * sqrt(magnitude)
            val color = if (x < progress * size.width) played else remaining
            drawLine(color, Offset(x, center.y - half), Offset(x, center.y + half), width, StrokeCap.Round)
        }
    }
    val seconds = if (wave.milliseconds < 100) "<0.1" else (wave.milliseconds / 1000.0).oneDecimal()
    val peak = wave.peakDb?.let { "Peak $it dBFS" } ?: "Silent"
    Text("$seconds s · $peak", color = palette.onSurfaceVariant, style = face.bodySmall)
}
