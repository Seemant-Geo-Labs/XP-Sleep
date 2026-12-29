package com.seemantgeolabs.xpsleep.sensors

import com.seemantgeolabs.xpsleep.audio.Downsample
import com.seemantgeolabs.xpsleep.audio.SoundModel
import com.seemantgeolabs.xpsleep.audio.SoundWindow
import com.seemantgeolabs.xpsleep.core.Event
import com.seemantgeolabs.xpsleep.core.Preferences
import com.seemantgeolabs.xpsleep.core.Sonar
import java.io.Closeable

/** Identity changes both when a new microphone connects and when its buffers are discarded. */
internal class AcousticRevision
internal typealias SoundDetection = (event: Event, pcm: ShortArray?, revision: AcousticRevision) -> Unit

/** The microphone thread owns the filters, model and raw audio. Never run inference under the sensor lock. */
internal class AcousticFrames(
    private val window: SensorWindow, private val rate: Int, private var sonar: Sonar?,
) : Closeable {
    private var revision = window.acousticRevision
    private var lastSound: Long? = null
    private var sounds: SoundWindow? = null
    private val down = Downsample()
    private val speech = ShortArray(16_000 / Sonar.FPS)
    val probing get() = sonar != null

    fun stopSonar() { sonar = null }

    fun listen(openModel: () -> SoundModel, prefs: Preferences, time: () -> Long, event: SoundDetection) {
        check(sounds == null)
        sounds = SoundWindow(openModel, prefs.clips, { detection, pcm ->
            if (revision === window.acousticRevision) event(detection, pcm, revision) else pcm?.fill(0)
        }, { db, snoring, status -> window.noise(db, snoring, revision, status) }, prefs.soundDetection, time)
    }

    /** A live stream ends on disconnection or failure. Drop pending audio before close can deliver it. */
    fun capture(elapsed: () -> Long, read: (ShortArray) -> Boolean) {
        val block = ShortArray(rate / Sonar.FPS)
        try {
            while (read(block)) feed(block, elapsed())
        } finally {
            block.fill(0)
            discardSound()
        }
    }

    fun feed(block: ShortArray, elapsed: Long) {
        val current = window.acousticRevision
        if (current !== revision) {
            // The block in flight when the tracker closed its interval may straddle the boundary.
            revision = current
            sonar?.reset()
            discardSound()
            return
        }
        sonar?.let { window.echo(it.process(block, elapsed), elapsed, revision) }
        val input = sounds ?: return
        val previous = lastSound
        if (previous != null && elapsed - previous !in 0 until 1000L) discardSound()
        lastSound = elapsed
        if (rate == Sonar.RATE) {
            down.apply(block, speech)
            input.feed(speech)
        } else input.feed(block)
    }

    private fun discardSound() {
        lastSound = null
        sounds?.discard()
        clearFilter()
    }

    private fun clearFilter() {
        speech.fill(0)
        down.reset()
    }

    override fun close() {
        if (revision !== window.acousticRevision) discardSound()
        try { sounds?.close() } finally { clearFilter() }
    }
}
