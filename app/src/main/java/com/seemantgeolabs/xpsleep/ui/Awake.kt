package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*

private enum class Trigger(
    val title: String, val help: String, val read: (AwakeSettings) -> Sensitivity,
    val adjust: (AwakeSettings, Sensitivity) -> AwakeSettings,
) {
    MOTION("Movement", "Strong or repeated motion from your phone or sonar.",
        AwakeSettings::motion, { p, v -> p.copy(motion = v) }),
    PULSE("Heart rate", "A sustained rise in heart rate, or a rise with movement. Requires a connected sensor.",
        AwakeSettings::pulse, { p, v -> p.copy(pulse = v) }),
    LIGHT("Light increase", "A sudden increase in light alongside activity. Requires Room light.",
        AwakeSettings::light, { p, v -> p.copy(light = v) }),
    SOUND("Sound increase", "A jump in volume alongside activity. Requires Analyze sounds. Clips can stay off.",
        AwakeSettings::sound, { p, v -> p.copy(sound = v) }),
}

@Composable
fun AwakeOptions(vm: SleepModel, rules: AwakeSettings) {
    val enabled = Trigger.entries.count { it.read(rules) != Sensitivity.OFF }
    Fold(Icons.Rounded.Visibility, "Awake detection", "${quantity(enabled, "sensor rule")} on") {
        Hint("Choose what can mark you awake. A higher sensitivity can flag shorter or smaller changes. These rules don’t turn sensors on.")
        var selected by rememberSaveable { mutableStateOf(Trigger.MOTION) }
        var menu by remember { mutableStateOf(false) }
        Box {
            TextButton({ menu = true }) {
                Text(selected.title, style = face.titleMedium)
                Icon(Icons.Rounded.ArrowDropDown, "Choose awake trigger")
            }
            DropdownMenu(menu, { menu = false }) {
                for (trigger in Trigger.entries) DropdownMenuItem(
                    text = { Text("${trigger.title} · ${trigger.read(rules).label}") },
                    onClick = { selected = trigger; menu = false })
            }
        }
        Hint(selected.help)
        Choices(Sensitivity.entries, selected.read(rules), Sensitivity::label) { level ->
            val trigger = selected
            vm.settings { it.copy(awake = trigger.adjust(it.awake, level)) }
        }
        Toggle("Mark snoozes as awake", rules.snooze, "Snoozing always leaves a marker in the report.") { checked ->
            vm.settings { it.copy(awake = it.awake.copy(snooze = checked)) }
        }
        Text("Time awake per marker", style = face.titleMedium)
        Hint("Applies to “I’m awake”, phone unlocks and snoozes when enabled.")
        Choices(listOf(1, 2, 3, 5, 10), rules.markerMin, ::minutesText) { time ->
            vm.settings { it.copy(awake = it.awake.copy(markerMin = time)) }
        }
        if (rules != AwakeSettings()) TextButton({ vm.settings { it.copy(awake = AwakeSettings()) } }) {
            Text("Reset awake detection")
        }
    }
}

@Composable
fun AwakeSelector(session: Session, revision: List<Byte>, use: (IntRange) -> Unit) {
    val samples = session.samples
    val periods = remember(samples) { samples.awakePeriods() }
    if (periods.isEmpty()) return
    var selected by rememberReview(revision, 0)
    val index = selected.coerceIn(periods.indices)
    val current = periods[index]
    val n = session.night
    val from = samples[current.range.first].at
    val last = samples[current.range.last]
    val until = minOf(n.end, last.at + last.seconds * 1000)
    Text("Awake periods", style = face.titleMedium)
    Hint("These are estimates and markers. The reason shows which rule applied. Use a period below to correct it.")
    Gap()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        PaddedIcon(Icons.Rounded.ChevronLeft, "Previous awake period", index > 0) { selected = index - 1 }
        Text("${index + 1} of ${periods.size} · ${secondsText(current.seconds)}", style = face.titleSmall)
        PaddedIcon(Icons.Rounded.ChevronRight, "Next awake period", index < periods.lastIndex) { selected = index + 1 }
    }
    Text("${atTime(n, from)} – ${atTime(n, until)}", style = face.titleMedium)
    Hint(current.reasons.joinToString(" · "))
    TextButton({ use(current.range) }) { Text("Select this period") }
    Gap()
}
