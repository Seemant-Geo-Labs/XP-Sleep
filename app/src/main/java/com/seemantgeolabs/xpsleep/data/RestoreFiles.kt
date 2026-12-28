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
            else -> incoming.copy(events = incoming.events.map { restore(it, unused) })
        }
        unused.mapTo(obsolete) { clip(requireNotNull(it.clip)) }
        return record.takeUnless { it == previous }
    }

    /** A prior import may have renamed the clip. Only reuse files from this entry, once each. */
    private fun restore(event: Event, unused: MutableList<Event>): Event {
        val source = event.clip ?: return event
        val prior = unused.find { it.clip == source } ?: unused.find { it.at == event.at && it.type == event.type }
        return batch.recording(source) { bytes ->
            if (prior != null && sameRecording(requireNotNull(prior.clip), bytes)) {
                unused.remove(prior)
                event.copy(clip = prior.clip)
            } else event.copy(clip = save(bytes))
        }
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
