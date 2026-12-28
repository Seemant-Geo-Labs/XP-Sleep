package com.seemantgeolabs.xpsleep.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.audio.SoundService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.OpenAudioFiles
import com.seemantgeolabs.xpsleep.platform.editPlaylist
import com.seemantgeolabs.xpsleep.platform.trackNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PlaylistSummary(vm: SleepModel, list: Playlist, playing: PlaybackTimer?) {
    val picker = rememberLauncherForActivityResult(OpenAudioFiles()) { chosen ->
        if (chosen.isNotEmpty()) vm.editPlaylist(list, chosen) { it.add(chosen.map { uri -> uri.toString() }) }
    }
    val count = list.files.size
    Section("Your playlist")
    if (count == 0) {
        Hint("Choose music, a story or a meditation on this phone. XP-Sleep remembers up to ${Playlist.LIMIT} files. Keep the originals on your device.")
    } else {
        val order = if (list.repeat) "Repeat" else "Play once"
        val status = if (playing?.playlist == list) "Track ${playing.index + 1} of $count" else quantity(count, "track")
        Hint("$status · $order")
    }
    if (playing == null && count < Playlist.LIMIT) {
        Gap()
        Secondary("Add audio files", Icons.Rounded.LibraryMusic, Modifier.fillMaxWidth()) {
            runCatching { picker.launch(Unit) }.onFailure { vm.show("Couldn’t open the file picker. Check the Files app.") }
        }
    }
}

@Composable
internal fun TrackList(vm: SleepModel, list: Playlist, playing: PlaybackTimer?, play: (Int) -> Unit) {
    if (list.files.isEmpty()) return
    val names by key(list, vm.needsRefresh) {
        produceState<List<String?>>(emptyList()) {
            value = withContext(Dispatchers.IO) { vm.context.contentResolver.trackNames(list) }
        }
    }
    Section("Play order")
    Toggle("Repeat playlist", list.repeat, "Start again after the last track.", enabled = playing == null) { repeat ->
        vm.editPlaylist(list) { it.copy(repeat = repeat) }
    }
    if (playing != null) Hint("Tap a track to play it now. Stop playback to edit the list.")
    else Hint("Tap a track to start there. Removing it from this list leaves the original file on your phone.")
    if (list.files.size == Playlist.LIMIT) Hint("Remove a track to add another.")
    Gap()
    for (index in list.files.indices) TrackRow(vm, list, playing, names, index, play)
    Gap()
    Hint("Playback can affect sound detection. A backup saves the list. On a new device, select the files again.")
}

@Composable
private fun TrackRow(
    vm: SleepModel, list: Playlist, playing: PlaybackTimer?, names: List<String?>, index: Int, play: (Int) -> Unit,
) {
    val current = playing != null && playing.playlist == list && playing.index == index
    val number = index + 1
    val name = names.getOrNull(index)
    val subtitle = when {
        current -> "Playing · $number of ${list.files.size}"
        names.isEmpty() -> "Reading file…"
        name == null -> "File name unavailable"
        else -> "Track $number"
    }
    HorizontalDivider(color = palette.outlineVariant)
    ListRow(if (current) Icons.Rounded.GraphicEq else Icons.Rounded.PlayArrow, name ?: "Track $number", subtitle,
        tail = {
            if (playing == null) {
                if (index > 0) PaddedIcon(Icons.Rounded.ArrowUpward, "Move track $number up") {
                    vm.editPlaylist(list) { it.moveUp(index) }
                }
                PaddedIcon(Icons.Rounded.RemoveCircleOutline, "Remove track $number") {
                    vm.editPlaylist(list) { it.remove(it.files[index]) }
                }
            }
        }) {
        when {
            playing == null -> play(index)
            playing.playlist == list -> SoundService.select(vm.context, playing, index)
            else -> vm.show("Stop playback before using this playlist.")
        }
    }
}
