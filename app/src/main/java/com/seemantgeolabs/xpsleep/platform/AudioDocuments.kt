package com.seemantgeolabs.xpsleep.platform

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.ClockState
import com.seemantgeolabs.xpsleep.audio.SoundService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.data.SleepStore
import java.util.concurrent.ConcurrentHashMap

internal class OpenAudioFiles : ActivityResultContract<Unit, List<Uri>>() {
    private val picker = ActivityResultContracts.OpenMultipleDocuments()

    override fun createIntent(context: Context, input: Unit): Intent =
        picker.createIntent(context, arrayOf("audio/*")).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            .addCategory(Intent.CATEGORY_OPENABLE)

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> =
        picker.parseResult(resultCode, intent).takeIf { files -> files.all { it.toString().isDocument() } }.orEmpty()
}

internal fun ContentResolver.readableAudio() =
    persistedUriPermissions.filter { it.isReadPermission }.mapTo(mutableSetOf()) { it.uri.toString() }

/** File names stay out of notifications, saved state, logs and the journal. Never query an unapproved URI. */
internal fun ContentResolver.trackNames(playlist: Playlist): List<String?> {
    val accessible = runCatching { readableAudio() }.getOrDefault(emptySet())
    return playlist.files.map { file ->
        if (file !in accessible) null else runCatching {
            query(file.toUri(), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { rows ->
                if (!rows.moveToFirst()) null else rows.getString(0)?.filterNot { it.isISOControl() || it in '\u202A'..'\u202E' }
                    ?.trim()?.limitedTo(80)?.ifBlank { null }
            }
        }.getOrNull()
    }
}

/** Another Android task can open a new model while a draft is behind a picker or a test alarm. */
internal class AudioDraft {
    fun editing(open: Boolean) {
        if (open) editors.add(this) else editors.remove(this)
    }

    /** Roll back a new grant if the owner closed the editor while Android was answering. */
    fun select(resolver: ContentResolver, file: Uri) {
        check(this in editors)
        resolver.withReadAccess(listOf(file)) { check(this in editors) }
    }

    companion object {
        private val editors = ConcurrentHashMap.newKeySet<AudioDraft>()
        val inUse get() = editors.isNotEmpty()
    }
}

/** Serialize grant changes across windows. A failed multi-selection must preserve existing sounds. */
private object GrantChanges
internal fun ContentResolver.withReadAccess(files: List<Uri>, save: () -> Unit) = synchronized(GrantChanges) {
    val previous = readableAudio()
    val added = mutableListOf<Uri>()
    try {
        for (uri in files.distinct()) {
            require(uri.toString().isDocument())
            if (uri.toString() in previous) continue
            takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            added += uri
        }
        save()
    } catch (e: Exception) {
        added.forEach(::releaseAudio)
        throw e
    }
}

private fun ContentResolver.releaseAudio(uri: Uri) {
    runCatching { releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
}

private fun Alarm.usesAudio(file: String) = tone == Tone.LOCAL && audioUri == file

internal fun ClockState.retainsAudio(data: Library, file: String) =
    file in data.prefs.windDown.playlist.files || data.prefs.alarmDefaults.usesAudio(file) ||
        data.active?.prefs?.alarmDefaults?.usesAudio(file) == true || alarms.any { it.usesAudio(file) } ||
        ringing.any { it.due.alarm.usesAudio(file) }

/** Android keeps a document grant until we release it, even after its alarm is removed. */
internal fun Context.releaseUnusedAudio(candidates: Collection<String>? = null) {
    if (candidates?.isEmpty() == true || AudioDraft.inUse) return
    synchronized(GrantChanges) {
        val data = SleepStore.get(this).state.value
        if (!data.ready || AudioDraft.inUse) return
        val files = candidates ?: runCatching { contentResolver.readableAudio() }.getOrNull() ?: return
        val clock = AlarmClock.get(this)
        val playing = SoundService.current.value?.playlist?.files.orEmpty()
        for (file in files) {
            if (file !in playing && !clock.book.retainsAudio(data, file)) contentResolver.releaseAudio(file.toUri())
        }
    }
}

internal fun SleepModel.editPlaylist(before: Playlist, picked: List<Uri> = emptyList(), edit: (Playlist) -> Playlist) {
    work(job = {
        val next = edit(before).checked()
        val resolver = context.contentResolver
        resolver.withReadAccess(picked) {
            store.configure { prefs ->
                val wind = prefs.windDown
                require(wind.useFiles && wind.playlist == before && SoundService.current.value == null) {
                    "Stop playback and review the playlist before editing."
                }
                prefs.copy(windDown = wind.copy(playlist = next), autoSound = prefs.autoSound && next.files.isNotEmpty())
            }
        }
        context.releaseUnusedAudio(before.files - next.files.toSet())
    }, done = { SoundService.clearProblem(); refresh() })
}
