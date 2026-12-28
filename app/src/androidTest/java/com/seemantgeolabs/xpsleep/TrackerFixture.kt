package com.seemantgeolabs.xpsleep

import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.SensorSource
import com.seemantgeolabs.xpsleep.sensors.SensorWindow
import com.seemantgeolabs.xpsleep.sensors.SoundDetection
import com.seemantgeolabs.xpsleep.tracking.Tracker
import kotlinx.coroutines.CoroutineScope

/** Use controlled monotonic sensor timestamps with the real tracker and journal. */
abstract class TrackerFixture : TrackingFixture() {
    internal class Input(val prefs: Preferences, private val detection: SoundDetection) : SensorSource {
        private var elapsed = 0L
        override val window = SensorWindow { elapsed }
        var running = false
        override fun start() { running = true }
        override fun close() { running = false }

        fun emit(event: Event, pcm: ShortArray?) = detection(event, pcm, window.acousticRevision)

        fun movement(active: Boolean, count: Int = 600) {
            check(running)
            repeat(count) {
                val x = if (active && it % 2 == 1) 1.2 else 0.0
                elapsed += 100
                window.acceleration(x, 0.0, 9.8)
            }
        }

        fun flip() {
            check(running)
            for (i in 0..20) {
                elapsed += 50
                window.acceleration(0.0, 0.0, if (i < 10) 9.81 else -9.81)
            }
        }
    }

    internal lateinit var input: Input
        private set

    internal fun CoroutineScope.tracker(run: Running, mic: Boolean = false, alarm: Alarm? = null, rest: Int = 0): Tracker {
        store.begin(run, alarm)
        repeat(rest) {
            store.append(run, Sample(run.start + it * MINUTE, 60, Phase.QUIET, movement = 0))
        }
        val cp = requireNotNull(store.checkpoint())
        return Tracker(context, this, cp, mic) { prefs, _, emit ->
            Input(prefs, emit).also { input = it }
        }.also { it.start(false) }
    }
}
