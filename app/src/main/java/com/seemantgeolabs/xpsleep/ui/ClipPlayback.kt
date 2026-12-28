package com.seemantgeolabs.xpsleep.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.audio.ClipOutput
import com.seemantgeolabs.xpsleep.core.Recording
import com.seemantgeolabs.xpsleep.core.Wav
import com.seemantgeolabs.xpsleep.platform.SaveLocalDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A queue belongs to this screen. Only natural completion advances to another private recording. */
@Stable
internal class ClipPlayback {
    private var queue by mutableStateOf<List<String>>(emptyList())
    val current get() = queue.firstOrNull()
    var progress by mutableFloatStateOf(0f)
        private set

    fun play(ids: List<String>) {
        progress = 0f
        queue = ids
    }

    fun stop() = play(emptyList())

    fun complete(id: String) {
        if (id == current) play(queue.drop(1))
    }

    fun update(id: String, position: Int, duration: Int) {
        if (current == id && duration > 0) progress = (position.toFloat() / duration).coerceIn(0f, 1f)
    }
}

@Composable
internal fun rememberClipPlayback(vm: SleepModel): ClipPlayback {
    val playback = remember { ClipPlayback() }
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(playback) {
        val output = ClipOutput(vm.context, playback::stop)
        val listener = scope.launch {
            launch { AlarmService.active.filterNotNull().collect { playback.stop() } }
            snapshotFlow { playback.current }.collectLatest { id ->
                when {
                    id == null -> output.close()
                    AlarmService.active.value != null -> playback.stop()
                    else -> playback.listen(vm, output, id)
                }
            }
        }
        onPauseOrDispose {
            playback.stop()
            listener.cancel()
            output.close()
        }
    }
    return playback
}

private suspend fun ClipPlayback.listen(vm: SleepModel, output: ClipOutput, id: String) {
    val played = try {
        // A queued clip can be off screen, with no preview to check its format.
        val file = withContext(Dispatchers.IO) { vm.store.clip(id).also { Wav.read(it) { Unit } } }
        if (current != id) return
        output.play(file) { position, duration -> update(id, position, duration) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
    if (current != id) return
    if (played) complete(id) else {
        stop()
        vm.show("Can’t play this clip. Check the recording and your audio output.")
    }
}

@Composable
internal fun rememberClipExport(vm: SleepModel): (Recording) -> Unit {
    var exporting by rememberSaveable { mutableStateOf("") }
    val writer = rememberLauncherForActivityResult(SaveLocalDocument("audio/wav")) { dest ->
        val requested = exporting
        exporting = ""
        if (dest != null) vm.work("Saving clip", {
            Wav.read(vm.store.clip(requested)) { bytes ->
                requireNotNull(vm.context.contentResolver.openOutputStream(dest, "wt")).use { it.write(bytes) }
            }
        }) { vm.show("Audio saved") }
    }
    return { recording ->
        exporting = recording.id
        writer.launch("XP-Sleep-${recording.event.at}.wav")
    }
}

@Composable
private fun PlayClip(id: String, player: ClipPlayback, available: Boolean) {
    if (player.current == id) PaddedIcon(Icons.Rounded.Stop, "Stop playback", onClick = player::stop)
    else PaddedIcon(Icons.Rounded.PlayArrow, "Play clip", available) { player.play(listOf(id)) }
}

@Composable
internal fun ClipActions(
    vm: SleepModel, clip: Recording, player: ClipPlayback, export: (Recording) -> Unit, available: Boolean,
) {
    var remove by remember(clip) { mutableStateOf(false) }
    var save by remember(clip) { mutableStateOf(false) }
    val starred = clip.event.starred
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        PlayClip(clip.id, player, available)
        IconButton({ player.stop(); vm.changeClip(clip, false) }, enabled = vm.operation == null) {
            if (starred) Icon(Icons.Rounded.Star, "Unstar clip", tint = palette.tertiary)
            else Icon(Icons.Rounded.StarBorder, "Star clip", tint = palette.onSurface)
        }
        PaddedIcon(Icons.Rounded.Download, "Save clip", available && vm.operation == null) { player.stop(); save = true }
        PaddedIcon(Icons.Rounded.DeleteOutline, "Delete clip", vm.operation == null) { player.stop(); remove = true }
    }
    if (save) Confirm("Save a WAV copy?", "Anyone with access to the file can listen. Deleting the clip in XP-Sleep leaves this copy in place.",
        "Choose folder", { save = false }) {
        save = false
        export(clip)
    }
    if (remove) {
        val title = if (starred) "Delete starred recording?" else "Delete recording?"
        Confirm(title, "Keep the event label and permanently delete its audio.", "Delete", { remove = false }, true) {
            remove = false
            vm.changeClip(clip, true)
        }
    }
}
