package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*

private const val PAGE_SIZE = 12

@Composable
fun WakeSummary(history: WakeHistory) {
    Gap()
    val lead = history.firstEarlySec
    val count = quantity(history.snoozes, "snooze")
    val detail = if (lead == null || lead == 0) count else "${secondsText(lead)} early · $count"
    Fold(Icons.Rounded.Alarm, "Wake-up history", detail) {
        StatLine("Times an alarm rang", history.rings.toString())
        lead?.let { StatLine("First smart alarm", if (it == 0) "At deadline" else "${secondsText(it)} early") }
        StatLine("Snoozes", history.snoozes.toString())
        if (history.snoozes > 0) {
            StatLine("Snooze time requested", minutesText(history.requestedMin))
            Hint("This includes cancelled snoozes. It doesn’t tell you how long you slept.")
        }
    }
}

@Composable
fun EventList(vm: SleepModel, session: Session) {
    val index = remember(session.events) { EventIndex(session.events) }
    var filter by rememberSaveable { mutableStateOf("All") }
    var page by rememberSaveable(filter) { mutableIntStateOf(0) }
    val player = rememberClipPlayback(vm)
    val export = rememberClipExport(vm)
    val active = filter.takeIf { it in index.choices } ?: "All"
    val events = index.forFilter(active)
    val last = events.lastIndex.coerceAtLeast(0) / PAGE_SIZE
    val first = page.coerceIn(0, last) * PAGE_SIZE
    val end = minOf(events.size, first + PAGE_SIZE)
    Section("Events · ${session.events.size}")
    if (session.night.clipCount > 0) Hint("Starred clips stay on your phone until you delete them.")
    if (session.events.any { it.confidence != null }) {
        Hint("Percentages show how strongly a sound matched a label. A sound can come from anyone nearby.")
    }
    EventFilter(index, active) { filter = it; page = 0; player.stop() }
    if (last > 0) PageControls(first, end, events.size) { page = it; player.stop() }
    for (event in events.subList(first, end)) {
        EventLabel(event, session.night)
        if (event.clip != null) RecordingAudio(vm, Recording(session.night, event), player, export)
        HorizontalDivider(color = palette.outlineVariant)
    }
}

@Composable
private fun EventFilter(index: EventIndex, active: String, change: (String) -> Unit) {
    if (index.choices.size == 1) return
    val quick = index.choices.filter { it == "All" || it == "Clips" || it == "Starred" }
    if (quick.size > 1) Choices(quick, active, { it }) { change(it) }
    if (quick.size == index.choices.size) return
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }, contentPadding = PaddingValues(horizontal = 0.dp)) {
            Icon(Icons.Rounded.FilterList, "Filter events")
            Spacer(Modifier.width(8.dp))
            Text(if (active in quick) "By event type" else "$active · ${index.forFilter(active).size}")
            Icon(Icons.Rounded.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }) {
            for (name in index.choices) DropdownMenuItem(
                text = { Text("$name · ${index.forFilter(name).size}") },
                onClick = { open = false; change(name) })
        }
    }
}

@Composable
private fun PageControls(first: Int, end: Int, count: Int, choose: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        PaddedIcon(Icons.Rounded.ChevronLeft, "Previous events", first > 0) { choose(first / PAGE_SIZE - 1) }
        Text("${first + 1}–$end of $count", style = face.titleSmall)
        PaddedIcon(Icons.Rounded.ChevronRight, "Next events", end < count) { choose(first / PAGE_SIZE + 1) }
    }
}

@Composable
private fun EventLabel(event: Event, night: Night) {
    val imported = if (night.source == Source.SLEEP_AS_ANDROID) event.importedLabel() else null
    val label = imported ?: event.type.label + (event.confidence?.let { " · $it%" } ?: "")
    val detail = if (imported == null) listOfNotNull(event.note.takeIf(String::isNotBlank), event.battery?.label(), event.wake?.label())
        .joinToString(" · ") else ""
    val time = timeLabel(event.at, night.zoneId)
    if (detail.isBlank()) StatLine(label, time)
    else ListRow(null, "$label · $time", detail)
}

private fun WakeMark.label(): String? = when {
    snoozeMin != null -> "Requested ${minutesText(snoozeMin)}"
    earlySec != null && earlySec > 0 -> "Smart wake-up · ${secondsText(earlySec)} early"
    kind == AlarmKind.BACKUP -> "Backup alarm"
    kind == AlarmKind.CHECK -> "Wake-up check"
    kind == AlarmKind.SNOOZE -> "Snooze ended"
    kind == AlarmKind.NAP -> "Nap alarm"
    kind == AlarmKind.GOAL -> "Sleep goal alarm"
    else -> null
}
