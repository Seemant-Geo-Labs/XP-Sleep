package com.seemantgeolabs.xpsleep.ui

import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.core.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun BedsideSettings(vm: SleepModel, options: BedsideOptions) {
    var preview by rememberSaveable { mutableStateOf(false) }
    fun change(edit: (BedsideOptions) -> BedsideOptions) = vm.settings { it.copy(bedside = edit(it.bedside)) }
    val style = if (options.analog) "Analog" else "Digital"
    Fold(Icons.Rounded.AccessTime, "Bedside clock", "$style · ${options.ink.label} · ${options.brightness}% brightness") {
        Hint("Tap the lake on the Sleep screen to open a dim clock. Tap the clock to close it.")
        Gap()
        Choices(listOf(false, true), options.analog, { if (it) "Analog" else "Digital" }) { analog ->
            change { it.copy(analog = analog) }
        }
        Choices(ClockInk.entries, options.ink, ClockInk::label) { ink -> change { it.copy(ink = ink) } }
        SliderRow("Clock brightness", options.brightness, 1..25, 1, "${options.brightness}%") { value ->
            change { it.copy(brightness = value) }
        }
        Text("Next alarm", style = face.titleMedium)
        Choices(ClockAlarm.entries, options.alarm, ClockAlarm::label) { alarm -> change { it.copy(alarm = alarm) } }
        Toggle("Show battery level", options.battery) { value -> change { it.copy(battery = value) } }
        Text("Keep the screen on", style = face.titleMedium)
        Choices(BedsideOptions.durations, options.keepMin,
            { if (it == 0) "Until closed" else minutesText(it) }) { duration -> change { it.copy(keepMin = duration) } }
        Hint("The clock shifts every minute. After this interval or at battery reserve, Android can turn off the screen.")
        Toggle("Open after starting", options.autoOpen, "When you start tracking or a timer yourself.") { value ->
            change { it.copy(autoOpen = value) }
        }
        Secondary("Open bedside clock", Icons.Rounded.NightsStay, Modifier.fillMaxWidth()) { preview = true }
        Gap()
    }
    if (preview) BedsideClock { preview = false }
}

@Composable
fun BedsideClock(close: () -> Unit) {
    val prefs = LocalPrefs.current
    val options = prefs.bedside
    val battery = currentBattery()
    val clock = AlarmClock.get(LocalContext.current)
    val state by clock.state.collectAsStateWithLifecycle()
    if (state.ringing.isNotEmpty()) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val opened = rememberSaveable { SystemClock.elapsedRealtime() }
    var saving by rememberSaveable { mutableStateOf(false) }
    val reserve = battery?.conserve(prefs.batteryReserve, saving) ?: saving
    SideEffect { saving = reserve }
    val dialog = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    Dialog(onDismissRequest = close, properties = dialog) {
        DimDisplay(options, opened, reserve)
        val at = tick(MINUTE)
        val alarm = state.armed?.takeIf { clock.exact }
        val details = if (options.alarm != ClockAlarm.HIDDEN && state.planned != null && alarm == null) "Alarm not scheduled"
            else bedsideAlarm(options.alarm, alarm, at)
        ClockFace(options, at, details, battery, close)
    }
}

@Composable
private fun DimDisplay(options: BedsideOptions, opened: Long, reserve: Boolean) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
    DisposableEffect(window, options.brightness) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        window.attributes = window.attributes.apply { screenBrightness = options.brightness / 100f }
        onDispose { window.clearFlags(flag) }
    }
    LaunchedEffect(window, reserve, opened, options) {
        val elapsed = SystemClock.elapsedRealtime() - opened
        if (options.stayOn(elapsed, reserve)) {
            window.addFlags(flag)
            if (options.keepMin == 0) return@LaunchedEffect
            kotlinx.coroutines.delay(options.keepMin * MINUTE - elapsed)
        }
        window.clearFlags(flag)
    }
}

@Composable
private fun bedsideAlarm(mode: ClockAlarm, alarm: Due?, at: Long): String? = when {
    mode == ClockAlarm.HIDDEN -> null
    alarm == null -> "No alarm"
    mode == ClockAlarm.LEFT -> alarm.countdown(at)
    else -> "Alarm · ${alarm.at.local().format(stamp("EEE"))} ${timeLabel(alarm.at)}"
}

private fun ClockInk.color() = when (this) {
    ClockInk.AMBER -> Color(0xFFDC9979)
    ClockInk.MINT -> Color(0xFF9DE5D6)
    ClockInk.ROSE -> Color(0xFFFF8895)
    ClockInk.WHITE -> Color(0xFFF0F4FF)
}

@Composable
private fun ClockFace(options: BedsideOptions, at: Long, alarm: String?, battery: Battery?, close: () -> Unit) {
    val label = timeLabel(at)
    val color = options.ink.color()
    val (x, y) = bedsideOffset(at)
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)
        .clickable(role = Role.Button, onClickLabel = "Close bedside clock", onClick = close)
        .safeDrawingPadding().padding(horizontal = 24.dp, vertical = 24.dp), contentAlignment = Alignment.Center) {
        val dial = minOf(maxWidth, maxHeight * 0.56f, 320.dp)
        val wide = maxWidth > maxHeight * 1.4f
        Column(Modifier.offset(x.dp, y.dp).widthIn(max = 560.dp).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (options.analog) AnalogDial(at, label, color, Modifier.size(dial))
            else BasicText(label, Modifier.fillMaxWidth(), style = face.displayLarge.copy(
                color = color, textAlign = TextAlign.Center, lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified,
                letterSpacing = 0.sp), maxLines = 1,
                autoSize = TextAutoSize.StepBased(28.sp, if (wide) 82.sp else 96.sp, 2.sp))
            if (alarm != null) Text(alarm, style = face.titleMedium, textAlign = TextAlign.Center, color = color)
            if (options.battery && battery != null) Text(battery.label(), style = face.bodyMedium, color = color)
            Text("Tap to close", style = face.bodyMedium, color = color.copy(alpha = 0.8f))
        }
    }
}

@Composable
private fun AnalogDial(at: Long, label: String, ink: Color, modifier: Modifier) {
    val time = at.local().toLocalTime()
    Canvas(modifier.semantics { contentDescription = label }) {
        fun point(position: Float, radius: Float): Offset {
            val angle = position * PI / 30
            return center + Offset(sin(angle).toFloat(), -cos(angle).toFloat()) * (size.minDimension * radius)
        }
        for (i in 0 until 60 step 5) {
            val major = i % 15 == 0
            val t = i.toFloat()
            drawLine(ink, point(t, if (major) 0.405f else 0.44f), point(t, 0.47f),
                if (major) 4.dp.toPx() else 2.dp.toPx(), StrokeCap.Round)
        }
        val minute = time.minute.toFloat()
        val hour = time.hour.mod(12) * 5 + minute / 12
        drawLine(ink, center, point(hour, 0.245f), 7.dp.toPx(), StrokeCap.Round)
        drawLine(ink, center, point(minute, 0.365f), 3.dp.toPx(), StrokeCap.Round)
        drawCircle(ink, 5.dp.toPx())
        drawCircle(Color.Black, 2.dp.toPx())
    }
}
