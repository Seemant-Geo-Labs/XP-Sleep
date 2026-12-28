package com.seemantgeolabs.xpsleep.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.Night
import com.seemantgeolabs.xpsleep.core.ScreenGap
import com.seemantgeolabs.xpsleep.core.local
import com.seemantgeolabs.xpsleep.platform.canReadScreenTimes
import com.seemantgeolabs.xpsleep.platform.screenGaps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MissedNight(vm: SleepModel, history: List<Night>, select: (ScreenGap) -> Unit) {
    if (Build.VERSION.SDK_INT < 29) return
    var applied by rememberSaveable { mutableStateOf(false) }
    val label = if (applied) "Review the times below before saving" else "Use screen-off times to fill in a missed night"
    Fold(Icons.Rounded.History, "Forgot to track?", label) {
        Hint("An idle phone can suggest when you put it down. Only you can confirm when you slept.")
        Gap()
        val context = LocalContext.current
        val allowed = remember(vm.needsRefresh) { context.canReadScreenTimes() }
        if (allowed) FindTimes(vm, history) { gap ->
            select(gap)
            applied = true
        }
        else Hint("Android’s optional Usage access can reveal app activity. XP-Sleep only checks screen and restart times when you ask. It saves no activity log.")
        TextButton({ context.usageAccess(vm) }) {
            Text(if (allowed) "Manage usage access" else "Open usage access")
        }
    }
    if (applied) {
        Hint("Check the dates and minutes awake. Save entry adds a manual record to your journal.", color = palette.primary)
        Gap()
    }
}

private fun Context.usageAccess(vm: SleepModel) {
    val settings = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
    val direct = Intent(settings).setData("package:$packageName".toUri())
    runCatching { startActivity(direct) }
        .recoverCatching { startActivity(settings) }
        .onFailure { vm.show("Usage access is unavailable. Enter the times by hand.") }
}

@RequiresApi(29)
@Composable
private fun FindTimes(vm: SleepModel, history: List<Night>, select: (ScreenGap) -> Unit) {
    val scope = rememberCoroutineScope()
    var days by rememberSaveable { mutableIntStateOf(1) }
    var results by remember(days, history) { mutableStateOf<List<ScreenGap>?>(null) }
    var busy by remember { mutableStateOf(false) }
    Hint("Check the last ${quantity(days, "day")} for at least 2 hours of screen-off time. This skips intervals already in the journal.")
    if (!busy) Choices(listOf(1, 3, 7), days, { quantity(it, "day") }) { days = it }
    Gap()
    Secondary(if (busy) "Checking…" else "Find screen-off times", Icons.Rounded.PhoneAndroid,
        Modifier.fillMaxWidth(), enabled = !busy) {
        busy = true
        results = null
        scope.launch {
            try {
                results = withContext(Dispatchers.IO) { vm.context.screenGaps(days, history) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                vm.show("Couldn’t read screen times. Check usage access or enter the times by hand.")
            } finally {
                busy = false
            }
        }
    }
    val matches = results ?: return
    Gap()
    if (matches.isEmpty()) Hint("No complete intervals found. Try a longer period or enter times below.")
    else {
        Hint("Tap a period to fill in the times. Brief screen checks count toward minutes awake. You can change all three values.")
        for (gap in matches) {
            val zone = LocalZone.current
            val start = gap.start.local(zone).format(stamp("EEE, MMM d"))
            val title = "$start · ${timeLabel(gap.start, zone)} – ${timeLabel(gap.end, zone)}"
            val detail = "${minutesText(gap.offMin)} screen off · ${minutesText(gap.awakeMin)} screen on"
            ListRow(Icons.Rounded.Bedtime, title, detail) {
                select(gap)
                results = null
            }
        }
    }
}
