package com.seemantgeolabs.xpsleep.ui

import android.os.Build
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.addSleepTile
import com.seemantgeolabs.xpsleep.platform.BedtimeWidget
import com.seemantgeolabs.xpsleep.platform.SleepWidget
import com.seemantgeolabs.xpsleep.platform.pinWidget

@Composable
fun ScreenSettings(vm: SleepModel, options: ScreenOptions) {
    fun update(edit: (ScreenOptions) -> ScreenOptions) = vm.settings { it.copy(screens = edit(it.screens)) }
    Fold(Icons.Rounded.Home, "Home and mornings", "${options.start.label} · ${options.morning.label}") {
        Text("When I open XP-Sleep", style = face.titleMedium)
        Choices(StartScreen.entries, options.start, StartScreen::label) { page -> update { it.copy(start = page) } }
        Hint("An active or interrupted session always opens on Sleep. Shortcuts keep their own destinations.")
        Gap()
        Text("After tracking", style = face.titleMedium)
        Choices(MorningScreen.entries, options.morning, MorningScreen::label) { page -> update { it.copy(morning = page) } }
        Hint("Applies when tracking ends on the Sleep screen. Your journal keeps every saved session.")
        Toggle("Rate before results", options.rateFirst,
            "Ask how you feel before showing a new tracking or timer report. You can skip the rating.") { value ->
            update { it.copy(rateFirst = value) }
        }
        Toggle("Report notification", options.reportNotification,
            "Notify me when a sleep report is ready.") { value -> update { it.copy(reportNotification = value) } }
        Text("Sort alarms by", style = face.titleMedium)
        Choices(AlarmOrder.entries, options.alarmOrder, AlarmOrder::label) { order ->
            update { it.copy(alarmOrder = order) }
        }
        QuickSettings(vm)
        Widgets(vm)
        Gap()
    }
}

@Composable
private fun Widgets(vm: SleepModel) {
    val context = LocalContext.current
    Section("Home screen widgets")
    Hint("Check your next alarm and start tracking, or see your next bedtime and review a goal alarm or nap. Hide screen contents keeps times and session details off both widgets.")
    Gap()
    Secondary("Add alarms and tracking", Icons.Rounded.Add) { context.pinWidget(SleepWidget::class.java, vm::show) }
    Gap(8)
    Secondary("Add bedtime and timers", Icons.Rounded.Add) { context.pinWidget(BedtimeWidget::class.java, vm::show) }
}

@Composable
private fun QuickSettings(vm: SleepModel) {
    val context = LocalContext.current
    Section("Quick Settings")
    Hint("Tap the XP-Sleep tile to start or view a session. With the phone locked or screen contents hidden, it opens Sleep for review.")
    Gap()
    if (Build.VERSION.SDK_INT >= 33) {
        Secondary("Add Quick Settings tile", Icons.Rounded.Add) { context.addSleepTile(vm::show) }
    } else Hint("Open Quick Settings, choose Edit and drag XP-Sleep into place.")
}

@Composable
fun RateFirst(vm: SleepModel, session: Session, skip: () -> Unit) {
    val n = session.night
    Body {
        Text(n.date.format(stamp("EEEE, MMMM d")), style = face.titleLarge)
        Gap(24)
        Text("How do you feel?", style = face.headlineMedium)
        Gap(8)
        Hint("Rate how rested you feel from 0 to 5. Tap a star or set an exact rating. You can change it in the report.")
        Gap(16)
        Ratings(null) { rating -> vm.save(session.copy(night = n.rated(rating)), session, exit = false) }
        Gap(24)
        Secondary("See report without rating", Icons.Rounded.Visibility, Modifier.fillMaxWidth(), vm.operation == null, skip)
    }
}
