package com.seemantgeolabs.xpsleep.alarms

import android.content.Intent
import android.hardware.*
import android.os.*
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.timebase
import com.seemantgeolabs.xpsleep.ui.*
import kotlinx.coroutines.delay
import kotlin.math.sqrt
import kotlin.random.Random

class AlarmActivity : ComponentActivity() {
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        val occurrence = intent.getStringExtra(AlarmClock.RETRY) ?: return
        intent.removeExtra(AlarmClock.RETRY)
        AlarmClock.get(this).resumeRinging(occurrence)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val clock = AlarmClock.get(this)
        val ring = clock.book.ringing.firstOrNull()
        val due = ring?.deadlineAt(timebase())
        val alarm = due?.alarm
        val volume = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if (volume && alarm?.options?.volumeKeys == true && alarm.snoozeLimit(now(), due.at) > 0 && clock.exact) {
            if (event.repeatCount == 0) AlarmService.respond(this, ring, true)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val clock = AlarmClock.get(this)
        setContent {
            val book by clock.state.collectAsStateWithLifecycle()
            val ring = book.ringing.firstOrNull()
            if (ring == null) LaunchedEffect(Unit) { finishAndRemoveTask() }
            else key(ring.occurrence) {
                SleepTheme(Preferences(use24h = book.use24h, privacyScreen = book.privacyScreen)) {
                    val current = remember(book.timebase) { timebase() }
                    RingScreen(ring, current, clock.exact, book) { minutes ->
                        AlarmService.respond(this, ring, minutes != null, minutes)
                    }
                }
            }
        }
    }
}

@Composable
private fun RingScreen(ring: Ring, current: Timebase, exact: Boolean, book: ClockState, respond: (Int?) -> Unit) {
    val due = remember(ring, current) { ring.deadlineAt(current) }
    val alarm = due.alarm
    val activity = requireNotNull(LocalActivity.current)
    val elapsed = tick(monotonic = true)
    val t = current.at(elapsed)
    val age = (elapsed - ring.startElapsed(current)).coerceAtLeast(0)
    val sunrise = if (alarm.sunrise) (age / 60_000f).coerceIn(0f, 1f) else 0f
    SideEffect {
        val window = activity.window
        window.attributes = window.attributes.apply { screenBrightness = if (!alarm.sunrise) -1f else 0.1f + sunrise * 0.9f }
    }
    val background = androidx.compose.ui.graphics.lerp(palette.surface, Color(0xFF683A25), sunrise)
    Surface(Modifier.fillMaxSize(), color = background, contentColor = palette.onSurface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
            RingHeading(ring, due, book, t, age)
            if (book.snoozeFailed) Hint("Couldn’t set a snooze. This alarm is still ringing.", color = palette.error)
            Gap(6)
            RingActions(alarm, if (exact) alarm.snoozeLimit(t, due.at) else 0, respond) {
                TaskSound(ring, current, elapsed, age)
            }
        }
    }
}

@Composable
private fun RingHeading(ring: Ring, due: Due, book: ClockState, t: Long, age: Long) {
    val alarm = due.alarm
    Icon(Icons.Rounded.WbSunny, null, Modifier.size(42.dp), tint = palette.tertiary)
    Text(liveClock(t), style = face.displayMedium, textAlign = TextAlign.Center)
    Text(if (book.privacyScreen) "XP-Sleep alarm" else alarm.label, style = face.headlineMedium, textAlign = TextAlign.Center)
    val timing = when {
        book.privacyScreen -> if (ring.smart) AlarmService.SMART_NOTICE else null
        ring.smart -> "Smart wake-up · scheduled for ${scheduledTime(due.at)}"
        ring.started - ring.due.at >= MINUTE -> "Scheduled for ${wakeTime(due.at)}"
        else -> null
    }
    if (timing != null) Text(timing, textAlign = TextAlign.Center)
    val waiting = book.ringing.size - 1
    if (waiting > 0) {
        Text("${quantity(waiting, "more alarm")} waiting", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = face.titleMedium, color = palette.tertiary, textAlign = TextAlign.Center)
    }
    val untilSound = alarm.delaySound - age
    if (untilSound > 0) Hint("Sound starts in ${exactSecondsText(((untilSound + 999) / 1000).toInt())}")
}

