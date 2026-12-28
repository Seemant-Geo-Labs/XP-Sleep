package com.seemantgeolabs.xpsleep.sensors

import android.content.Context
import android.hardware.*
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.seemantgeolabs.xpsleep.core.*
import java.io.Closeable
import kotlin.math.*

data class Signals(
    val movement: Int? = null,
    val echo: Int? = null,
    val snr: Int? = null,
    val breaths: Int? = null,
    val db: Int? = null,
    val lux: Int? = null,
    val bpm: Int? = null,
    val oxygen: Int? = null,
    val rmssd: Int? = null,
    val motionStatus: String = "",
    val echoStatus: String = "",
    val micStatus: String = "",
    val btStatus: String = "",
    val lightStatus: String = "",
    val oxygenStatus: String = "",
    val sensorBattery: Int? = null,
    val oximeterBattery: Int? = null,
)

private class Values {
    private var count = 0
    private var sum = 0L
    private var peak = 0
    val present get() = count > 0
    fun add(value: Int) { count++; sum += value; peak = max(peak, value) }
    fun take(activity: Boolean = false): Int? {
        if (!present) return null
        val average = sum.toDouble() / count
        val value = if (activity) min(100.0, average * 1.8 + peak * 0.5) else average
        reset()
        return value.roundToInt()
    }
    fun reset() {
        count = 0
        sum = 0
        peak = 0
    }
}

private fun fresh(at: Long, now: Long, seconds: Int = 4) = at >= 0 && now - at in 0 until seconds * 1000L

