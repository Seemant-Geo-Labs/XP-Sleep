package com.seemantgeolabs.xpsleep.data

import com.seemantgeolabs.xpsleep.core.*
import java.io.File
import java.io.IOException

/** Write private clips under fresh names until the journal and alarm schedule have both committed. */
internal class RestoreFiles(
    private val batch: ImportBatch,
    private val audio: Boolean,
    private val clip: (String) -> File,
) {
    private val created = mutableListOf<File>()
    private val obsolete = mutableListOf<File>()

    /** An unchanged entry keeps its original bytes and the version used by open editors. */
    fun prepare(night: Night, previous: Session?): Session? {
        val incoming = batch.session(night)
        val unused = previous?.events.orEmpty().filterTo(mutableListOf()) { it.clip != null }
        val record = when {
            night.clipCount == 0 -> incoming
            !audio -> incoming.withoutClips()
            else -> restore(incoming, unused)
        }
        unused.mapTo(obsolete) { clip(requireNotNull(it.clip)) }
        return record.takeUnless { it == previous }
    }

    /** Reserve unchanged names before an earlier, renamed recording can claim the same file. */
    private fun restore(incoming: Session, unused: MutableList<Event>): Session {
        val names = incoming.events.mapNotNullTo(mutableSetOf()) { it.clip }
        val exact = unused.mapNotNull { it.clip }.filterTo(mutableSetOf()) { id ->
            id in names && batch.recording(id) { sameRecording(id, it) }
        }
        unused.removeAll { it.clip in exact }
        return incoming.copy(events = incoming.events.map { event ->
            val id = event.clip
            if (id == null || id in exact) event
            else batch.recording(id) { bytes -> event.copy(clip = reuse(event, bytes, unused) ?: save(bytes)) }
        })
    }

    /** A single timestamp can have several recordings, including ones that have since expired. */
    private fun reuse(event: Event, bytes: ByteArray, unused: MutableList<Event>): String? {
        val prior = unused.find {
            it.at == event.at && it.type == event.type && sameRecording(requireNotNull(it.clip), bytes)
        } ?: return null
        unused.remove(prior)
        return prior.clip
    }

    private fun sameRecording(id: String, bytes: ByteArray) = try {
        Wav.read(clip(id), bytes::contentEquals)
    } catch (_: IOException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun save(bytes: ByteArray): String {
        val id = newId()
        val dest = clip(id)
        check(dest.createNewFile()) { "Couldn’t create a new recording." }
        created.add(dest)
        dest.writeBytes(bytes)
        return id
    }

    fun commit() { obsolete.forEach { it.delete() } }
    fun rollback() { created.forEach { it.delete() } }
}