@Composable
private fun RingActions(alarm: Alarm, limit: Int, respond: (Int?) -> Unit, sound: @Composable () -> Unit) {
    val tasks = alarm.tasks
    var step by rememberSaveable { mutableIntStateOf(0) }
    val passed = step >= tasks.size
    var emergency by rememberSaveable { mutableStateOf(false) }
    if (passed) DismissButton(alarm.options.hold) { respond(null) } else {
        sound()
        val index = step
        if (tasks.size > 1) Hint("Task ${index + 1} of ${tasks.size} · ${tasks[index].label}")
        key(index) {
            DismissTask(alarm, tasks[index]) { if (step == index) step++ }
        }
    }
    SnoozeControls(alarm, limit, respond)
    if (!passed || alarm.options.hold) {
        val test = alarm.kind == AlarmKind.TEST
        TextButton({ if (test) respond(null) else emergency = true }) { Text(if (test) "End test" else "Emergency stop") }
    }
    if (emergency) EmergencyDialog({ emergency = false }) { respond(null) }
}

@Composable
private fun TaskSound(ring: Ring, clock: Timebase, elapsed: Long, age: Long) {
    val alarm = ring.due.alarm
    if (!alarm.options.lowerDuringTask) return
    val volume by AlarmService.taskVolume.collectAsStateWithLifecycle()
    val lowered = volume?.takeIf { it.occurrence == ring.occurrence }
    val remaining = lowered?.remaining(ring, elapsed) ?: 0L
    if (remaining > 0L) {
        Hint("Sound lower for ${secondsText(((remaining + 999) / 1000).toInt())}")
    } else if (lowered == null && alarm.lowerDuration(age) >= 1000L) {
        Secondary("Lower sound", Icons.AutoMirrored.Rounded.VolumeDown) { AlarmService.lowerSound(ring, clock) }
    }
}

@Composable
private fun DismissButton(hold: Boolean, stop: () -> Unit) {
    if (!hold) {
        Primary("Dismiss alarm", Icons.Rounded.AlarmOff, onClick = stop)
        return
    }
    var explain by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = palette.primary) {
        Text("Hold to dismiss", textAlign = TextAlign.Center, style = face.labelLarge,
            modifier = Modifier.combinedClickable(role = Role.Button, onLongClickLabel = "Dismiss alarm",
                onLongClick = stop, onClick = { explain = true }).padding(20.dp))
    }
    if (explain) Hint("Keep your finger on the button until the alarm stops.")
}

@Composable
private fun SnoozeControls(alarm: Alarm, limit: Int, respond: (Int?) -> Unit) {
    if (limit < 1) return
    var choice by rememberSaveable(alarm.id) { mutableIntStateOf(alarm.snoozeLength) }
    val selected = choice.coerceIn(1, limit)
    Secondary("Snooze $selected min", Icons.Rounded.Snooze, Modifier.fillMaxWidth()) { respond(selected) }
    val count = alarm.snoozes - alarm.count
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val adjust = alarm.options.snooze.editable
        if (adjust) PaddedIcon(Icons.Rounded.Remove, "Shorten snooze", selected > 1) { choice = selected - 1 }
        Text(if (count == 1) "1 snooze left" else "$count snoozes left", style = face.bodyMedium)
        if (adjust) PaddedIcon(Icons.Rounded.Add, "Extend snooze", selected < limit) { choice = selected + 1 }
    }
    if (alarm.options.flip) Hint("Turn the phone over to snooze for ${minOf(limit, alarm.snoozeLength)} min.")
    if (alarm.options.volumeKeys) Hint("Either volume key snoozes for ${minOf(limit, alarm.snoozeLength)} min.")
}

@Composable
private fun EmergencyDialog(cancel: () -> Unit, stop: () -> Unit) {
    var countdown by remember { mutableIntStateOf(5) }
    LaunchedEffect(Unit) { while (countdown > 0) { delay(1000); countdown-- } }
    AlertDialog(onDismissRequest = cancel, title = { Text("Stop this alarm?") },
        text = { Text("Use this if the dismissal task is unavailable or unsafe.") },
        confirmButton = { TextButton(stop, enabled = countdown == 0) {
            Text(if (countdown > 0) "Stop in $countdown" else "Stop now")
        } }, dismissButton = { TextButton(cancel) { Text("Cancel") } })
}

