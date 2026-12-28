package com.seemantgeolabs.xpsleep.audio

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/** A stalled document provider must not hold up an alarm, dismissal or a playlist change. */
internal class AudioFile(
    private val attributes: AudioAttributes,
    initialVolume: Float,
    private val source: (MediaPlayer) -> Unit,
    private val fallback: () -> Unit,
) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("XP audio file").apply { start() }
    private val worker = Handler(thread.looper)
    private val closed = AtomicBoolean()
    private val failed = Runnable { if (release()) fallback() }
    private var media: MediaPlayer? = null
    private var started = false
    @Volatile private var volume = initialVolume

    /** Alarms loop until dismissed. A playlist advances only after a successful completion. */
    fun play(completed: (() -> Unit)? = null) {
        main.postDelayed(failed, 3000)
        worker.post {
            if (closed.get()) return@post
            try {
                val player = MediaPlayer()
                media = player
                player.setAudioAttributes(attributes)
                player.setOnErrorListener { _, _, _ -> main.post(failed); true }
                player.setOnPreparedListener(::ready)
                source(player)
                if (!closed.get()) {
                    player.isLooping = completed == null
                    if (completed != null) player.setOnCompletionListener {
                        main.post { if (release()) completed() }
                    }
                    player.prepareAsync()
                }
            } catch (_: Exception) { main.post(failed) }
        }
    }

    private fun ready(player: MediaPlayer) {
        if (closed.get()) return
        try {
            player.setVolume(volume, volume)
            player.start()
            started = true
            main.removeCallbacks(failed)
        } catch (_: IllegalStateException) { main.post(failed) }
    }

    fun gain(value: Float) {
        volume = value
        if (closed.get()) return
        worker.post {
            if (started && !closed.get()) {
                try { media?.setVolume(value, value) }
                catch (_: IllegalStateException) { main.post(failed) }
            }
        }
    }

    private fun release(): Boolean {
        if (!closed.compareAndSet(false, true)) return false
        main.removeCallbacks(failed)
        worker.post {
            try { media?.release() }
            finally { thread.quitSafely() }
        }
        return true
    }

    override fun close() { release() }
}
