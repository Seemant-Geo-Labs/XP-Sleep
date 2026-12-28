package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.Page
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.LoadedEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

@Composable
fun JournalScreen(vm: SleepModel, history: List<Night>) {
    var search by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf("All") }
    var day by rememberSaveable { mutableStateOf<Long?>(null) }
    val overlaps = remember(history) { overlappingIds(history) }
    val clips = remember(history) { history.sumOf { it.clipCount } }
    val entries = remember(history, type, search, day) {
        history.filter { n -> matches(n, type, search, day, overlaps) }
    }
    LazyColumn(contentPadding = PaddingValues(start = Side, end = Side, top = 4.dp, bottom = 36.dp)) {
        item {
            Primary("Add sleep", Icons.Rounded.Add) { vm.go(Page.EDIT) }
            Gap(18)
        }
        if (history.isEmpty()) {
            item {
                Section("Your first night")
                Hint("Start tracking at bedtime, add a past sleep by hand or bring your existing records into XP-Sleep.")
                Gap()
                Secondary("Import sleep history", Icons.Rounded.UploadFile) { vm.go(Page.DATA) }
                TextButton({ vm.go(Page.TAGS) }) { Text("Manage tags") }
            }
        } else {
            item {
                JournalSearch(search, day, { search = it }, { day = it })
                Gap(8)
                val filters = remember(history, type) { journalFilters(history, type, overlaps) }
                Choices(filters, type, { it }) { type = it }
                if (clips > 0) ListRow(Icons.Rounded.GraphicEq, "Recordings", quantity(clips, "clip")) {
                    vm.go(Page.RECORDINGS)
                }
                day?.let {
                    InputChip(true, { day = null }, label = { Text(LocalDate.ofEpochDay(it).format(stamp("EEE, MMM d yyyy"))) },
                        trailingIcon = { Icon(Icons.Rounded.Close, "Clear date") })
                }
                Gap()
                if (type == "Overlaps" && overlaps.isNotEmpty()) OverlapHelp()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Hint(if (entries.isEmpty()) "No matching entries. Try another filter."
                        else "${quantity(entries.size, "entry", "entries")} · by wake date", Modifier.weight(1f))
                    TextButton({ vm.go(Page.TAGS) }) { Text("Manage tags") }
                }
            }
            items(entries, key = { it.id }) { n ->
                JournalRow(n, n.id in overlaps) { vm.go(Page.DETAIL, n.id) }
                HorizontalDivider(color = palette.outlineVariant)
            }
        }
    }
}

@Composable
private fun JournalSearch(query: String, day: Long?, change: (String) -> Unit, select: (Long) -> Unit) {
    val context = LocalContext.current
    OutlinedTextField(query, { change(it.limitedTo(128)) }, Modifier.fillMaxWidth(), label = { Text("Notes, dreams or tags") },
        leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true,
        trailingIcon = {
            if (query.isNotEmpty()) PaddedIcon(Icons.Rounded.Close, "Clear search") { change("") }
            else PaddedIcon(Icons.Rounded.CalendarMonth, "Filter by wake date") {
                context.pickDate(day?.let(LocalDate::ofEpochDay) ?: LocalDate.now()) { select(it.toEpochDay()) }
            }
        })
}

@Composable
fun OverlapReview(vm: SleepModel, history: List<Night>) {
    val entries = remember(history) {
        val ids = overlappingIds(history)
        history.filter { it.id in ids }
    }
    LazyColumn(contentPadding = PaddingValues(start = Side, end = Side, top = 4.dp, bottom = 36.dp)) {
        item {
            if (entries.isEmpty()) {
                Banner("You’ve resolved all overlaps. Trends now include the remaining entries.", Icons.Rounded.CheckCircle)
                TextButton(vm::back) { Text("Done") }
            } else OverlapHelp()
        }
        items(entries, key = { it.id }) { n ->
            JournalRow(n, true) { vm.go(Page.DETAIL, n.id) }
            HorizontalDivider(color = palette.outlineVariant)
        }
    }
}

@Composable
private fun OverlapHelp() {
    Hint("These entries cover some of the same time. Edit the times or turn off “Include in trends” for a duplicate. Both entries stay in your journal.")
    Gap()
}

private fun journalFilters(history: List<Night>, current: String, overlaps: Set<String>) = buildList {
    addAll(listOf("All", "Nights", "Naps", "Audio", "Dreams"))
    if (current == "Timers" || history.any { it.source == Source.TIMER }) add("Timers")
    if (current == "Overlaps" || overlaps.isNotEmpty()) add("Overlaps")
    if (current == "Starred" || history.any { it.starredCount > 0 }) add("Starred")
    if (current == "Excluded" || history.any { it.excluded }) add("Excluded")
}

private fun matches(n: Night, type: String, search: String, day: Long?, overlaps: Set<String>): Boolean {
    if (day != null && n.date.toEpochDay() != day) return false
    if (!n.matchesText(search)) return false
    return when (type) {
        "Nights" -> !n.nap
        "Naps" -> n.nap
        "Timers" -> n.source == Source.TIMER
        "Audio" -> n.clipCount > 0
        "Dreams" -> n.dream.isNotBlank()
        "Starred" -> n.starredCount > 0
        "Excluded" -> n.excluded
        "Overlaps" -> n.id in overlaps
        else -> true
    }
}

