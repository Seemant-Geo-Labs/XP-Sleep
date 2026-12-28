package com.seemantgeolabs.xpsleep.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

data class Recording(val night: Night, val event: Event) {
    val id = requireNotNull(event.clip)

    /** Change this clip without overwriting later edits to unrelated notes or measurements. */
    fun update(current: Session, remove: Boolean): Session {
        require(current.night.id == night.id && event in current.events) {
            "This recording changed. Reopen it before trying again."
        }
        return if (remove) current.removeClips(setOf(id)) else current.star(id)
    }
}

data class RecordingPage(val clips: List<Recording>, val more: Boolean, val unreadable: Int) {
    companion object { const val SIZE = 12 }
}

/** Use the journal's order. Only decode entries with clips and retain at most one page of matches. */
data class RecordingFilter(
    val starred: Boolean = false, val type: EventType? = null, val wakeDay: Long? = null,
) {
    private fun count(night: Night): Int = when {
        wakeDay != null && night.date.toEpochDay() != wakeDay -> 0
        starred -> night.starredCount
        else -> night.clipCount
    }

    private fun matches(event: Event) = event.clip != null && (!starred || event.starred) &&
        (type == null || event.type == type)

    suspend fun page(history: List<Night>, index: Int, read: (String) -> Session?): RecordingPage {
        require(index in 0..Archive.MAX_RECORDS * MAX_CLIPS / RecordingPage.SIZE)
        val context = currentCoroutineContext()
        var skip = index * RecordingPage.SIZE
        var unreadable = 0
        val items = mutableListOf<Recording>()
        for (night in history) {
            context.ensureActive()
            val candidates = count(night)
            if (candidates == 0) continue
            if (type == null && skip >= candidates) {
                skip -= candidates
                continue
            }
            val session = read(night.id)
            if (session == null || session.night != night) {
                unreadable++
                continue
            }
            val events = session.events.filter(::matches).sortedByDescending { it.at }
            for (event in events) {
                if (skip > 0) skip--
                else if (items.size == RecordingPage.SIZE) return RecordingPage(items, true, unreadable)
                else items += Recording(night, event)
            }
        }
        return RecordingPage(items, false, unreadable)
    }
}

/** Peak amplitude of 16-bit mono PCM, relative to the recording's digital full scale. */
data class ClipWaveform(val milliseconds: Int, val peaks: List<Float>, val peakDb: Int?) {
    companion object {
        private const val BARS = 64

        fun load(file: File): ClipWaveform {
            val bytes = Wav.read(file)
            val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val size = pcm.remaining()
            val bars = FloatArray(minOf(size, BARS))
            for (index in 0 until size) {
                val bucket = index * bars.size / size
                val peak = abs(pcm.get().toInt()) / 32768f
                bars[bucket] = maxOf(bars[bucket], peak)
            }
            val loudest = bars.max()
            val db = if (loudest == 0f) null else (20 * log10(loudest)).roundToInt()
            return ClipWaveform((size / 16.0).roundToInt(), bars.toList(), db)
        }
    }
}