@Composable
private fun DismissTask(alarm: Alarm, task: Challenge, passed: () -> Unit) {
    val difficulty = alarm.options.difficulty
    val challenge = rememberSaveable(alarm.id, task) {
        if (task == Challenge.RANDOM) listOf(Challenge.MATH, Challenge.MEMORY, Challenge.TYPE, Challenge.ORDER).random()
        else task
    }
    when (challenge) {
        Challenge.MATH -> {
            val limit = listOf(10, 80, 400)[difficulty - 1]
            val a = rememberSaveable { Random.nextInt(2, limit) }
            val b = rememberSaveable { Random.nextInt(2, limit) }
            var answer by rememberSaveable { mutableStateOf("") }
            Text("$a + $b = ?", style = face.headlineMedium)
            OutlinedTextField(answer, {
                answer = it.filter(Char::isDigit).take(3)
                if (answer.toIntOrNull() == a + b) passed()
            }, label = { Text("Your answer") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
        Challenge.MEMORY -> MemoryTask(2 + difficulty, passed)
        Challenge.SHAKE -> ShakeTask(4 * difficulty, passed)
        Challenge.TYPE -> TypeTask(difficulty, passed)
        Challenge.ORDER -> OrderTask(difficulty, passed)
        Challenge.NFC, Challenge.QR, Challenge.BARCODE -> {
            var wrong by remember { mutableStateOf(false) }
            ScanTask(challenge) { if (alarm.token == it) passed() else wrong = true }
            if (wrong) Text("No match. Try your saved ${challenge.label}.", color = palette.error)
        }
        Challenge.NONE, Challenge.RANDOM -> Unit
    }
}

@Composable
private fun TypeTask(difficulty: Int, passed: () -> Unit) {
    val phrase = rememberSaveable {
        listOf("lake", "morning", "moon", "stars", "light", "path").shuffled().take(2 * difficulty - 1).joinToString(" ")
    }
    var answer by rememberSaveable { mutableStateOf("") }
    Text("Type these words", style = face.titleMedium)
    Text(phrase, style = face.headlineSmall)
    OutlinedTextField(answer, {
        answer = it.take(80)
        if (answer.trim().equals(phrase, true)) passed()
    }, label = { Text("Words") }, singleLine = true)
}

@Composable
private fun OrderTask(difficulty: Int, passed: () -> Unit) {
    val count = 3 * difficulty
    val keys = rememberSaveable { (1..count).shuffled().toIntArray() }
    var next by rememberSaveable { mutableIntStateOf(1) }
    Text("Tap in order, starting at 1", style = face.titleMedium)
    Hint("Next number: $next")
    for (row in keys.toList().chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (digit in row) FilledTonalButton({
            if (digit == next) next++ else next = 1
            if (next > count) passed()
        }, Modifier.size(62.dp), contentPadding = PaddingValues(0.dp)) { Text("$digit") }
    }
}

@Composable
private fun MemoryTask(length: Int, passed: () -> Unit) {
    var pattern by rememberSaveable { mutableStateOf((1..6).shuffled().take(length).joinToString("")) }
    var input by rememberSaveable { mutableStateOf("") }
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(pattern) { visible = true; delay(3500); visible = false }
    Text(if (visible) "Remember ${pattern.toList().joinToString("  ")}" else "Repeat the order · ${input.length} / $length")
    for (row in 0..1) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (x in 1..3) {
            val digit = row * 3 + x
            FilledTonalButton({
                input += digit
                if (input == pattern) passed()
                else if (!pattern.startsWith(input)) {
                    input = ""
                    pattern = (1..6).shuffled().take(length).joinToString("")
                }
            }, enabled = !visible, modifier = Modifier.size(64.dp), contentPadding = PaddingValues(0.dp)) { Text("$digit") }
        }
    }
}

@Composable
private fun ShakeTask(target: Int, passed: () -> Unit) {
    val manager = requireNotNull(LocalActivity.current).getSystemService(SensorManager::class.java)
    var count by rememberSaveable { mutableIntStateOf(0) }
    var available by remember { mutableStateOf(true) }
    LifecycleResumeEffect(manager) {
        val listener = object : SensorEventListener {
            var last = 0L
            override fun onAccuracyChanged(s: Sensor?, value: Int) = Unit
            override fun onSensorChanged(e: SensorEvent) {
                val t = SystemClock.elapsedRealtime()
                val force = sqrt(e.values.take(3).sumOf { it.toDouble() * it })
                if (force > 15 && t - last > 370) { last = t; count++ }
                if (count >= target) passed()
            }
        }
        val sensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        available = sensor != null && manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onPauseOrDispose { manager.unregisterListener(listener) }
    }
    if (available) {
        Text("Shake gently · $count / $target")
        LinearProgressIndicator(progress = { count.toFloat() / target }, modifier = Modifier.fillMaxWidth())
    } else Text("No motion sensor. Use the emergency stop.")
}