private fun Night.matchesText(search: String): Boolean {
    val text = search.trim()
    val query = text.removePrefix("#")
    if (query.isEmpty() || tags.any { it.contains(query, true) }) return true
    return !text.startsWith('#') && (note.contains(query, true) || dream.contains(query, true))
}

@Composable
private fun JournalRow(n: Night, overlap: Boolean, tap: () -> Unit) {
    val date = when (n.date) {
        LocalDate.now() -> "Today"
        LocalDate.now().minusDays(1) -> "Yesterday"
        else -> n.date.format(stamp("EEE, MMM d yyyy"))
    }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = tap).padding(vertical = 17.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(if (n.nap) Icons.Rounded.WbSunny else Icons.Rounded.Bedtime, if (n.nap) "Nap" else "Night",
            tint = if (n.nap) palette.tertiary else palette.secondary)
        Column(Modifier.weight(1f)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(date, Modifier.padding(end = 8.dp), style = face.titleMedium)
                Text(n.durationLabel(), style = face.titleMedium)
            }
            if (n.excluded) Hint("Excluded from trends")
            if (overlap) Hint("Overlaps another entry", color = palette.tertiary)
            JournalDetails(n)
            if (n.tags.isNotEmpty()) Text(n.tags.joinToString(" · "), color = palette.primary,
                style = face.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = palette.onSurfaceVariant)
    }
}

@Composable
private fun JournalDetails(n: Night) {
    val start = timeLabel(n.start, n.zoneId).replace(' ', '\u00a0')
    val end = timeLabel(n.end, n.zoneId).replace(' ', '\u00a0')
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Hint("$start – $end", Modifier.padding(end = 8.dp))
        n.morningRating?.let { Hint("${it.ratingText()} / 5") }
    }
    if (n.clipCount > 0) {
        if (n.starredCount > 0) Hint("${n.starredCount} starred", color = palette.tertiary)
        else Hint(quantity(n.clipCount, "clip"))
    }
}

fun Night.durationLabel() = when {
    pendingTimer -> "Timer · ${secondsText(totalSec)}"
    unknownSec == totalSec -> "No estimate"
    else -> secondsText(sleepSec)
}

@Composable
fun LoadSession(
    vm: SleepModel, id: String,
    unavailable: @Composable () -> Unit = {
        Body { Hint("This entry is unavailable."); TextButton(vm::back) { Text("Back") } }
    },
    content: @Composable (Session, ByteArray) -> Unit,
) {
    val library by vm.library.collectAsStateWithLifecycle()
    var session by remember(id) { mutableStateOf<LoadedEntry?>(null) }
    var loaded by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id, library.revision) {
        session = withContext(Dispatchers.IO) { runCatching { vm.store.entry(id) }.getOrNull() }
        loaded = true
    }
    val data = session
    when {
        data != null -> content(data.session, data.version)
        !loaded -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> unavailable()
    }
}

@Composable
fun EntryEditor(vm: SleepModel, id: String?) {
    val prefs = LocalPrefs.current
    if (id == null) {
        val blank = remember {
            val end = now() / MINUTE * MINUTE
            Session(Night(end - prefs.goalMin * MINUTE, end, goalMin = prefs.goalMin))
        }
        EditForm(vm, blank, false)
    } else LoadSession(vm, id) { entry, version ->
        val original = rememberSaveable(id) { version }
        if (original.contentEquals(version)) EditForm(vm, entry, true)
        else Body {
            Banner("This entry changed while you were editing. Reopen it to review the latest version.",
                warn = true, action = "Go back", onClick = vm::back)
        }
    }
}

private val draftSaver = Saver<Night, String>(save = { json.encodeToString(it) }, restore = { json.decodeFromString<Night>(it) })

