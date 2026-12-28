package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*

@Composable
fun tagSuggestions(vm: SleepModel): List<String> {
    val data by vm.library.collectAsStateWithLifecycle()
    return remember(data.prefs.favoriteTags, data.history) { suggestedTags(data.prefs.favoriteTags, data.history) }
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
