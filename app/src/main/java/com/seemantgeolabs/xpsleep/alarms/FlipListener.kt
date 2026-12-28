package com.seemantgeolabs.xpsleep.alarms

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import com.seemantgeolabs.xpsleep.core.FlipDetector
import com.seemantgeolabs.xpsleep.core.isRecentMotion
import java.io.Closeable

class FlipListener(context: Context, private val flip: () -> Unit) : SensorEventListener, Closeable {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val detector = FlipDetector()
    private val startedAt = SystemClock.elapsedRealtime()
    private var active = true

    init {
        manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            manager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val at = event.timestamp / 1_000_000L
        if (active && at >= startedAt && at.isRecentMotion(SystemClock.elapsedRealtime()) && detector.update(at, event.values[2])) flip()
    }
    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
    override fun close() {
        active = false
        manager.unregisterListener(this)
    }
}