@Composable
private fun EditForm(vm: SleepModel, session: Session, existing: Boolean) {
    val original = session.night
    val library by vm.library.collectAsStateWithLifecycle()
    var n by rememberSaveable(stateSaver = draftSaver) { mutableStateOf(original) }
    var awake by rememberSaveable { mutableIntStateOf(original.awakeMinutes) }
    var tags by rememberSaveable { mutableStateOf(n.tags.joinToString(", ")) }
    var error by rememberSaveable { mutableStateOf("") }
    var trim by rememberSaveable { mutableStateOf(false) }
    val edit = JournalEdit(session, n, awake)
    fun save(confirmed: Boolean) {
        val at = now()
        error = edit.problem(at).orEmpty()
        if (error.isNotEmpty()) return
        trim = edit.trimming && !confirmed
        if (!trim) vm.save(edit.save(tags, at), session.takeIf { existing })
    }
    Body {
        if (!existing) MissedNight(vm, library.history) { gap ->
            n = gap.fill(n)
            awake = gap.awakeMin
            error = ""
        }
        Toggle("Nap", n.nap) { n = n.copy(nap = it) }
        Toggle("Include in trends", !n.excluded, "Turn off for tests or unusual nights. The entry stays in your journal.") {
            n = n.copy(excluded = !it)
        }
        EntryTimes(n, edit.canChangeTimes) { n = it }
        if (n.end > n.start) StatLine("Time in bed", secondsText(n.totalSec))
        OverlapHint(n, library.history)
        DurationOptions(session, n, awake, { awake = it }) { n = n.copy(start = original.start, end = original.end) }
        Section("How did you sleep?")
        Ratings(n.morningRating) { n = n.rated(it) }
        Section("Tags")
        Tags(parseTags(tags), tagSuggestions(vm)) { tags = it.joinToString(", ") }
        OutlinedTextField(tags, { tags = it.limitedTo(1350) }, Modifier.fillMaxWidth(), label = { Text("Tags, separated by commas") })
        Gap()
        OutlinedTextField(n.note, { n = n.copy(note = it.limitedTo(16_000)) }, Modifier.fillMaxWidth(),
            label = { Text("Notes") }, supportingText = { Text("Add a #tag here to save it with this entry.") }, minLines = 3)
        Gap()
        OutlinedTextField(n.dream, { n = n.copy(dream = it.limitedTo(16_000)) }, Modifier.fillMaxWidth(),
            label = { Text("Dream journal") }, minLines = 3)
        Gap()
        if (error.isNotEmpty()) { Banner(error, warn = true); Gap() }
        Primary(if (existing) "Save changes" else "Save entry", Icons.Rounded.Check, enabled = vm.operation == null) {
            save(false)
        }
    }
    if (trim) TrimConfirm(edit.removedClips, { trim = false }) { save(true) }
}

@Composable
private fun TrimConfirm(clips: List<Event>, cancel: () -> Unit, save: () -> Unit) {
    val message = buildString {
        append("This permanently removes readings and events outside the new times.")
        if (clips.isNotEmpty()) {
            append(" It also deletes ${quantity(clips.size, "clip")}")
            val stars = clips.count { it.starred }
            if (stars > 0) append(", including $stars starred")
            append(".")
        }
    }
    Confirm("Trim this recording?", message, "Trim", cancel, true, onConfirm = save)
}

@Composable
private fun DurationOptions(session: Session, draft: Night, awake: Int, change: (Int) -> Unit, reset: () -> Unit) {
    val original = session.night
    when {
        draft.source == Source.TIMER -> Hint("Set sleep time directly in the timer report.")
        draft.source == Source.TRACKED && session.samples.isNotEmpty() -> {
            Hint("You can trim the recorded interval. Trimming removes readings and clips outside it.")
            if (original.start != draft.start || original.end != draft.end) TextButton(reset) { Text("Reset times") }
        }
        draft.source != Source.MANUAL -> Unit
        draft.totalSec - original.unknownSec >= 60 -> {
            val maximum = (draft.totalSec - original.unknownSec) / 60
            AwakeMinutes(awake.coerceIn(0, maximum), maximum, change)
        }
    }
}

@Composable
fun OverlapHint(n: Night, history: List<Night>) {
    if (!n.eligible) return
    val other = remember(n.id, n.start, n.end, history) { history.firstOrNull { it.eligible && it.overlaps(n) } } ?: return
    val date = other.date.format(stamp("MMM d"))
    val range = "${timeLabel(other.start, other.zoneId)} – ${timeLabel(other.end, other.zoneId)}"
    Gap()
    Banner("Overlaps $date, $range. Trends skip the affected days until you correct the times or exclude a duplicate.", warn = true)
}

@Composable
private fun EntryTimes(n: Night, editable: Boolean, update: (Night) -> Unit) {
    val zone = n.zoneId
    if (zone != ZoneId.systemDefault()) Hint("Times in ${zone.id.replace('_', ' ')}")
    if (editable) {
        EntryTime("Start", n.start, zone) { update(n.copy(start = it)) }
        EntryTime("End", n.end, zone) { update(n.copy(end = it)) }
    } else {
        val date = stamp("MMM d, yyyy")
        StatLine("Start", "${n.start.local(zone).format(date)} · ${timeLabel(n.start, zone)}")
        StatLine("End", "${n.end.local(zone).format(date)} · ${timeLabel(n.end, zone)}")
        if (n.source != Source.TIMER) Hint("The original times preserve this entry’s readings and estimates.")
    }
}

@Composable
private fun EntryTime(name: String, time: Long, zone: ZoneId, update: (Long) -> Unit) {
    val context = LocalContext.current
    val use24 = Local24.current
    val local = time.local(zone)
    val minute = local.toLocalTime().minutes()
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, Modifier.align(Alignment.CenterVertically).padding(end = 8.dp), style = face.titleMedium)
        TextButton({ context.pickDate(local.toLocalDate()) { if (it != local.toLocalDate()) update(it.at(minute, zone)) } }) {
            Text(local.format(stamp("MMM d, yyyy")), style = face.titleSmall)
        }
        TextButton({ context.pickTime(minute, use24) { if (it != minute) update(local.toLocalDate().at(it, zone)) } }) {
            Text(clockLabel(minute), style = face.titleSmall)
        }
    }
}
