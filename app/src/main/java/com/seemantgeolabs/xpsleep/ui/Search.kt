package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.*
import com.seemantgeolabs.xpsleep.alarms.ClockState
import com.seemantgeolabs.xpsleep.alarms.ScheduleProblem
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal val LocalSearchTarget = staticCompositionLocalOf<String?> { null }
internal val LocalBodyScroll = staticCompositionLocalOf<ScrollState?> { null }

/** Reveal the setting once. The user can then scroll normally, even after rotation. */
@Composable
internal fun Modifier.revealResult(title: String): Modifier {
    if (title != LocalSearchTarget.current) return this
    val scroll = LocalBodyScroll.current ?: return this
    val request = remember { BringIntoViewRequester() }
    var revealed by rememberSaveable(title) { mutableStateOf(false) }
    LaunchedEffect(title) {
        if (!revealed) {
            val height = snapshotFlow { scroll.viewportSize }.first { it > 0 }
            request.bringIntoView(Rect(0f, 0f, 1f, height.toFloat()))
            revealed = true
        }
    }
    return bringIntoViewRequester(request)
}

@Composable
fun SearchScreen(vm: SleepModel, data: Library) {
    val query = vm.query
    val clock by vm.clock.state.collectAsStateWithLifecycle()
    val alarms = clock.alarms
    val history = data.history
    val results = remember(query, alarms, history) { mutableStateOf<SearchResults?>(null) }
    val list = key(query) { rememberLazyListState() }
    LaunchedEffect(query, alarms, history) {
        results.value = if (query.isBlank()) SearchResults(topics.take(5), emptyList(), emptyList())
        else withContext(Dispatchers.Default) { LocalSearch(query).find(alarms, history, now()) }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = Side)) {
        QueryField(vm)
        val found = results.value
        if (found == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LazyColumn(state = list, contentPadding = PaddingValues(bottom = 36.dp)) {
            if (query.isBlank()) item {
                Hint("Find settings, alarms, sleep times, dates, notes, dreams or tags. XP-Sleep keeps no search history.")
            }
            if (found.empty) item { Hint("No matches. Try “sonar”, an alarm time like 7:30 or a tag like #reading.") }
            searchRows(vm, clock, found)
        }
    }
}

private fun LazyListScope.searchRows(vm: SleepModel, clock: ClockState, found: SearchResults) {
    if (found.settings.isNotEmpty()) {
        item { Section(if (vm.query.isBlank()) "Common tasks" else "Settings and tools") }
        items(found.settings, key = { "topic:${it.title}" }) { topic ->
            val subtitle = topic.page.title.takeIf { it != topic.title }
            ListRow(Icons.Rounded.Tune, topic.title, subtitle) { vm.openTopic(topic) }
        }
    }
    if (found.alarms.isNotEmpty()) {
        item { Section("Alarms") }
        items(found.alarms, key = { "alarm:${it.id}" }) { AlarmResult(vm, clock, it) }
    }
    if (found.nights.isNotEmpty()) {
        item { Section("Journal · ${found.nights.size}") }
        items(found.nights, key = { "entry:${it.id}" }) { NightResult(vm, it) }
    }
}

@Composable
private fun QueryField(vm: SleepModel) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (vm.query.isEmpty()) focus.requestFocus() }
    OutlinedTextField(vm.query, vm::search, Modifier.fillMaxWidth().focusRequester(focus),
        singleLine = true, leadingIcon = { Icon(Icons.Rounded.Search, null) }, label = { Text("Search XP-Sleep") },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { manager.clearFocus() }),
        trailingIcon = {
            if (vm.query.isNotEmpty()) PaddedIcon(Icons.Rounded.Close, "Clear search") { vm.search(""); focus.requestFocus() }
        })
    Gap()
}

@Composable
private fun AlarmResult(vm: SleepModel, state: ClockState, alarm: Alarm) {
    val at = tick(MINUTE)
    val next = state.deadlines[alarm.id] ?: alarm.next(at)
    val detail = when {
        next == null -> "Off"
        state.problem == ScheduleProblem.DELIVERY -> "Check alarm scheduling"
        next <= at -> "Due now"
        else -> "Next · ${next.local().format(stamp("MMM d"))} at ${scheduledTime(next)}"
    }
    ListRow(Icons.Rounded.Alarm, "${clockLabel(alarm.minute)} · ${alarm.label}", detail) {
        vm.go(Page.ALARM_EDIT, alarm.id)
    }
}

@Composable
private fun NightResult(vm: SleepModel, night: Night) {
    val label = "${night.date.format(stamp("EEE, MMM d yyyy"))} · ${night.durationLabel()}"
    val times = "${timeLabel(night.start, night.zoneId)} – ${timeLabel(night.end, night.zoneId)}"
    ListRow(if (night.nap) Icons.Rounded.WbSunny else Icons.Rounded.Bedtime, label, times) {
        vm.go(Page.DETAIL, night.id)
    }
}
