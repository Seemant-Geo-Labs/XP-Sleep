package com.seemantgeolabs.xpsleep.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.seemantgeolabs.xpsleep.R
import com.seemantgeolabs.xpsleep.core.*
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

private val NightScheme = darkColorScheme(
    primary = Color(0xFF9DE5D6), onPrimary = Color(0xFF073931),
    primaryContainer = Color(0xFF214E50), onPrimaryContainer = Color(0xFFC0F6ED),
    secondary = Color(0xFFB4C9FC), onSecondary = Color(0xFF192E58),
    secondaryContainer = Color(0xFF293D61), onSecondaryContainer = Color(0xFFDBE7FF),
    tertiary = Color(0xFFFFCB8D), onTertiary = Color(0xFF472A05),
    tertiaryContainer = Color(0xFF51391F), onTertiaryContainer = Color(0xFFFFE1BE),
    background = Color(0xFF0C1424), onBackground = Color(0xFFF0F4FF),
    surface = Color(0xFF0C1424), onSurface = Color(0xFFF0F4FF),
    surfaceVariant = Color(0xFF22314B), onSurfaceVariant = Color(0xFFB3C2D9),
    surfaceContainerLowest = Color(0xFF070F1F), surfaceContainerLow = Color(0xFF111D31),
    surfaceContainer = Color(0xFF16233A), surfaceContainerHigh = Color(0xFF1E2E48),
    surfaceContainerHighest = Color(0xFF273952), surfaceBright = Color(0xFF354461), surfaceDim = Color(0xFF0C1424),
    outline = Color(0xFF8899B3), outlineVariant = Color(0xFF2C3D59),
    error = Color(0xFFFFB3AF), onError = Color(0xFF601415),
)
private val DayScheme = lightColorScheme(
    primary = Color(0xFF00695F), onPrimary = Color.White,
    primaryContainer = Color(0xFFB1F1E5), onPrimaryContainer = Color(0xFF002F2A),
    secondary = Color(0xFF38588E), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD6E3FF), onSecondaryContainer = Color(0xFF143261),
    tertiary = Color(0xFF895114), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE0BB), onTertiaryContainer = Color(0xFF5E3605),
    background = Color(0xFFF6F8FE), onBackground = Color(0xFF142138),
    surface = Color(0xFFF6F8FE), onSurface = Color(0xFF142138),
    surfaceVariant = Color(0xFFE4ECF5), onSurfaceVariant = Color(0xFF485971),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F4FC),
    surfaceContainer = Color(0xFFEBF0FA), surfaceContainerHigh = Color(0xFFE5ECF7),
    surfaceContainerHighest = Color(0xFFDBE5F4), surfaceBright = Color.White,
    outline = Color(0xFF617088), outlineVariant = Color(0xFFCFD9E9),
)
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val displayFont = FontFamily(
    Font(R.font.manrope, weight = FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(550))),
    Font(R.font.manrope, weight = FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(650))),
)
private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0) = TextStyle(
    fontFamily = if (size >= 23) displayFont else FontFamily.SansSerif, fontWeight = weight, fontSize = size.sp,
    lineHeight = line.sp, letterSpacing = tracking.sp, fontFeatureSettings = "tnum",
)
private val Face = Typography(
    displayLarge = type(62, 68, FontWeight.Medium, -2.2),
    displayMedium = type(46, 52, FontWeight.Medium, -1.5),
    displaySmall = type(36, 42, FontWeight.Medium, -1.0),
    headlineLarge = type(32, 40, FontWeight.SemiBold, -0.9),
    headlineMedium = type(27, 34, FontWeight.Medium, -0.6),
    headlineSmall = type(23, 30, FontWeight.Medium, -0.45),
    titleLarge = type(20, 26, FontWeight.SemiBold, -0.25),
    titleMedium = type(17, 23, FontWeight.Medium),
    titleSmall = type(15, 21, FontWeight.Medium),
    bodyLarge = type(16, 24), bodyMedium = type(14, 21), bodySmall = type(13, 18),
    labelLarge = type(16, 21, FontWeight.SemiBold), labelMedium = type(13, 18, FontWeight.Medium),
    labelSmall = type(12, 16, FontWeight.Medium),
)
val LocalPrefs = staticCompositionLocalOf { Preferences() }
val Local24 = staticCompositionLocalOf { true }
internal val LocalClockRevision = compositionLocalOf { 0 }
internal val LocalZone = compositionLocalOf { ZoneId.systemDefault() }
val palette @Composable get() = MaterialTheme.colorScheme
val face @Composable get() = MaterialTheme.typography

