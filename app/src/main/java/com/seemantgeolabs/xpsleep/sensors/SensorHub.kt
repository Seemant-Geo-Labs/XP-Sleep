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
    fun add(value: Int) { count++; sum += value; peak = max(peak, value) }
    fun take(activity: Boolean = false): Int? {
        if (count == 0) return null
        val average = sum.toDouble() / count
        val value = if (activity) min(100.0, average * 1.8 + peak * 0.5) else average
        count = 0
        sum = 0
        peak = 0
        return value.roundToInt()
    }
}

/** Small, thread-safe accumulator. Wall time dates observations; monotonic time expires live values. */
class SensorWindow(private val echoCounter: EchoCounter? = null) {
    private var gx = 0.0
    private var gy = 0.0
    private var gz = 0.0
    private var lastMotion = 0L
    private var lastEcho = 0L
    private var lastPulse = 0L
    private var missedContact = 0
    private var sensorBattery: Int? = null
    private var oximeterBattery: Int? = null
    private var lastOxygen = 0L
    private var lastDb = 0L
    private var motion = 0
    private var flip: FlipDetector? = null
    private var flipped = false
    private var echo: Echo? = null
    private var heart = 0
    private var oxygen = 0
    private var lux: Int? = null
    private var db = 0
    private val beats = BeatHistory()
    private var snore = 0
    private var checkedSnoring = false
    private val evidence = ActivityEvidence()
    private val motions = Values()
    private val echoes = Values()
    private val pulses = Values()
    private val oxygens = Values()
    private val breaths = Values()
    private val noise = Values()
    private val lights = Values()
    @Volatile var motionStatus = ""
    @Volatile var echoStatus = ""
    @Volatile var micStatus = ""
    @Volatile var btStatus = ""
    @Volatile var oxygenStatus = ""
    @Volatile var lightStatus = ""

    /** Reuse the motion stream. No extra listener stays registered while tracking is paused. */
    @Synchronized internal fun watchFlips() {
        flip = FlipDetector()
        flipped = false
    }

    @Synchronized internal fun takeFlip(): Boolean {
        if (!flipped) return false
        watchFlips()
        return true
    }

    @Synchronized fun acceleration(x: Double, y: Double, z: Double, elapsed: Long = SystemClock.elapsedRealtime()) {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
        if (flip?.update(elapsed, z.toFloat()) == true) flipped = true
        evidence.motion(elapsed)
        if (lastMotion == 0L || elapsed - lastMotion > 3000) {
            gx = x; gy = y; gz = z
        }
        val dx = x - gx; val dy = y - gy; val dz = z - gz
        gx += dx * 0.12; gy += dy * 0.12; gz += dz * 0.12
        val intensity = (sqrt(dx * dx + dy * dy + dz * dz) - 0.025).coerceAtLeast(0.0)
        motion = (intensity * 105).roundToInt().coerceIn(0, 100)
        motions.add(motion)
        lastMotion = elapsed
    }

    @Synchronized fun brightness(value: Float) {
        if (!value.isFinite() || value < 0f) return
        val reading = value.roundToInt().coerceIn(0, 1_000_000)
        lux = reading
        lights.add(reading)
    }

    @Synchronized fun echo(value: Echo) {
        echoCounter?.add(value)
        evidence.echo(value.movement != null)
        echo = value
        lastEcho = SystemClock.elapsedRealtime()
        value.movement?.let(echoes::add)
        value.breaths?.let(breaths::add)
        echoStatus = if (value.movement == null) "Weak echo · check placement and volume" else "Echo detected"
    }

    @Synchronized fun noise(value: Int, snoring: Boolean?) {
        noise.add(value)
        db = value
        lastDb = SystemClock.elapsedRealtime()
        if (snoring != null) checkedSnoring = true
        if (snoring == true) snore++
    }

    @Synchronized fun pulse(value: HeartReading) {
        val time = SystemClock.elapsedRealtime()
        value.bpm?.let {
            if (missedContact > 0) beats.interrupt()
            missedContact = 0
            evidence.pulse(time)
            heart = it
            lastPulse = time
            pulses.add(it)
        }
        value.oxygen?.let { oxygen = it; lastOxygen = time; oxygens.add(it) }
        beats.add(value, time)
    }

    /** One rejected packet breaks RR continuity. A second confirms loss of skin contact. */
    @Synchronized internal fun noContact() {
        evidence.pulseLost()
        missedContact = minOf(2, missedContact + 1)
        if (missedContact == 2) clearPulse()
    }

    @Synchronized internal fun invalidBeats() {
        evidence.pulseLost()
        beats.interrupt()
    }

    @Synchronized internal fun battery(role: BleRole, percent: Int?) {
        if (role == BleRole.OXYGEN) oximeterBattery = percent else sensorBattery = percent
    }

    private fun clearPulse() {
        lastPulse = 0L
        beats.interrupt()
    }

    /** Clear the live values from this link without losing readings already received in the interval. */
    @Synchronized internal fun lost(role: BleRole) {
        battery(role, null)
        if (role.acceptsHeart()) {
            missedContact = 0
            evidence.pulseLost()
            clearPulse()
        }
        if (role != BleRole.PULSE) lastOxygen = 0
    }

    @Synchronized fun signals(): Signals {
        val t = SystemClock.elapsedRealtime()
        fun fresh(at: Long, seconds: Int = 4) = at != 0L && t - at < seconds * 1000L
        val sonar = echo.takeIf { fresh(lastEcho) }
        return Signals(
            motion.takeIf { fresh(lastMotion) }, sonar?.movement, sonar?.snr, sonar?.breaths, db.takeIf { fresh(lastDb) },
            lux, heart.takeIf { fresh(lastPulse, 15) }, oxygen.takeIf { fresh(lastOxygen, 60) },
            beats.live(t), motionStatus, echoStatus, micStatus,
            if (missedContact == 2) "No skin contact · check the fit" else btStatus,
            lightStatus, oxygenStatus, sensorBattery, oximeterBattery,
        )
    }

    @Synchronized fun sample(at: Long, seconds: Int, rollingHrv: Boolean = false): Sample {
        val result = Sample(
            at, seconds, Phase.UNKNOWN,
            movement = motions.take(true), echo = echoes.take(true), db = noise.take(), lux = lights.take() ?: lux,
            bpm = pulses.take(), oxygen = oxygens.take(), rmssd = beats.take(rollingHrv),
            breaths = breaths.take(), snoreSec = snore.coerceAtMost(seconds), snoreMeasured = checkedSnoring,
            sparse = evidence.take(seconds),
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
    fun create(prefs: Preferences, time: () -> Long, detection: (Event, ShortArray?) -> Unit): SensorSource
}

internal class SensorHub(
    private val context: Context, private val prefs: Preferences,
    private val time: () -> Long = ::now,
    echoCounter: EchoCounter? = null,
    private val event: (Event, ShortArray?) -> Unit,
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
        if (prefs.usesMic) mic = Microphone(context, prefs, window, time, event).also { it.start() }
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> window.acceleration(e.values[0].toDouble(), e.values[1].toDouble(),
                e.values[2].toDouble(), e.timestamp / 1_000_000)
            Sensor.TYPE_LIGHT -> window.brightness(e.values[0])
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
