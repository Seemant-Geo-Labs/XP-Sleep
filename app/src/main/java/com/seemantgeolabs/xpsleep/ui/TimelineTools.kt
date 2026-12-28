package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import kotlin.math.roundToInt

@Composable
fun TimelineTools(vm: SleepModel, session: Session, version: ByteArray) {
    val library by vm.library.collectAsStateWithLifecycle()
    val recorded = session.samples
    val n = session.night
    val neighbors = remember(library.history, n) {
        val index = library.history.indexOfFirst { it.id == n.id }
        listOfNotNull(library.history.getOrNull(index + 1), library.history.getOrNull(index - 1))
            .filter { Timeline.compatible(it, n) || Timeline.compatible(n, it) }
    }
    Gap()
    Fold(Icons.Rounded.Tune, "Edit timeline", "Review awake periods, correct labels, split or join recordings") {
        val revision = remember(version) { version.toList() }
        if (recorded.any { it.measured }) CorrectionEditor(vm, session, revision)
        else Hint("This recording has no measured activity to correct.")
        if (recorded.size > 1) SplitTool(vm, session, revision)
        if (neighbors.isNotEmpty()) MergeTool(vm, session, version, neighbors)
    }
    HorizontalDivider(color = palette.outlineVariant)
}

@Composable
private fun CorrectionEditor(vm: SleepModel, record: Session, revision: List<Byte>) {
    val samples = record.samples
    var reviewed by rememberSaveable(stateSaver = draftSaver<List<Byte>>()) { mutableStateOf(revision) }
    var submitted by remember { mutableStateOf<Session?>(null) }
    var start by rememberSaveable { mutableIntStateOf(0) }
    var end by rememberSaveable { mutableIntStateOf(samples.lastIndex) }
    var edit by rememberSaveable { mutableStateOf(Correction.AWAKE) }
    // Keep the selected range after our own save. A different edit can move every sample.
    if (reviewed != revision) {
        if (submitted != record) {
            Banner("This recording changed. Review the new timeline before correcting it.", warn = true,
                action = "Review timeline") {
                start = 0
                end = samples.lastIndex
                edit = Correction.AWAKE
                reviewed = revision
                submitted = null
            }
            return
        }
        SideEffect { reviewed = revision; submitted = null }
    }
    val from = start.coerceIn(samples.indices)
    val to = end.coerceIn(from, samples.lastIndex)
    val n = record.night
    val last = samples[to]
    val until = minOf(n.end, last.at + last.seconds * 1000L)
    val duration = remember(samples, from, to) {
        samples.subList(from, to + 1).filter { it.measured }.sumOf { it.seconds }
    }
    AwakeSelector(record, revision) {
        start = it.first
        end = it.last
        edit = Correction.REST
    }
    Text("Adjust a period", style = face.titleMedium)
    Hint("Select a time range. Missing and paused readings stay unchanged. Use estimate restores the original labels.")
    Gap()
    Text("${atTime(n, samples[from].at)} – ${atTime(n, until)}", style = face.titleMedium, color = palette.primary)
    if (samples.size > 1) {
        RangeSlider(value = from.toFloat()..to.toFloat(), onValueChange = {
            start = it.start.roundToInt()
            end = it.endInclusive.roundToInt()
        }, valueRange = 0f..samples.lastIndex.toFloat(),
            modifier = Modifier.semantics { contentDescription = "Range to correct" })
        BoundaryControls("Start", from, 0..to) { start = it }
        BoundaryControls("End", to, from..samples.lastIndex) { end = it }
    }
    Choices(Correction.entries, edit, { it.label }) { edit = it }
    val corrected = remember(record, from, to, edit) { Timeline.correct(record, from..to, edit) }
    StatLine("Selected activity", secondsText(duration))
    StatLine("Sleep after correction", secondsText(corrected.night.sleepSec))
    Gap()
    Secondary("Save correction", Icons.Rounded.Check, Modifier.fillMaxWidth(),
        enabled = vm.operation == null && corrected.samples != samples) {
        submitted = corrected
        vm.save(corrected, record, exit = false)
    }
}

@Composable
private fun BoundaryControls(name: String, current: Int, range: IntRange, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(name, Modifier.weight(1f), style = face.titleSmall)
        PaddedIcon(Icons.Rounded.ChevronLeft, "$name earlier", current > range.first) { change(current - 1) }
        PaddedIcon(Icons.Rounded.ChevronRight, "$name later", current < range.last) { change(current + 1) }
    }
}

@Composable
internal fun atTime(n: Night, at: Long) = n.boundaryText(at, Local24.current)

@Composable
private fun SplitTool(vm: SleepModel, record: Session, revision: List<Byte>) {
    var selected by rememberReview(revision, record.samples.size / 2)
    var confirm by rememberReview(revision)
    var splitAt by rememberSaveable { mutableStateOf<Long?>(null) }
    val range = 1..record.samples.lastIndex
    val index = selected.coerceIn(range)
    val at = atTime(record.night, record.samples[index].at)
    Section("Split recording")
    Text("Second entry starts at $at", style = face.titleMedium)
    if (range.last > 1) {
        Slider(index.toFloat(), { selected = it.roundToInt() }, valueRange = 1f..range.last.toFloat(),
            modifier = Modifier.semantics { contentDescription = "Split time" })
        BoundaryControls("Split", index, range) { selected = it }
    }
    Gap()
    Secondary("Split here", Icons.Rounded.ContentCut, Modifier.fillMaxWidth(), enabled = vm.operation == null) { confirm = true }
    if (record.night.end == splitAt) {
        Gap()
        Hint("Saved as two journal entries. You can join them again below.", color = palette.primary)
    }
    if (confirm) Confirm("Split at $at?", "Notes, dreams and your rating stay with the first entry. Both keep the tags. Each recording keeps its own readings, events and clips.",
        "Split", { confirm = false }) {
        confirm = false
        splitAt = record.samples[index].at
        vm.split(record, index)
    }
}

@Composable
private fun MergeTool(vm: SleepModel, record: Session, version: ByteArray, neighbors: List<Night>) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    Section("Join recordings")
    Hint("Join separate parts of one night. Any gap stays unmeasured.")
    for (other in neighbors) {
        val date = other.date.format(stamp("EEE, MMM d"))
        val interval = "${timeLabel(other.start, other.zoneId)} – ${timeLabel(other.end, other.zoneId)}"
        ListRow(Icons.Rounded.Merge, date, interval) { selected = other.id }
    }
    val other = neighbors.find { it.id == selected } ?: return
    fun close() { selected = null }
    key(other.id) {
        LoadSession(vm, other.id, unavailable = {
            Banner("The other recording is unavailable.", warn = true, action = "Close", onClick = ::close)
        }) { neighbor, otherVersion ->
            val reviewed = rememberSaveable { version + otherVersion }
            when {
                !reviewed.contentEquals(version + otherVersion) || neighbor.night != other ->
                    Banner("A recording changed. Review both entries before joining them.", warn = true, action = "Close", onClick = ::close)
                neighbor.samples.isEmpty() ->
                    Banner("The other entry has no timeline. Only full recordings can be joined.", action = "Close", onClick = ::close)
                else -> {
                    val (a, b) = listOf(record, neighbor).sortedBy { it.night.start }
                    Confirm("Join these recordings?", "One entry will replace both. It keeps both timelines, notes, clips and tags, and the first available rating.",
                        "Join", ::close) { close(); vm.merge(a, b) }
                }
            }
        }
    }
}
