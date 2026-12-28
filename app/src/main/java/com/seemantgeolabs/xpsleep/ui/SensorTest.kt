package com.seemantgeolabs.xpsleep.ui

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.SensorHub
import com.seemantgeolabs.xpsleep.sensors.Signals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class TestMode { IDLE, ALL, FREQUENCIES }

/** Lives only while the setup screen is visible. No event handler writes to the journal. */
private class Trial(private val context: Context, prefs: Preferences) {
    private val safe = prefs.copy(clips = false, nudge = false)
    var mode by mutableStateOf(TestMode.IDLE)
        private set
    var remaining by mutableIntStateOf(0)
        private set
    var signals by mutableStateOf(Signals())
        private set
    var frequency by mutableIntStateOf(0)
        private set
    var results by mutableStateOf<SensorTestResult?>(null)
        private set
    var error by mutableStateOf(false)
        private set
    val echoes = mutableStateListOf<EchoCheck>()
    private val windows = mutableListOf<Sample>()
    private var job: Job? = null

    fun start(scope: CoroutineScope, kind: TestMode) {
        if (job?.isActive == true) return
        results = null
        error = false
        windows.clear()
        echoes.clear()
        signals = Signals()
        remaining = if (kind == TestMode.ALL) 60 else 6
        frequency = sonarFrequencies.first()
        mode = kind
        job = scope.launch { run(kind) }
    }

    fun stop() {
        // A locked display may suspend composition before the next frame.
        job?.cancel()
        job = null
        summarize()
    }

    private fun summarize() {
        if (mode == TestMode.ALL) results = SensorTestResult(safe, windows)
        if (mode == TestMode.FREQUENCIES && echoes.size < sonarFrequencies.size) echoes.clear()
        mode = TestMode.IDLE
    }

    private suspend fun run(kind: TestMode) {
        try {
            if (kind == TestMode.ALL) measure(safe, 60) else compare()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = true
        }
        summarize()
    }

    private suspend fun compare() {
        for (hz in sonarFrequencies) {
            if (echoes.isNotEmpty()) delay(400)
            frequency = hz
            val counter = EchoCounter()
            val probe = Preferences(motion = false, light = false, sonar = true, carrierHz = hz)
            measure(probe, 6, counter)
            echoes += counter.result(hz)
        }
    }

    private suspend fun measure(p: Preferences, seconds: Int, counter: EchoCounter? = null) {
        SensorHub(context, p, echoCounter = counter) { _, _, _ -> }.use { hub ->
            hub.start()
            val started = SystemClock.elapsedRealtime()
            repeat(seconds * 2) { step ->
                remaining = seconds - step / 2
                signals = hub.window.signals()
                delay((started + (step + 1) * 500L - SystemClock.elapsedRealtime()).coerceAtLeast(1))
                if (step % 2 == 1 && counter == null) windows += hub.window.sample(now() - 1000, 1, rollingHrv = true)
            }
            signals = hub.window.signals()
        }
    }
}

@Composable
fun SensorTest(vm: SleepModel, p: Preferences) {
    val scope = rememberCoroutineScope()
    val trial = remember { Trial(vm.context, p) }
    LifecycleResumeEffect(trial) { onPauseOrDispose { trial.stop() } }
    if (trial.mode != TestMode.IDLE) {
        Primary("Stop test · ${trial.remaining} s", Icons.Rounded.Stop) { trial.stop() }
        Gap()
        if (trial.mode == TestMode.ALL) {
            Hint("Move once, then lie still in your usual position.")
            SensorReadings(trial.signals, p)
        } else {
            Text("Checking ${trial.frequency / 1000} kHz", style = face.titleMedium)
            Hint(trial.signals.echoStatus.ifBlank { trial.signals.micStatus })
        }
        return
    }
    if (p.requestedSignals().isEmpty()) {
        Hint("Choose a sensor below to test it.")
        return
    }
    Hint("Try your setup for one minute. No readings or clips are saved during the test.")
    Gap()
    Primary("Test sensors", Icons.Rounded.Sensors) { trial.start(scope, TestMode.ALL) }
    if (p.sonar) {
        Gap()
        Secondary("Compare frequencies", Icons.Rounded.Radar, Modifier.fillMaxWidth()) { trial.start(scope, TestMode.FREQUENCIES) }
        Gap(8)
        Hint("Plays 18, 19 and 20 kHz for 6 seconds each. Keep media volume low and stop if uncomfortable.")
    }
    if (trial.error) Banner("Couldn’t finish the test. Check permissions and try again.", warn = true)
    else trial.results?.let { TestSummary(it) }
    if (trial.echoes.isNotEmpty()) Comparison(vm, trial.echoes, p.carrierHz)
}

@Composable
private fun Comparison(vm: SleepModel, results: List<EchoCheck>, current: Int) {
    Section("Echo comparison")
    for (check in results) {
        val strength = check.meanSnr?.let { " · $it dB SNR" }.orEmpty()
        StatLine("${check.hz / 1000} kHz", if (check.frames > 0) "${check.percent}%$strength" else "Unavailable")
    }
    val best = results.bestFrequency(current)
    if (best == null) {
        Hint("No steady echo. Check microphone access, disconnect headphones and aim the speaker toward your torso. Try phone motion if the signal stays weak.", color = palette.tertiary)
        return
    }
    Hint("The percentage shows how often the phone picked up a clear signal. A strong signal alone can’t confirm breathing.")
    Gap()
    if (best == current) Hint("Your current frequency had the best reception.", color = palette.primary)
    else Secondary("Use ${best / 1000} kHz", Icons.Rounded.Check) { vm.settings { it.copy(carrierHz = best) } }
}

@Composable
private fun TestSummary(result: SensorTestResult) {
    if (result.checks == 0) {
        Gap()
        Hint("Test stopped before the first reading.")
        return
    }
    Section("Test results")
    Hint(if (result.hasActivity) "Received a signal for sleep estimates."
        else "No activity signal. Check phone motion, sonar or your heart rate sensor.",
        color = if (result.hasActivity) palette.primary else palette.tertiary)
    Gap()
    for (check in result.readings) {
        val span = if (check.low == check.high) "${check.low}" else "${check.low} to ${check.high}"
        val label = when {
            check.count == 0 -> "No reading"
            check.metric == SignalMetric.SNORE -> "Analysis active"
            else -> "$span${check.metric.unit}"
        }
        val detail = "${check.count} of ${result.checks} checks"
        ListRow(null, "${check.metric.label} · $label", detail)
    }
    TestAdvice(result)
}

@Composable
private fun TestAdvice(result: SensorTestResult) {
    val missing = result.missing
    if (result.readings.any { it.metric == SignalMetric.MOVE && it.high == 0 }) {
        Hint("The phone stayed still. Move on the mattress during the next test to check placement.")
    }
    if (SignalMetric.SONAR in missing) Hint("Compare frequencies and check your speaker position.")
    else if (SignalMetric.BREATH in missing) Hint("Breathing needs at least 30 seconds of repeating echoes.")
    if (SignalMetric.SOUND in missing) Hint("Check microphone access and close other recording apps.")
    if (SignalMetric.HEART in missing) Hint("Check Bluetooth and the sensor’s fit.")
    if (SignalMetric.VARIABILITY in missing || SignalMetric.OXYGEN in missing)
        Hint("Some Bluetooth sensors only send heart rate. HRV needs beat intervals. Oxygen needs a pulse oximeter.")
}
