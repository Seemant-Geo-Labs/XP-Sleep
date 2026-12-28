package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import java.net.URI

/** Keep the user's ordering, never a copy of an external song or its display name. */
@Serializable
data class Playlist(
    val files: List<String> = emptyList(),
    val repeat: Boolean = false,
) {
    fun checked(): Playlist = apply {
        require(files.size <= LIMIT) { "A playlist can hold up to $LIMIT files." }
        require(files.distinct().size == files.size)
        files.forEach { require(it.isDocument()) { "Choose an audio file on this device." } }
    }

    fun add(chosen: List<String>) = copy(files = (files + chosen).distinct()).checked()
    fun remove(file: String) = copy(files = files - file)

    fun moveUp(index: Int): Playlist {
        require(index in 1..files.lastIndex)
        val ordered = files.toMutableList()
        ordered.add(index - 1, ordered.removeAt(index))
        return copy(files = ordered)
    }

    fun following(index: Int): Int? = when {
        index !in files.indices -> null
        index < files.lastIndex -> index + 1
        repeat -> 0
        else -> null
    }

    companion object { const val LIMIT = 12 }
}

/** Local content grants are checked again by Android at playback. */
internal fun String.isDocument(): Boolean {
    if (length >= 2048 || !startsWith("content://") || any(Char::isISOControl)) return false
    val uri = runCatching { URI(this) }.getOrNull() ?: return false
    return !uri.authority.isNullOrBlank() && uri.userInfo == null && !uri.path.isNullOrBlank()
}

/** One snapshot for a playback session. Timer changes can keep the same track and position. */
@Serializable
internal data class SoundProgram(
    val mix: Map<String, Int>,
    val playlist: Playlist?,
    val minutes: Int,
    val fadeOnRest: Boolean,
    val minimumMin: Int,
    val volume: Int,
) {
    fun checked(): SoundProgram = apply {
        require(minutes in 0..720 && minimumMin in WindDown.minimums && volume in 1..100)
        if (playlist == null) {
            mix.checkedMix()
            require(mix.values.any { it > 0 }) { "Choose at least one sound." }
        } else {
            require(mix.isEmpty())
            require(playlist.checked().files.isNotEmpty()) { "Choose an audio file first." }
        }
    }

    fun checkIndex(index: Int) {
        if (playlist == null) require(index == 0) else require(index in playlist.files.indices)
    }

    fun start(at: Long, index: Int): PlaybackTimer {
        checked()
        checkIndex(index)
        return PlaybackTimer.start(at, minutes, fadeOnRest).copy(
            minimumMin = minimumMin, level = volume, playlist = playlist, index = index,
        )
    }
}

internal fun Preferences.soundProgram(): SoundProgram {
    val settings = windDown
    val playlist = settings.playlist.takeIf { settings.useFiles }
    return SoundProgram(if (playlist == null) mix else emptyMap(), playlist, soundMin, settings.fadeOnRest,
        settings.minimumMin, settings.level).checked()
}
