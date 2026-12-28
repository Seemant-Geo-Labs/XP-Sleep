package com.seemantgeolabs.xpsleep.tracking

import android.content.Context
import android.os.storage.StorageManager
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.audio.SoundService
import com.seemantgeolabs.xpsleep.audio.playCue
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Checkpoint
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.platform.read
import com.seemantgeolabs.xpsleep.sensors.SensorFactory
import com.seemantgeolabs.xpsleep.sensors.SensorSource
import com.seemantgeolabs.xpsleep.sensors.SessionSensors
import com.seemantgeolabs.xpsleep.sensors.Signals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.Closeable

data class Live(
    val running: Running? = null,
    val signals: Signals = Signals(),
    val recent: List<Sample> = emptyList(),
    val markers: List<Event> = emptyList(),
    val clipCount: Int = 0,
    val error: String? = null,
    val finishedId: String? = null,
    val starting: Boolean = false,
    val battery: Battery? = null,
    val waiting: BedtimeWindow? = null,
)

/** Accessed on the tracking service's serial IO dispatcher. */
internal class Tracker(
    private val context: Context,
    private val scope: CoroutineScope,
    checkpoint: Checkpoint,
    private val allowMic: Boolean,
    private val factory: SensorFactory = SessionSensors(context),
) : Closeable {
    private val store = SleepStore.get(context)
    private val alarms = AlarmClock.get(context)
    private val samples = checkpoint.samples.toMutableList()
    private val events = checkpoint.events.toMutableList()
    private var cursor = checkpoint.lastTime
    private val markers = AwakeMarkers(checkpoint.run.prefs, events)
    private var lastUnlock = events.asSequence().filter { it.type == EventType.UNLOCK }.maxOfOrNull { it.at }
    private var cueJob: Job? = null
    private var hub: SensorSource? = null
    private var clipCount = events.count { it.clip != null }
    private var error: String? = null
    private var battery: Battery? = null
    var run = checkpoint.run
        private set
    private val clock = requireNotNull(run.clock)

    fun time() = clock.read()

    fun rejectCountdown(): Live {
        error = "Tracking already started. No new alarm was set."
        return tick(time())
    }

    private fun checkClock(at: Long) {
        // Read both clocks together. The timestamp of a delayed sensor update can be much older.
        val shift = run.clockChange(time(), now()) ?: return
        val delta = shift - run.clockShift
        run = run.copy(clockShift = shift)
        val direction = if (delta < 0) "back" else "forward"
        val seconds = kotlin.math.abs(delta) / 1000
        mark(EventType.CLOCK, at, "Moved $direction $seconds s. The timeline uses the original clock.")
    }

    fun start(resuming: Boolean, reading: Battery? = null) {
        battery = reading
        if (resuming) {
            val at = time().coerceAtLeast(cursor)
            if (run.needsSensors && at - cursor > 5000) mark(EventType.GAP, at)
            store.append(run)
            cursor = at
        } else add(Event(run.start, EventType.START, battery = battery))
        updateBattery(reading, starting = true)
        connect()
    }

    fun updateBattery(reading: Battery?, starting: Boolean = false) {
        battery = reading
        val save = run.conserve(reading)
        if (save == run.savingPower) return
        val at = time().coerceAtLeast(cursor)
        if (save) {
            if (!starting) flush(at, force = true)
            disconnect()
        } else if (!run.paused) cursor = at
        run = run.copy(savingPower = save)
        val reason = if (save) "Low battery. Power saving started." else "Power saving ended."
        add(Event(at, EventType.POWER, reason, battery = battery))
        if (!save && !starting) connect()
    }

    private fun connect() {
        if (!run.needsSensors) return
        val safe = if (allowMic) run.prefs else run.prefs.copy(noise = false, clips = false, nudge = false, sonar = false)
        val sensors = factory.create(safe, ::time) { event, audio, revision ->
            scope.launch {
                try {
                    // A pause, gap or settling reset may have occurred while this callback was queued.
                    if (safe.noise && revision === hub?.window?.acousticRevision) {
                        sound(event, audio?.takeIf { safe.clips })
                    }
                } catch (_: Exception) {
                    error = "Couldn’t save a sound. Check free space."
                }
            }.invokeOnCompletion {
                // Cancellation can prevent the coroutine body from starting.
                audio?.fill(0)
            }
        }
        hub = sensors
        if (run.detectFlip) sensors.window.watchFlips()
        sensors.start()
        if (run.prefs.usesMic && !allowMic) sensors.window.micStatus = "Microphone off for this session"
    }

    private fun disconnect() {
        if (hub != null) alarms.cancelEarly()
        cueJob?.cancel()
        cueJob = null
        val sensors = hub
        hub = null
        sensors?.close()
    }

    private fun sound(event: Event, audio: ShortArray?) {
        if (cursor < run.delayUntil || event.at !in run.delayUntil until run.finishLimit || events.size >= MAX_EVENTS - 50) return
        // A clip includes audio after detection. Keep only the earlier marker if it arrived too late.
        if (time() >= run.finishLimit) return add(event.copy(clip = null))
        val clip = audio?.takeIf { it.isNotEmpty() && clipCount < MAX_CLIPS && spaceForClip() }
        if (clip == null) add(event.copy(clip = null)) else saveClip(event, clip)
        if (event.type == EventType.SNORE) {
            val at = time()
            // A clip can finish several seconds after detection. Never play a queued cue after a stall.
            if (at < run.finishLimit && at - cursor <= MINUTE && at - event.at in 0 until 15_000L) {
                run.snoreCue(event.at, events)?.let { cue(it, EventType.NUDGE, at) }
            }
        }
    }

    /** A failed checkpoint must not leave an unreferenced recording in private storage. */
    private fun saveClip(event: Event, audio: ShortArray) {
        val id = newId()
        val file = store.clip(id)
        var committed = false
        try {
            Wav.save(file, audio)
            add(event.copy(clip = id))
            committed = true
            clipCount++
        } finally { if (!committed) file.delete() }
    }

    private fun cue(settings: Cue, type: EventType, at: Long) {
        if (cueJob?.isActive == true || alarms.book.ringing.isNotEmpty() || events.size >= MAX_EVENTS - 1) return
        mark(type, at, "Requested ${settings.mode.label.lowercase()} · ${settings.pulses}×")
        cueJob = scope.launch {
            if (time() < run.finishLimit && !playCue(context, settings)) {
                error = "Cue unavailable. Check media volume and vibration."
            }
        }
    }

    private fun spaceForClip(): Boolean {
        val storage = context.getSystemService(StorageManager::class.java)
        val available = runCatching { storage.getAllocatableBytes(storage.getUuidForPath(context.filesDir)) }
            .getOrDefault(0)
        if (available < 32_000_000) error = "Low storage. New audio clips won’t be saved."
        return available >= 32_000_000
    }

    private fun add(event: Event) {
        if (events.size >= MAX_EVENTS || event.at < run.start) return
        store.append(run, events = listOf(event))
        events += event
    }

    fun mark(type: EventType, at: Long = time(), note: String = "", wake: WakeMark? = null) {
        if (at !in run.start..run.finishLimit || events.size >= MAX_EVENTS) return
        if (wake != null && events.any { it.type == type && it.wake?.occurrence == wake.occurrence }) return
        if (type == EventType.UNLOCK) {
            if (!run.prefs.detectUnlock || run.paused) return
            lastUnlock = maxOf(at, lastUnlock ?: at)
        }
        markers.record(type, at) { closeInterval(at) }
        add(Event(at, type, note.limitedTo(1000), wake = wake))
    }

    fun pause(at: Long, minutes: Int = 0, revision: Int = run.pauseRevision, flipped: Boolean = false): Boolean {
        if (at < cursor) return false
        val next = run.changePause(at, minutes, revision) ?: return false
        val transition = run.pauseEnd(at)
        val details = when {
            flipped -> "Phone flipped · $minutes min pause"
            minutes > 0 -> "Timed pause · $minutes min"
            run.resumeDue(at) -> "Timed pause ended"
            else -> ""
        }
        flush(at, force = true)
        val type = if (next.paused) EventType.PAUSE else EventType.RESUME
        val changes = buildList {
            if (events.size < MAX_EVENTS) add(Event(transition, type, details))
            if (at - transition > 5000 && next.needsSensors && events.size + size < MAX_EVENTS) {
                add(Event(at, EventType.GAP, "Tracking resumed late"))
            }
        }
        store.append(next, events = changes)
        events += changes
        run = next
        cursor = at
        if (run.paused) disconnect() else connect()
        return true
    }

    fun checkPause(at: Long): Boolean {
        if (run.resumeDue(at)) return pause(at)
        if (at - cursor > MINUTE || hub?.window?.takeFlip() != true) return false
        // A flip used to snooze an alarm must not pause sleep tracking as well.
        val book = alarms.book
        if (book.ringing.isNotEmpty() || book.wakeDue(now()) || book.alarms.any { it.kind == AlarmKind.SNOOZE }) return false
        if (events.any { it.type in wakeEvents && at - it.at in 0..5000 }) return false
        return pause(at, FLIP_PAUSE_MIN, flipped = true)
    }

    fun updateTags(text: String) {
        run = run.copy(tags = parseTags(text))
        store.append(run)
    }

    fun endSettling(at: Long = time()) {
        if (at !in cursor until run.delayUntil) return
        run = run.copy(delayUntil = at)
        if (at == cursor) hub?.window?.discardInterval() else closeInterval(at)
        store.append(run)
    }

    private fun closeInterval(at: Long) {
        if (!run.needsSensors || at <= cursor) return
        if (at - cursor < 1000) hub?.window?.discardInterval() else flush(at, force = true)
        cursor = at
    }

    private fun gap(at: Long, from: Long) {
        hub?.window?.discardInterval()
        if (at - from > 5000) mark(EventType.GAP, at)
        cursor = at
    }

    private fun flush(observedAt: Long, force: Boolean = false) {
        // A delayed tick still ends the journal on time. The sensor buffer covers the full delay.
        val at = minOf(observedAt, run.finishLimit)
        val closing = force || at == run.finishLimit
        if (closing) for (interval in run.pendingPause(at, samples, events)) {
            store.append(run, interval)
            samples += interval
        }
        if (!run.needsSensors || at <= cursor) return
        if (observedAt - cursor > MINUTE) return gap(at, cursor)
        val boundary = if (cursor < run.delayUntil) run.delayUntil else markers.endAt(cursor)
        if (boundary != null && boundary <= at) {
            if (!finishBoundary(at, boundary, observedAt)) return
        } else {
            val seconds = ((at - cursor) / 1000).toInt()
            if (seconds < 1 || (!closing && seconds < 30)) return
            save(seconds, mixed = observedAt - at >= 1000)
            cursor += seconds * 1000
        }
        if (!closing) smartActions(at)
    }

    /** Return true only if the readings ended with the marker or settling period. */
    private fun finishBoundary(at: Long, boundary: Long, observedAt: Long): Boolean {
        val seconds = ((boundary - cursor) / 1000).toInt()
        if (seconds == 0 || observedAt - boundary >= 1000) {
            // We know the marker or settling time. Readings from either side cannot be separated.
            if (seconds > 0) save(seconds, mixed = true)
            gap(at, boundary)
            return false
        }
        // The first motion reading after settling needs its own gravity baseline.
        if (cursor < run.delayUntil) hub?.window?.discardInterval()
        save(seconds)
        cursor = boundary
        return true
    }

    private fun save(seconds: Int, mixed: Boolean = false) {
        val data = if (cursor < run.delayUntil) Sample(cursor, seconds, Phase.PAUSED) else {
            val raw = if (mixed) null else hub?.window?.sample(cursor, seconds)
            Analysis.classify(raw ?: Sample(cursor, seconds, Phase.UNKNOWN), samples, run.prefs, markers.at(cursor))
        }
        store.append(run, data)
        samples += data
    }

    private fun smartActions(at: Long) {
        if (run.paused || at < run.delayUntil) return
        SoundService.checkRest(at, samples)
        val planned = alarms.book.planned?.takeIf { run.canEvaluate(it.alarm) }
        if (planned != null && Analysis.smartWake(planned.copy(at = planned.at - run.clockShift), at, samples, run.prefs.goalMin)) {
            alarms.fire(planned.alarm.id, planned.at, smart = true)
        }
        if (run.powerNap && !run.powerAdjusted) adjustNap(at)
        run.dreamCue(at, samples, events)?.let { cue(it, EventType.DREAM, at) }
    }

    private fun adjustNap(at: Long) {
        val alarm = alarms.book.alarms.find { it.id == run.napAlarmId } ?: return
        val deadline = run.napAdjustment(samples, alarm.shiftTimer(-run.clockShift), at) ?: return
        if (alarms.advanceNap(alarm, deadline + run.clockShift)) {
            run = run.copy(powerAdjusted = true)
            store.append(run)
        }
    }

    fun shouldFinish(at: Long): Boolean {
        if (!run.canResume(at) || samples.size >= MAX_SAMPLES - 1) return true
        if (alarms.book.ringing.isNotEmpty() || alarms.book.alarms.any { it.kind == AlarmKind.SNOOZE }) return false
        return run.prefs.endRule.awake(run, at, samples, lastUnlock)
    }

    fun tick(at: Long): Live {
        checkClock(at)
        flush(at)
        return Live(run, hub?.window?.signals() ?: Signals(), samples.takeLast(180), events.takeLast(10), clipCount,
            error, battery = battery)
    }

    fun finish(discard: Boolean, requested: Long): Session? {
        val at = run.stopAt(requested, cursor)
        if (!discard) {
            if (at == requested) checkClock(at)
            if (samples.size < MAX_SAMPLES) flush(maxOf(at, requested), force = true)
            run.closingEvents(at, events, battery).forEach(::add)
        }
        disconnect()
        val session = if (discard) null else Analysis.finish(run, at, samples, events)
        store.end(run.id, session)
        run.napAlarmId?.let { alarms.finishNap(it, discard) }
        return session
    }

    override fun close() = disconnect()
}