/** Small, thread-safe accumulator. Wall time dates observations; monotonic time expires live values. */
class SensorWindow(
    private val echoCounter: EchoCounter? = null,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private var intervalStart = clock()
    private var gx = 0.0
    private var gy = 0.0
    private var gz = 0.0
    private var lastMotion = -1L
    private var lastEcho = -1L
    private var lastClearEcho = -1L
    private var lastPulse = -1L
    private var heartPacket = -1L
    private var missedContact = 0
    private var sensorBattery: Int? = null
    private var oximeterBattery: Int? = null
    private var lastOxygen = -1L
    private var lastLight = -1L
    private var lastDb = -1L
    private var motion = 0
    private var flip: FlipDetector? = null
    private var flippedAt: Long? = null
    private var echo: Echo? = null
    private var heart = 0
    private var oxygen: Int? = null
    private var lux: Int? = null
    private var db = 0
    private var beats = BeatHistory()
    private var snore = 0
    private var checkedSnoring = false
    private var evidence = ActivityEvidence()
    private val motions = Values()
    private val echoes = Values()
    private val pulses = Values()
    private val oxygens = Values()
    private val breaths = Values()
    private val noise = Values()
    private val lights = Values()
    /** The microphone worker also owns rolling filters and may already be processing a frame. */
    @Volatile internal var acousticRevision = AcousticRevision()
        private set
    @Volatile var motionStatus = ""
    var echoStatus = ""
        @Synchronized set(value) {
            field = value
            echo = null
            lastClearEcho = -1L
        }
    @Volatile var micStatus = ""
    @Volatile var btStatus = ""
    @Volatile var oxygenStatus = ""
    @Volatile var lightStatus = ""

    /** Reuse the motion stream. No extra listener stays registered while tracking is paused. */
    @Synchronized internal fun watchFlips() {
        flip = FlipDetector()
        flippedAt = null
    }

    @Synchronized internal fun takeFlip(): Boolean {
        val at = flippedAt ?: return false
        watchFlips()
        return at.isRecentMotion(clock())
    }

    @Synchronized fun acceleration(x: Double, y: Double, z: Double, elapsed: Long = clock()) {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
        if (elapsed < intervalStart || elapsed < lastMotion || !elapsed.isRecentMotion(clock())) return
        if (flip?.update(elapsed, z.toFloat()) == true) flippedAt = elapsed
        evidence.motion(elapsed)
        if (lastMotion < 0 || elapsed - lastMotion > 3000) {
            gx = x; gy = y; gz = z
        }
        val dx = x - gx; val dy = y - gy; val dz = z - gz
        gx += dx * 0.12; gy += dy * 0.12; gz += dz * 0.12
        val intensity = (sqrt(dx * dx + dy * dy + dz * dz) - 0.025).coerceAtLeast(0.0)
        motion = (intensity * 105).roundToInt().coerceIn(0, 100)
        motions.add(motion)
        lastMotion = elapsed
    }

    @Synchronized fun brightness(value: Float, elapsed: Long = clock()) {
        if (!value.isFinite() || value < 0f || elapsed !in maxOf(intervalStart, lastLight)..clock()) return
        val reading = value.roundToInt().coerceIn(0, 1_000_000)
        lastLight = elapsed
        lux = reading
        lights.add(reading)
    }

    @Synchronized internal fun echo(value: Echo, elapsed: Long = clock(), revision: AcousticRevision = acousticRevision) {
        if (revision !== acousticRevision || elapsed !in maxOf(intervalStart, lastEcho)..clock()) return
        echoCounter?.add(value)
        evidence.echo(value.movement != null)
        echo = value
        lastEcho = elapsed
        value.movement?.let { lastClearEcho = lastEcho; echoes.add(it) }
        value.breaths?.let(breaths::add)
    }

    /** A confirmed loss of signal clears the live level and leaves prior measurements in the interval. */
    @Synchronized internal fun noise(
        value: Int?, snoring: Boolean?, revision: AcousticRevision = acousticRevision, status: String = micStatus,
    ) {
        if (revision !== acousticRevision) return
        micStatus = status
        if (value == null) {
            lastDb = -1L
            return
        }
        noise.add(value)
        db = value
        lastDb = clock()
        if (snoring != null) checkedSnoring = true
        if (snoring == true) snore++
    }

    /** An interrupted microphone invalidates queued clips but keeps prior observations in the interval. */
    @Synchronized internal fun loseMicrophone(status: String, sonar: Boolean) {
        acousticRevision = AcousticRevision()
        noise(null, null, status = status)
        if (sonar) echoStatus = "Sonar stopped · microphone unavailable"
    }

    /** Use the time of the Bluetooth callback, even if the main thread delivered it later. */
    @Synchronized fun pulse(value: HeartReading, elapsed: Long = clock()) {
        if (elapsed !in intervalStart..clock()) return
        if (value.bpm != null && elapsed >= heartPacket) {
            heartPacket = elapsed
            if (missedContact > 0) beats.interrupt()
            missedContact = 0
            evidence.pulse(elapsed)
            heart = value.bpm
            lastPulse = elapsed
            pulses.add(value.bpm)
            beats.add(value, elapsed)
        }
        if (value.oxygen != null && elapsed >= lastOxygen) {
            oxygen = value.oxygen
            lastOxygen = elapsed
            oxygens.add(value.oxygen)
        }
    }

    /** One rejected packet breaks RR continuity. A second confirms loss of skin contact. */
    @Synchronized internal fun noContact(elapsed: Long = clock()) {
        if (elapsed !in maxOf(intervalStart, heartPacket)..clock()) return
        heartPacket = elapsed
        evidence.pulseLost()
        missedContact = minOf(2, missedContact + 1)
        if (missedContact == 2) clearPulse()
    }

    @Synchronized internal fun invalidBeats(elapsed: Long = clock()) {
        if (elapsed !in maxOf(intervalStart, heartPacket)..clock()) return
        heartPacket = elapsed
        evidence.pulseLost()
        beats.interrupt()
    }

    @Synchronized internal fun battery(role: BleRole, percent: Int?) {
        if (role == BleRole.OXYGEN) oximeterBattery = percent else sensorBattery = percent
    }

    private fun clearPulse() {
        lastPulse = -1L
        beats.interrupt()
    }

    /** Clear the live values from this link without losing readings already received in the interval. */
    @Synchronized internal fun lost(role: BleRole) {
        battery(role, null)
        if (role.acceptsHeart()) {
            missedContact = 0
            heartPacket = clock()
            evidence.pulseLost()
            clearPulse()
        }
        if (role != BleRole.PULSE) {
            lastOxygen = clock()
            oxygen = null
        }
    }

    @Synchronized fun signals(): Signals {
        val t = clock()
        val sonar = echo.takeIf { fresh(lastEcho, t) }
        val status = when {
            sonar == null -> echoStatus
            sonar.movement == null -> "Weak echo · check placement and volume"
            else -> "Echo detected"
        }
        return Signals(
            motion.takeIf { fresh(lastMotion, t) }, sonar?.movement, sonar?.snr, sonar?.breaths, db.takeIf { fresh(lastDb, t) },
            lux, heart.takeIf { fresh(lastPulse, t, 15) }, oxygen.takeIf { fresh(lastOxygen, t, 60) },
            beats.live(t), motionStatus, status, micStatus,
            if (missedContact == 2) "No skin contact · check the fit" else btStatus,
            lightStatus, oxygenStatus, sensorBattery, oximeterBattery,
        )
    }

    /** Keep earlier observations in the journal, but exclude an expired channel from activity decisions. */
    private fun partialSignals(seconds: Int): Set<SignalMetric> = buildSet {
        addAll(evidence.take(seconds))
        val now = clock()
        if (motions.present && !fresh(lastMotion, now)) add(SignalMetric.MOVE)
        if (echoes.present && !fresh(lastClearEcho, now)) add(SignalMetric.SONAR)
        if (pulses.present && !fresh(lastPulse, now, 15)) add(SignalMetric.HEART)
    }

    /** Keep the connections open. No observation or gesture can carry over the interruption. */
    @Synchronized internal fun discardInterval() {
        acousticRevision = AcousticRevision()
        intervalStart = clock()
        for (values in listOf(motions, echoes, pulses, oxygens, breaths, noise, lights)) values.reset()
        beats = BeatHistory()
        evidence = ActivityEvidence()
        lastMotion = -1L
        lastEcho = -1L
        lastClearEcho = -1L
        lastPulse = -1L
        lastOxygen = -1L
        lastDb = -1L
        missedContact = 0
        lux = null
        snore = 0
        checkedSnoring = false
        if (flip != null) watchFlips()
    }

    @Synchronized fun sample(at: Long, seconds: Int, rollingHrv: Boolean = false): Sample {
        intervalStart = clock()
        val partial = partialSignals(seconds)
        val result = Sample(
            at, seconds, Phase.UNKNOWN,
            movement = motions.take(true), echo = echoes.take(true), db = noise.take(), lux = lights.take() ?: lux,
            bpm = pulses.take(), oxygen = oxygens.take(), rmssd = beats.take(rollingHrv),
            breaths = breaths.take(), snoreSec = snore.coerceAtMost(seconds), snoreMeasured = checkedSnoring,
            sparse = partial,
        )
        snore = 0
        checkedSnoring = false
        return result
    }
}

