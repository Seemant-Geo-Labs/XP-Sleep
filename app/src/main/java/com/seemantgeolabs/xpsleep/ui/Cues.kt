package com.seemantgeolabs.xpsleep.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.audio.playCue
import com.seemantgeolabs.xpsleep.core.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private fun SleepModel.cues(edit: (CueSettings) -> CueSettings) =
    settings { it.copy(cues = edit(it.cues)) }

@Composable
fun DreamOptions(vm: SleepModel, prefs: Preferences) {
    val options = prefs.cues
    val start = prefs.lucidMin
    val summary = if (start == 0) "Off" else "${options.dream.mode.label} · after ${minutesText(start)}"
    Fold(Icons.Rounded.NightsStay, "Lucid dream cue", summary) {
        Hint("During a quiet stretch, give a gentle reminder to notice a dream. Timing uses estimated rest. Your phone can’t tell if you’re dreaming.")
        Gap()
        Text("First cue after", style = face.titleMedium)
        Choices(listOf(0, 180, 240, 270, 300, 360), start, { if (it == 0) "Off" else minutesText(it) }) { value ->
            vm.settings { it.copy(lucidMin = value) }
        }
        if (start == 0) return@Fold
        Text("Quiet time needed", style = face.titleMedium)
        Choices(listOf(1, 2, 3, 5), options.quietMin, ::minutesText) { minutes ->
            vm.cues { it.copy(quietMin = minutes) }
        }
        Text("Cues per night", style = face.titleMedium)
        Choices((1..4).toList(), options.dreamCount, Int::toString) { count ->
            vm.cues { it.copy(dreamCount = count) }
        }
        if (options.dreamCount > 1) {
            Text("Wait between cues", style = face.titleMedium)
            Choices(listOf(30, 60, 90, 120, 180), options.dreamGapMin, ::minutesText) { minutes ->
                vm.cues { it.copy(dreamGapMin = minutes) }
            }
        }
        CueEditor(vm, options.dream) { edit -> vm.cues { it.copy(dream = edit(it.dream)) } }
    }
}

@Composable
fun SnoreOptions(vm: SleepModel, p: Preferences) {
    val options = p.cues
    val summary = if (p.nudge) "${options.snore.mode.label} · ${options.snoreCount} detections" else "Off"
    Fold(Icons.Rounded.NotificationsActive, "Snore cue", summary) {
        Toggle("Respond to snoring", p.nudge, "Give a cue after repeated possible snores in 90 seconds. Other people or playback can trigger it.") {
            on -> vm.settings { it.copy(nudge = on) }
        }
        if (!p.nudge) return@Fold
        Text("Detections needed", style = face.titleMedium)
        Choices((2..5).toList(), options.snoreCount, Int::toString) { count ->
            vm.cues { it.copy(snoreCount = count) }
        }
        Text("Wait between cues", style = face.titleMedium)
        Choices(listOf(5, 10, 15, 30, 60), options.snoreGapMin, ::minutesText) { minutes ->
            vm.cues { it.copy(snoreGapMin = minutes) }
        }
        Text("Limit per session", style = face.titleMedium)
        Choices(listOf(1, 3, 6, 12, 20, 30), options.snoreLimit, Int::toString) { count ->
            vm.cues { it.copy(snoreLimit = count) }
        }
        CueEditor(vm, options.snore) { edit -> vm.cues { it.copy(snore = edit(it.snore)) } }
    }
}

@Composable
private fun CueEditor(vm: SleepModel, cue: Cue, change: ((Cue) -> Cue) -> Unit) {
    Gap()
    Text("Cue type", style = face.titleMedium)
    Choices(CueMode.entries, cue.mode, CueMode::label) { mode -> change { it.copy(mode = mode) } }
    if (cue.mode != CueMode.VIBRATE) {
        SliderRow("Cue volume", cue.volume, 1..40, 1, "${cue.volume}%") { level -> change { it.copy(volume = level) } }
        Hint("Uses your media volume and current audio output.")
        Gap()
    }
    if (cue.mode != CueMode.BEEP) {
        Text("Vibration length", style = face.titleMedium)
        Choices(listOf(100, 200, 300, 500), cue.vibrationMs, { "$it ms" }) { ms ->
            change { it.copy(vibrationMs = ms) }
        }
    }
    Text("Pulses per cue", style = face.titleMedium)
    Choices((1..5).toList(), cue.pulses, Int::toString) { count -> change { it.copy(pulses = count) } }
    Hint("A cue can wake you or a partner. Try it before bed.")
    Gap()
    val scope = rememberCoroutineScope()
    var preview by remember(cue) { mutableStateOf<Job?>(null) }
    fun stop() {
        preview?.cancel()
        preview = null
    }
    LifecycleResumeEffect(cue) { onPauseOrDispose { stop() } }
    Secondary(if (preview != null) "Stop preview" else "Preview cue",
        if (preview != null) Icons.Rounded.Stop else Icons.Rounded.PlayArrow) {
        if (preview != null) stop() else preview = scope.launch {
            if (!playCue(vm.context, cue)) vm.show("Cue unavailable. Check media volume and vibration.")
            preview = null
        }
    }
}
