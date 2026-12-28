package com.seemantgeolabs.xpsleep.audio

import android.app.PendingIntent
import android.app.Service
import android.content.*
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class SoundService : Service() {
    companion object {
        private val playback = MutableStateFlow<PlaybackTimer?>(null)
        val current = playback.asStateFlow()
        private val error = MutableStateFlow<String?>(null)
        val problem = error.asStateFlow()
        private val stops = MutableStateFlow(0L)
        private const val STOP_COUNT = "stops"
        private const val STOP = "stop"
        private const val ADJUST = "adjust"
        private const val SELECT = "select"

        fun start(context: Context, prefs: Preferences, index: Int = 0) {
            val program = prefs.soundProgram()
            program.checkIndex(index)
            val intent = Intent(context, SoundService::class.java)
                .putExtra(STOP_COUNT, stops.value)
                .putExtra("program", json.encodeToString(program)).putExtra("index", index)
            checkNotNull(context.startForegroundService(intent))
        }

        fun adjust(context: Context, mix: Map<String, Int>) {
            val timer = current.value ?: return
            if (timer.playlist != null) return
            if (mix.none { it.value > 0 }) return stop()
            context.startService(Intent(context, SoundService::class.java).setAction(ADJUST)
                .putExtra("start", timer.start).putExtra("mix", json.encodeToString(mix)))
        }

        fun select(context: Context, timer: PlaybackTimer, index: Int) {
            if (timer.playlist == null || index !in timer.playlist.files.indices) return
            context.startService(Intent(context, SoundService::class.java).setAction(SELECT)
                .putExtra("start", timer.start).putExtra("index", index))
        }

        // A direct stopService can tear down a queued foreground start before Android delivers it.
        // Invalidate pending mixes and let the service close any current player on its main thread.
        fun stop() { stops.update { it + 1 } }
        fun clearProblem() { error.value = null }

        fun changeTimer(minutes: Int) {
            playback.update { timer ->
                timer ?: return@update null
                val start = SystemClock.elapsedRealtime()
                val end = PlaybackTimer.start(start, minutes, timer.fadeOnRest).end
                timer.copy(start = start, end = end, fading = false)
            }
        }

        fun levels(settings: WindDown) {
            playback.update { timer ->
                if (timer == null || settings.useFiles != (timer.playlist != null)) timer
                else timer.copy(level = settings.level, minimumMin = settings.minimumMin, fadeOnRest = settings.fadeOnRest)
            }
        }

        fun checkRest(at: Long, history: List<Sample>) {
            val timer = current.value ?: return
            val changed = timer.fade(SystemClock.elapsedRealtime(), at, history) ?: return
            playback.compareAndSet(timer, changed)
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var audio: Player? = null
    private var lastStartId = 0
    private var stopCount = 0L
    private var session = ""
    private var mix: Map<String, Int> = emptyMap()
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { stop() }
    }

    override fun onCreate() {
        super.onCreate()
        channels()
        scope.launch {
            stops.collect { if (audio != null && it != stopCount) finish() }
        }
        scope.launch {
            playback.collectLatest { timer ->
                if (timer != null) {
                    audio?.gain(timer.volume(SystemClock.elapsedRealtime()))
                    if (timer.end != 0L) fadeAfter(timer)
                }
            }
        }
        ContextCompat.registerReceiver(this, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        try {
            when {
                intent == null -> finish()
                intent.action == STOP -> if (audio == null || intent.hasCategory(session)) finish()
                intent.action != null -> update(intent)
                else -> begin(intent)
            }
        } catch (_: RuntimeException) {
            fail("Couldn’t play audio. Check the file and media volume.")
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        val program = json.decodeFromString<SoundProgram>(requireNotNull(intent.getStringExtra("program")))
        val timer = program.start(SystemClock.elapsedRealtime(), intent.getIntExtra("index", 0))
        val owner = newId()
        session = owner
        mix = program.mix
        promote(timer)
        stopCount = intent.getLongExtra(STOP_COUNT, -1)
        if (stopCount != stops.value || AlarmClock.get(this).book.ringing.isNotEmpty()) return finish()
        if (TrackingService.live.value.running?.savingPower == true) return fail("Battery reserve is on. Playback is off.")
        audio?.close()
        error.value = null
        val player = Player(this) { scope.launch { if (session == owner) finish() } }
        audio = player
        playback.value = timer
        player.gain(timer.volume(SystemClock.elapsedRealtime()))
        if (timer.playlist != null) playTrack(timer) else {
            player.adjust(mix)
            player.play()
        }
    }

    private fun update(intent: Intent) {
        val timer = playback.value ?: return finish()
        if (timer.start != intent.getLongExtra("start", -1)) return
        if (intent.action == SELECT && timer.playlist != null) {
            val index = intent.getIntExtra("index", -1)
            if (index in timer.playlist.files.indices) switch(timer.copy(index = index))
        } else if (intent.action == ADJUST && timer.playlist == null) {
            val selected = json.decodeFromString<Map<String, Int>>(requireNotNull(intent.getStringExtra("mix")))
            selected.checkedMix()
            mix = selected
            audio?.adjust(mix)
            promote(timer)
        }
    }

    private fun promote(timer: PlaybackTimer) {
        val action = Intent(this, SoundService::class.java).setAction(STOP).addCategory(session)
        val stop = PendingIntent.getService(this, 44, action, PI_FLAGS)
        val text = timer.playlist?.let { "Local audio · ${timer.index + 1} of ${it.files.size}" }
            ?: mix.filterValues { it > 0 }.keys.mapNotNull { SOUNDS[it] }.joinToString(" · ")
        val note = notice(MUSIC, "Wind-down sounds", text)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true).setContentIntent(openApp("sounds")).addAction(0, "Stop", stop).build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, MUSIC_ID, note, type)
    }

    private fun switch(timer: PlaybackTimer) {
        playback.value = timer
        promote(timer)
        playTrack(timer)
    }

    private fun playTrack(timer: PlaybackTimer) {
        val file = requireNotNull(timer.playlist).files[timer.index]
        audio?.playTrack(file, completed = {
            val next = playback.value?.advance(SystemClock.elapsedRealtime())
            if (next == null) finish() else switch(next)
        }, failed = {
            fail("Couldn’t play track ${timer.index + 1}. Remove it and choose a playable file on this phone.")
        })
    }

    private fun fail(message: String) {
        error.value = message
        finish()
    }

    private suspend fun fadeAfter(timer: PlaybackTimer) {
        delay(timer.end - SystemClock.elapsedRealtime() - PlaybackTimer.FADE_MS)
        while (currentCoroutineContext().isActive) {
            val now = SystemClock.elapsedRealtime()
            if (now >= timer.end) break
            audio?.gain(timer.volume(now))
            delay(250)
        }
        if (playback.value == timer) finish()
    }

    private fun finish() {
        releasePlayer()
        stopSelf(lastStartId)
    }

    private fun releasePlayer() {
        session = ""
        audio?.close()
        audio = null
        val files = playback.value?.playlist?.files
        playback.value = null
        if (files != null) {
            val app = applicationContext
            kotlin.concurrent.thread { app.releaseUnusedAudio(files) }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        releasePlayer()
        runCatching { unregisterReceiver(unplugged) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
