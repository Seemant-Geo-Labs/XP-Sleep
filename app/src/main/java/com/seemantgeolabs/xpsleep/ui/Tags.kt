package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*

@Composable
fun tagSuggestions(vm: SleepModel): List<String> {
    val data by vm.library.collectAsStateWithLifecycle()
    return remember(data.prefs.favoriteTags, data.history) { suggestedTags(data.prefs.favoriteTags, data.history) }
}

@Composable
internal fun Tags(selected: List<String>, options: List<String>, onSelected: (List<String>) -> Unit) {
    val selection = remember(selected, options) { TagSelection(selected, options) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (tag in selection.options) {
            val chosen = tag.label in selected
            FilterChip(chosen, {
                onSelected(if (chosen) selected - tag.label else selected + tag.label)
            }, label = { Text(tag.display, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                enabled = chosen || selected.size < 32,
                leadingIcon = if (chosen) ({ Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }) else null)
        }
    }
    if (selected.isEmpty()) return
    var counting by rememberSaveable { mutableStateOf(false) }
    TextButton({ counting = !counting }, contentPadding = PaddingValues(0.dp)) {
        Text("Set tag counts")
        Icon(if (counting) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
    }
    if (counting) {
        Hint("Count cups, sessions or another unit you choose. Use the same unit each time. Zero means none.")
        for (tag in selection.chosen) CountControl(selection, tag, onSelected)
        Gap(8)
    }
}

@Composable
private fun CountControl(selection: TagSelection, tag: TagCount, apply: (List<String>) -> Unit) {
    val down = selection.adjust(tag, tag.amount - 1)
    val up = selection.adjust(tag, tag.amount + 1)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(tag.name, Modifier.weight(1f), style = face.bodyLarge)
        PaddedIcon(Icons.Rounded.Remove, "Decrease count for ${tag.name}", down != null) { down?.let(apply) }
        Text("×${tag.amount}", style = face.titleMedium, color = palette.primary)
        PaddedIcon(Icons.Rounded.Add, "Increase count for ${tag.name}", up != null) { up?.let(apply) }
    }
    if (down == null && up == null) Hint("Use one count per tag and leave room for the suffix, such as _3x.")
}

@Composable
fun TagDialog(vm: SleepModel, selected: List<String>, close: () -> Unit, save: (List<String>) -> Unit) {
    var draft by rememberSaveable { mutableStateOf(selected.joinToString(", ")) }
    val tags = parseTags(draft)
    AlertDialog(onDismissRequest = close, title = { Text("Tonight’s tags") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Tags(tags, tagSuggestions(vm)) { draft = it.joinToString(", ") }
                Gap()
                OutlinedTextField(draft, { draft = it.limitedTo(1350) }, Modifier.fillMaxWidth(),
                    label = { Text("Tags, separated by commas") },
                    supportingText = { Text("${tags.size} of 32 tags") })
            }
        },
        confirmButton = { TextButton({ save(tags); close() }) { Text("Done") } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
fun AutomaticTags(vm: SleepModel, enabled: Set<TagSource>) {
    val label = if (enabled.isEmpty()) "Off" else "${enabled.size} of ${TagSource.entries.size} on"
    Fold(Icons.Rounded.AutoAwesome, "Automatic tags", label) {
        Hint("Add tags when tracking ends. Edit them later in the journal. These choices don’t turn sensors on.")
        fun change(source: TagSource, on: Boolean) = vm.settings {
            it.copy(autoTags = if (on) it.autoTags + source else it.autoTags - source)
        }
        Toggle("Detected sounds", TagSource.SOUNDS in enabled, "Possible sounds such as snoring, speech or laughter.") {
            change(TagSource.SOUNDS, it)
        }
        Toggle("Sensor sources", TagSource.SENSORS in enabled, "Phone motion, sonar and Bluetooth that provided readings.") {
            change(TagSource.SENSORS, it)
        }
        Toggle("Room brightness", TagSource.LIGHT in enabled, "Dark below 3 lux, dim below 20, bright at 20 or more. Uses the median of at least three readings.") {
            change(TagSource.LIGHT, it)
        }
        Toggle("Moon phase", TagSource.MOON in enabled, "Estimate the phase at bedtime using only the date and time.") {
            change(TagSource.MOON, it)
        }
    }
}
