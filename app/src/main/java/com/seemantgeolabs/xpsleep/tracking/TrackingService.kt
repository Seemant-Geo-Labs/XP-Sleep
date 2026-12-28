package com.seemantgeolabs.xpsleep.tracking

import android.app.PendingIntent
import android.app.Service
import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.ScheduledStart
import com.seemantgeolabs.xpsleep.alarms.allows
import com.seemantgeolabs.xpsleep.alarms.bedtimeNotification
import com.seemantgeolabs.xpsleep.audio.SoundService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Recovery
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.sensors.SessionSensors
import com.seemantgeolabs.xpsleep.sensors.canConnect
import com.seemantgeolabs.xpsleep.sensors.sensorAccess
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

private class StartRejected(message: String) : IllegalStateException(message)

class TrackingService : Service() {
    companion object {
        const val PAUSE = "pause"
        const val MARK = "mark"
        const val TAGS = "tags"
        const val AWAKE = "awake"
        const val STOP = "finish"
        const val DISCARD = "discard"
        const val DELAY = "delay"
        private const val START = "start"
        val live = MutableStateFlow(Live())

        internal fun start(
            context: Context, nap: NapSettings? = null, tags: List<String> = emptyList(), goal: GoalAlarm? = null,
            review: ByteArray? = null, scheduled: ScheduledStart? = null,
        ) {
            require(goal == null || nap == null)
            require(scheduled !is ScheduledStart.ScreenOff)
            require(scheduled == null || nap == null && goal == null && tags.isEmpty() && review == null)
            val intent = Intent(context, TrackingService::class.java)
                .setAction(START).putExtra("nap", nap?.let { json.encodeToString(it.checked()) })
                .putExtra("goal", goal?.let { json.encodeToString(it) })
                .putExtra("scheduled", scheduled?.let { json.encodeToString<ScheduledStart>(it) })
                .putExtra("review", review)
                .putStringArrayListExtra("tags", ArrayList(tags))
            checkNotNull(context.startForegroundService(intent))
        }
        fun command(context: Context, command: String, value: String = "", run: Running? = live.value.running) {
            if (run != null) send(context, command, value, null, run)
        }

        private fun control(context: Context, command: String, run: Running): Intent {
            val intent = Intent(context, TrackingService::class.java).setAction(command).addCategory(run.id)
                .putExtra("id", run.id)
            if (command == PAUSE) intent.addCategory("pause:${run.pauseRevision}").putExtra("revision", run.pauseRevision)
            return intent
        }

        private fun send(context: Context, command: String, value: String, stopOnDismiss: Boolean?, run: Running) {
            val intent = control(context, command, run).putExtra("value", value)
            if (stopOnDismiss != null) intent.putExtra("stopOnDismiss", stopOnDismiss)
            context.startService(intent)
        }

        fun skipWait(context: Context, id: String) {
            context.startService(Intent(context, TrackingService::class.java)
                .setAction(BedtimeWatch.CANCEL).putExtra("id", id))
        }

        fun record(context: Context, type: EventType, wake: WakeMark, stopOnDismiss: Boolean? = null) {
            val run = live.value.running ?: return
            send(context, type.name, json.encodeToString(wake.checked(type)), stopOnDismiss, run)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val store by lazy { SleepStore.get(this) }
    @Volatile private var tracker: Tracker? = null
    @Volatile private var waiting: BedtimeWatch? = null
    private var timer: Job? = null
    private val resumeTimer by lazy { ResumeTimer(this) }
    private lateinit var battery: BatteryMonitor
    private var lock: PowerManager.WakeLock? = null
    private val trackingType = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
    private var types = trackingType
    // Read and write this on the serial dispatcher. Android can deliver a new start
    // on the main thread before an earlier command finishes saving the session.
    private var lastStartId = 0
    private val phoneEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            launchSafe {
                val engine = tracker ?: return@launchSafe
                when (intent.action) {
                    Intent.ACTION_USER_PRESENT -> engine.mark(EventType.UNLOCK)
                    Intent.ACTION_TIME_CHANGED -> update(engine)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        channels()
        battery = BatteryMonitor(this) { reading -> launchSafe { onBattery(reading) } }
        val actions = IntentFilter(Intent.ACTION_USER_PRESENT).apply { addAction(Intent.ACTION_TIME_CHANGED) }
        ContextCompat.registerReceiver(this, phoneEvents, actions, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun onBattery(reading: Battery) {
        waiting?.let { updateWait(it.window.id); return }
        val engine = tracker ?: return
        if (engine.time() >= engine.run.finishLimit) return finish(false)
        val saving = engine.run.savingPower
        engine.updateBattery(reading)
        if (saving != engine.run.savingPower) {
            managePower(engine.run)
            foreground(engine.run)
        }
        update(engine)
    }

    private fun managePower(run: Running) {
        if (run.savingPower) SoundService.stop()
        if (!run.needsSensors) releaseLock()
        else if (lock?.isHeld != true) {
            lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "XP-Sleep:tracking")
                .apply { acquire(MAX_NIGHT + MINUTE) }
        }
    }

    private fun releaseLock() {
        if (lock?.isHeld == true) lock?.release()
        lock = null
    }

    private fun releaseSession() {
        timer?.cancel()
        timer = null
        resumeTimer.close()
        tracker?.close()
        tracker = null
        clearWait()
        releaseLock()
    }

    private fun interrupted(message: String) {
        live.value = Live(error = message)
        runCatching { post(RESULT_ID, notice(INFO, "Tracking interrupted", message).setContentIntent(openApp()).build()) }
    }

    private fun launchSafe(block: suspend () -> Unit) = scope.launch {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (failure: Exception) {
            android.util.Log.e("XP-Sleep", "Tracking stopped: ${failure.javaClass.simpleName}")
            releaseSession()
            val message = when {
                failure is StartRejected -> "Session didn’t start. ${failure.message}"
                store.state.value.active == null -> "Couldn’t start tracking. Check storage and permissions, then try again."
                else -> "Tracking interrupted. Check storage and permissions, then recover the session."
            }
            interrupted(message)
            stopSelf(lastStartId)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val start = intent == null || intent.action == START
        if (start && tracker == null && waiting == null && !live.value.starting) {
            live.value = Live(starting = true)
            try {
                foreground(null, trackingType)
            } catch (_: RuntimeException) {
                interrupted("Android blocked tracking. Open XP-Sleep and check permissions.")
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
        launchSafe {
            lastStartId = startId
            if (start) receiveStart(intent) else dispatch(requireNotNull(intent))
        }
        return START_STICKY
    }

    private fun dispatch(intent: Intent) {
        val current = tracker
        val id = intent.getStringExtra("id")
        when {
            current == null && waiting == null -> stopSelf(lastStartId)
            intent.action == BedtimeWatch.CHECK -> updateWait(id)
            intent.action == BedtimeWatch.CANCEL -> updateWait(id, cancel = true)
            current != null && id == current.run.id -> action(current, intent)
        }
    }

    private fun action(current: Tracker, intent: Intent) {
        if (current.time() >= current.run.finishLimit) return finish(intent.action == DISCARD)
        val value = intent.getStringExtra("value").orEmpty()
        when (intent.action) {
            ResumeTimer.CHECK -> {
                if (intent.getIntExtra("revision", -1) == current.run.pauseRevision) update(current)
                return
            }
            PAUSE -> {
                val minutes = if (value.isEmpty()) 0 else value.toIntOrNull() ?: return
                if (!current.pause(current.time(), minutes, intent.getIntExtra("revision", -1))) return
                resumeTimer.set(current.run)
                managePower(current.run)
            }
            MARK -> current.mark(EventType.NOTE, note = value)
            TAGS -> current.updateTags(value)
            AWAKE -> current.mark(EventType.WAKE)
            DELAY -> current.endSettling()
            STOP, DISCARD -> { finish(intent.action == DISCARD); return }
            else -> {
                val type = wakeEvents.firstOrNull { it.name == intent.action } ?: return
                val wake = json.decodeFromString<WakeMark>(value).checked(type)
                current.mark(type, wake = wake)
                val finishOnDismiss = intent.getBooleanExtra("stopOnDismiss", current.run.prefs.stopOnDismiss)
                if (type == EventType.DISMISS && finishOnDismiss) { finish(false); return }
            }
        }
        live.value = current.tick(current.time())
        foreground(current.run)
        if (intent.action == PAUSE) HomeWidget.refresh(this)
    }

    private fun receiveStart(intent: Intent?) {
        val request = intent?.getStringExtra("scheduled")?.let { json.decodeFromString<ScheduledStart>(it) }
        // Unbound automatic commands from earlier builds must never turn into manual sensor starts.
        if (intent?.getBooleanExtra("auto", false) == true || request is ScheduledStart.ScreenOff) {
            if (tracker == null && waiting == null) stopSelf(lastStartId)
            return
        }
        startTracking(intent, request)
    }

    private fun startTracking(intent: Intent?, scheduled: ScheduledStart?) {
        val countdown = intent?.getStringExtra("goal") != null || intent?.getStringExtra("nap") != null
        tracker?.let { engine ->
            if (countdown) live.value = engine.rejectCountdown()
            return
        }
        val data = reviewedState(intent)
        val resumed = data.active != null
        if (intent == null && !resumed) return stopSelf(lastStartId)
        if (scheduled != null && !readyForAutoStart(data.prefs, resumed, scheduled)) return
        clearWait()
        if (resumed && countdown) throw StartRejected("Review your unfinished session first. No new alarm was set.")
        val sensors = SessionSensors(this)
        try {
            val access = if (resumed) null else startNew(data.prefs, requireNotNull(intent), scheduled, sensors)
            startEngine(access, sensors)
        } finally {
            sensors.takeInput()?.close()
        }
    }

    private fun readyForAutoStart(prefs: Preferences, resumed: Boolean, request: ScheduledStart): Boolean {
        if (resumed || !AlarmClock.get(this).book.allows(request, prefs, now()) || !hasPower(prefs, request)) {
            if (waiting == null) stopSelf(lastStartId)
            return false
        }
        if (request !is ScheduledStart.Bedtime || request.plan.screenOffMin == 0) return true
        if (waiting == null) waitForScreen(request.plan)
        return false
    }

    private fun reviewedState(intent: Intent?) = store.open().also { data ->
        val version = intent?.getByteArrayExtra("review")
        if (version != null && !version.contentEquals(data.startVersion())) {
            throw StartRejected("Your session or tracking setup changed. Review it and try again.")
        }
    }

    private fun startEngine(newAccess: SensorAccess?, sensors: SessionSensors) {
        val resumed = newAccess == null
        val saved = requireNotNull(store.checkpoint())
        val clock = timebase().resume(saved.run.clock, SystemClock.elapsedRealtime(), saved.lastTime)
        val run = saved.run.copy(clock = clock)
        val at = clock.read()
        if (run.prefs.endRule.expires(run, at)) {
            complete(store.recover(saved.run, Recovery.LIMIT))
            return
        }
        if (!run.canResume(at)) {
            live.value = Live(error = "This session can be saved up to its last reading.")
            stopSelf(lastStartId)
            return
        }
        val access = newAccess ?: upgrade(run.prefs)
        val engine = Tracker(this, scope, saved.copy(run = run), access.microphone, sensors)
        tracker = engine
        engine.start(resumed, battery.current)
        engine.checkPause(engine.time())
        resumeTimer.set(engine.run)
        managePower(engine.run)
        val snapshot = engine.tick(engine.time())
        foreground(engine.run)
        notifications().cancel(BED_ID)
        if (!resumed && run.prefs.autoSound && !run.auto && !engine.run.savingPower && SoundService.current.value == null) {
            runCatching { SoundService.start(this, run.prefs) }
        }
        live.value = snapshot
        HomeWidget.refresh(this)
        runTimer(engine)
    }

    private fun waitForScreen(plan: BedtimeStart) {
        val watch = BedtimeWatch(this, scope, plan) { id, on, cancel -> launchSafe { updateWait(id, on, cancel) } }
        waiting = watch
        notifications().cancel(BED_ID)
        ServiceCompat.startForeground(this, TRACK_ID, watch.notification(), trackingType)
        updateWait(watch.window.id)
        HomeWidget.refresh(this)
    }

    private fun updateWait(id: String?, screenOn: Boolean = false, cancel: Boolean = false) {
        val watch = waiting?.takeIf { it.window.id == id } ?: return
        val result = if (cancel) BedtimeDecision.SKIP else watch.check(screenOn, charging())
        if (result == BedtimeDecision.WAIT) {
            live.value = Live(waiting = watch.window)
            return
        }
        clearWait()
        if (result == BedtimeDecision.START) {
            live.value = Live(starting = true)
            startTracking(Intent(START), watch.request)
        } else {
            live.value = Live()
            stopSelf(lastStartId)
        }
    }

    @Synchronized private fun clearWait() {
        waiting?.close()
        waiting = null
    }

    private fun runTimer(engine: Tracker) {
        timer = scope.launch {
            while (isActive) {
                val interval = if (engine.run.needsSensors) 1000L else 5000L
                val remaining = engine.run.pauseCheckElapsed?.minus(SystemClock.elapsedRealtime())
                delay(remaining?.coerceIn(1L, interval) ?: interval)
                launchSafe { update(engine) }.join()
            }
        }
    }

    private fun update(engine: Tracker) {
        if (tracker !== engine) return
        val at = engine.time()
        if (engine.shouldFinish(at)) return finish(false)
        val shift = engine.run.clockShift
        val changed = engine.checkPause(at)
        if (changed) {
            resumeTimer.set(engine.run)
            managePower(engine.run)
        }
        live.value = engine.tick(at)
        if (changed || shift != engine.run.clockShift) foreground(engine.run)
        if (changed) HomeWidget.refresh(this)
    }

    private fun hasPower(prefs: Preferences, request: ScheduledStart): Boolean {
        if (request is ScheduledStart.Smart || !prefs.chargeOnly || charging()) return true
        bedtimeNotification(this, "Auto-start skipped because the phone isn’t charging.")
        return false
    }

    private fun charging() = battery.current?.charging ?: getSystemService(BatteryManager::class.java).isCharging

    private fun startNew(
        prefs: Preferences, intent: Intent, scheduled: ScheduledStart?, sensors: SessionSensors,
    ): SensorAccess = try {
        val nap = intent.getStringExtra("nap")?.let { json.decodeFromString<NapSettings>(it).checked() }
        val goal = intent.getStringExtra("goal")?.let { json.decodeFromString<GoalAlarm>(it) }
        val chosen = prefs.forSession(nap != null, scheduled != null, scheduled is ScheduledStart.Smart)
        val access = upgrade(chosen)
        val start = now()
        val countdown = prefs.sessionCountdown(start, nap, goal, access, battery.current, sensors::checkSonar)
        val alarm = countdown?.alarm
        val run = Running(
            start, chosen, napMin = nap?.duration ?: 0, napAlarmId = alarm?.takeIf { nap != null }?.id,
            goalAlarmId = alarm?.takeIf { goal != null }?.id,
            powerNap = countdown?.waitForRest == true, auto = scheduled != null,
            fixedWithoutSensor = countdown?.fixedWithoutSensor == true,
            tags = intent.getStringArrayListExtra("tags").orEmpty(), clock = timebase(),
        )
        store.begin(run, alarm, prefs, nap, scheduled)
        access
    } catch (e: IllegalArgumentException) {
        throw StartRejected(e.message ?: "Check Alarms and try again.")
    }

    /** Android can refuse a microphone foreground service even after granting the runtime permission. */
    private fun upgrade(prefs: Preferences): SensorAccess {
        val access = sensorAccess(prefs)
        // A new start can reuse this service after a different session has finished.
        types = trackingType
        if (prefs.usesBluetooth && canConnect() && Build.VERSION.SDK_INT >= 29)
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val original = types
        if (access.microphone && Build.VERSION.SDK_INT >= 30) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        val media = access.microphone && (prefs.sonar || prefs.nudge) || prefs.lucidMin > 0
        if (media && Build.VERSION.SDK_INT >= 29) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        return try {
            if (types != trackingType) foreground(null)
            access
        } catch (_: SecurityException) {
            types = original
            foreground(null)
            access.copy(microphone = false)
        }
    }

    private fun foreground(run: Running?, serviceTypes: Int = types) {
        val label = when {
            run == null -> "Starting sleep tracking"
            run.finishesDuringPause -> "Paused · finishes in"
            run.savingPower -> "Saving battery · sensors off"
            run.resumeAt != null -> "Paused · resumes in"
            run.paused && run.prefs.timerOnly -> "Sleep timer paused"
            run.paused -> "Tracking paused"
            run.prefs.timerOnly -> "Sleep timer running"
            run.auto -> "Tracking with phone motion"
            run.napMin > 0 -> "Tracking a nap"
            else -> "Tracking sleep"
        }
        val note = notice(TRACK, label, "Open XP-Sleep for the live report.").setContentIntent(openApp())
            .setOngoing(true).setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (run != null) {
            fun command(action: String) = PendingIntent.getService(this, action.hashCode(), control(this, action, run), PI_FLAGS)
            val check = run.pauseCheckAt
            note.setWhen((check ?: run.start) + run.clockShift).setUsesChronometer(true)
                .setChronometerCountDown(check != null)
                .addAction(0, if (run.paused) "Resume" else "Pause", command(PAUSE))
                .addAction(0, "I’m awake", command(AWAKE)).addAction(0, "End & save", command(STOP))
        }
        ServiceCompat.startForeground(this, TRACK_ID, note.build(), serviceTypes)
    }

    private fun finish(discard: Boolean) {
        val engine = tracker ?: return
        complete(engine.finish(discard, engine.time()))
    }

    private fun complete(result: Session?) {
        releaseSession()
        SoundService.stop()
        if (result != null && store.state.value.prefs.screens.reportNotification) {
            post(RESULT_ID, notice(INFO, "Sleep report ready", "Review the timeline and rate your rest.")
                .setContentIntent(openApp("detail", result.night.id)).setAutoCancel(true).build())
        }
        live.value = Live(finishedId = result?.night?.id)
        store.prune(store.state.value.prefs.clipDays)
        stopSelf(lastStartId)
    }

    override fun onDestroy() {
        battery.close()
        runCatching { unregisterReceiver(phoneEvents) }
        scope.cancel()
        releaseSession()
        if (live.value.starting || live.value.waiting != null) live.value = Live()
        if (live.value.running != null) live.value = Live(error = "Tracking stopped. Your saved readings are available.")
        HomeWidget.refresh(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
