package com.seemantgeolabs.xpsleep.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.core.content.ContextCompat
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/** Hold focus across one playlist. Never resume private audio after an interruption. */
internal class ClipOutput(private val context: Context, private val stop: () -> Unit) : Closeable {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { if (held && it < 0) interrupt() }.build()
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = interrupt()
    }
    private var held = false
    private var active: MediaPlayer? = null

    private fun interrupt() {
        close()
        stop()
    }

    private fun acquire() {
        if (held) return
        check(manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        held = true
        ContextCompat.registerReceiver(context, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    suspend fun play(file: File, progress: (Int, Int) -> Unit): Boolean {
        acquire()
        val player = MediaPlayer()
        active = player
        try {
            val ready = CompletableDeferred<Boolean>()
            val ended = CompletableDeferred<Boolean>()
            player.setAudioAttributes(attributes)
            player.setDataSource(file.absolutePath)
            player.setOnPreparedListener { ready.complete(true) }
            player.setOnCompletionListener { ended.complete(true) }
            player.setOnErrorListener { _, _, _ -> ready.complete(false); ended.complete(false); true }
            player.prepareAsync()
            if (withTimeoutOrNull(5000) { ready.await() } != true || active !== player) return false
            player.start()
            while (currentCoroutineContext().isActive && active === player && !ended.isCompleted) {
                progress(player.currentPosition, player.duration)
                delay(80)
            }
            return active === player && ended.await()
        } finally {
            if (active === player) releasePlayer()
        }
    }

    private fun releasePlayer() {
        active?.release()
        active = null
    }

    override fun close() {
        releasePlayer()
        if (!held) return
        held = false
        runCatching { context.unregisterReceiver(unplugged) }
        runCatching { manager.abandonAudioFocusRequest(focus) }
    }
}
