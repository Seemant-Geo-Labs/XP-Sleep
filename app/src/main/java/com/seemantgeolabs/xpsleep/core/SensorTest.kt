package com.seemantgeolabs.xpsleep.core

import kotlin.math.roundToInt

/** Each value counts one test window with a fresh observation, including zero. */
data class SignalCheck(val metric: SignalMetric, val count: Int, val low: Int?, val high: Int?)

class SensorTestResult(prefs: Preferences, windows: List<Sample>) {
    val checks = windows.size
    val readings = prefs.requestedSignals().map { metric ->
        val values = windows.mapNotNull { metric.read(it)?.toInt() }
        SignalCheck(metric, values.size, values.minOrNull(), values.maxOrNull())
    }
    val hasActivity = readings.any { (metric) ->
        metric in activityMetrics && windows.any { metric !in it.sparse && metric.read(it) != null }
    }
    val missing = readings.filter { it.count == 0 }.map { it.metric }
}

val sonarFrequencies = listOf(18_000, 19_000, 20_000)

/** Quality of the received carrier, independent of whether the person moved or breathed. */
data class EchoCheck(val hz: Int, val frames: Int, val accepted: Int, val meanSnr: Int?) {
    val percent = if (frames == 0) 0 else (100.0 * accepted / frames).roundToInt()
    val stable = frames >= 4 * Sonar.FPS && accepted * 5 >= frames * 4
}

class EchoCounter {
    private var frames = 0
    private var accepted = 0
    private var sum = 0L

    @Synchronized fun add(echo: Echo) {
        frames++
        if (echo.movement != null) {
            accepted++
            sum += echo.snr
        }
    }

    @Synchronized fun result(hz: Int) = EchoCheck(
        hz, frames, accepted, if (accepted == 0) null else (sum.toDouble() / accepted).roundToInt()
    )
}

/** Prefer continuous reception, then signal strength and finally the current setting. */
fun List<EchoCheck>.bestFrequency(current: Int): Int? = filter { it.stable }.maxWithOrNull(
    compareBy<EchoCheck> { it.accepted.toDouble() / it.frames }.thenBy { it.meanSnr }.thenBy { it.hz == current }
)?.hz