/** A wall-clock jump must update a displayed deadline and its remaining time together. */
@Composable
private fun rememberClockRevision(): Int {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { revision++ }
        }
        val filter = IntentFilter(Intent.ACTION_TIME_CHANGED).apply {
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        revision++
        onPauseOrDispose { context.unregisterReceiver(receiver) }
    }
    return revision
}

@Composable
fun SleepTheme(prefs: Preferences, content: @Composable () -> Unit) {
    val night = when (prefs.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DAY -> false
        else -> true
    }
    val colors = when {
        prefs.theme == ThemeMode.BLACK -> NightScheme.copy(surface = Color.Black, background = Color.Black, surfaceContainerLow = Color(0xFF090D12))
        night -> NightScheme
        else -> DayScheme
    }
    val view = LocalView.current
    val revision = rememberClockRevision()
    val use24 = prefs.use24h ?: android.text.format.DateFormat.is24HourFormat(view.context)
    SideEffect {
        val window = (view.context as Activity).window
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = !night
        controller.isAppearanceLightNavigationBars = !night
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        if (prefs.privacyScreen) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    CompositionLocalProvider(LocalPrefs provides prefs, Local24 provides use24,
        LocalClockRevision provides revision, LocalZone provides ZoneId.systemDefault()) {
        MaterialTheme(colors, Shapes(
            extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(30.dp),
        ), Face, content)
    }
}

@Composable fun tick(every: Long = 1000, monotonic: Boolean = false): Long {
    fun current() = if (monotonic) SystemClock.elapsedRealtime() else now()
    val revision = LocalClockRevision.current
    var time by remember(monotonic, revision) { mutableLongStateOf(current()) }
    LaunchedEffect(every, monotonic, revision) {
        while (true) {
            time = current()
            kotlinx.coroutines.delay(every - time.mod(every))
        }
    }
    return time
}

fun stamp(pattern: String): DateTimeFormatter = DateTimeFormatter.ofPattern(pattern, Locale.getDefault())
fun clockText(minute: Int, use24: Boolean) = minute.mod(1440).clock().format(stamp(if (use24) "HH:mm" else "h:mm a"))
@Composable fun clockLabel(minute: Int) = clockText(minute, Local24.current)
@Composable internal fun liveClock(at: Long) = clockLabel(at.local(LocalZone.current).toLocalTime().minutes())
@Composable internal fun timeLabel(time: Long, zone: ZoneId) = time.local(zone).timeText(Local24.current)
@Composable internal fun scheduledTime(at: Long) = timeLabel(at, LocalZone.current)

@Composable
internal fun wakeTime(at: Long) = "${at.local(LocalZone.current).format(stamp("EEE"))} ${scheduledTime(at)}"

fun minutesText(min: Int): String {
    val m = abs(min)
    val s = when {
        m < 60 -> "$m min"
        m % 60 == 0 -> "${m / 60} h"
        else -> "${m / 60} h ${m % 60} min"
    }
    return if (min < 0) "−$s" else s
}
fun secondsText(sec: Int) = if (sec < 60) "$sec s" else minutesText(sec / 60)

internal fun exactSecondsText(seconds: Int) = if (seconds < 60 || seconds % 60 == 0) secondsText(seconds)
    else "${minutesText(seconds / 60)} ${seconds % 60} s"

fun elapsed(millis: Long): String {
    val secs = (millis / 1000).coerceAtLeast(0)
    return "%02d:%02d:%02d".format(Locale.ROOT, secs / 3600, secs / 60 % 60, secs % 60)
}
fun Double.oneDecimal(): String = "%.1f".format(Locale.getDefault(), this)
fun quantity(count: Int, one: String, many: String = "${one}s") = "$count ${if (count == 1) one else many}"