internal interface SensorSource : Closeable {
    val window: SensorWindow
    fun start()
}

internal fun interface SensorFactory {
    fun create(prefs: Preferences, time: () -> Long, detection: SoundDetection): SensorSource
}

internal class SensorHub(
    private val context: Context, private val prefs: Preferences,
    private val time: () -> Long = ::now,
    echoCounter: EchoCounter? = null,
    private val session: SessionSensors? = null,
    private val event: SoundDetection,
) : SensorEventListener, SensorSource {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val thread = HandlerThread("XP sensors")
    private var mic: Microphone? = null
    private val links = mutableListOf<BleLink>()
    override val window = SensorWindow(echoCounter)

    override fun start() {
        thread.start()
        val handler = Handler(thread.looper)
        if (prefs.motion) {
            val sensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            window.motionStatus = if (sensor != null && manager.registerListener(this, sensor, 50_000, handler))
                "Motion sensor on" else "No accelerometer available"
        }
        if (prefs.light) {
            val sensor = manager.getDefaultSensor(Sensor.TYPE_LIGHT)
            window.lightStatus = if (sensor != null && manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler))
                "Light sensor on" else "Light sensor unavailable"
        }
        for (input in prefs.bleInputs()) {
            links += BleLink(context, input, window).also { it.start() }
        }
        if (prefs.usesMic) mic = Microphone(context, prefs, window, time, event).also { it.start(session) }
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> window.acceleration(e.values[0].toDouble(), e.values[1].toDouble(),
                e.values[2].toDouble(), e.timestamp / 1_000_000)
            Sensor.TYPE_LIGHT -> window.brightness(e.values[0], e.timestamp / 1_000_000)
        }
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun close() {
        manager.unregisterListener(this)
        thread.quitSafely()
        links.forEach(BleLink::close)
        links.clear()
        mic?.close()
    }
}
