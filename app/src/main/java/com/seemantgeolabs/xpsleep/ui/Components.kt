package com.seemantgeolabs.xpsleep.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.seemantgeolabs.xpsleep.core.json
import java.time.LocalDate
import kotlin.math.roundToInt

val Side = 20.dp

internal inline fun <reified T> draftSaver() = Saver<T, String>(
    save = { json.encodeToString(it) },
    restore = { json.decodeFromString<T>(it) },
)

/** Restore a draft and the value it belongs to together, even when the editor is initially closed. */
@Composable
internal inline fun <reified T, reified D> rememberReview(item: T, closed: D): MutableState<D> {
    val saver = remember(item) {
        Saver<MutableState<D>, String>(
            save = { if (it.value == closed) null else json.encodeToString(item to it.value) },
            restore = {
                val (reviewed, draft) = json.decodeFromString<Pair<T, D>>(it)
                if (reviewed == item) mutableStateOf(draft) else null
            },
        )
    }
    return rememberSaveable(item, saver = saver) { mutableStateOf(closed) }
}

@Composable
internal inline fun <reified T> rememberReview(item: T) = rememberReview(item, false)

@Composable
fun Body(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    CompositionLocalProvider(LocalBodyScroll provides scroll) {
        Column(
            modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = Side)
                .padding(top = 4.dp, bottom = 36.dp),
            content = content,
        )
    }
}

/** Two independently scrollable panes when each has room for phone-sized controls. */
@Composable
fun AdaptiveBody(overview: @Composable ColumnScope.() -> Unit, details: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val minimum = if (LocalDensity.current.fontScale > 1.25f) 780.dp else 656.dp
        if (maxWidth >= minimum) {
            Row(Modifier.fillMaxSize()) {
                Body(Modifier.weight(1f), overview)
                VerticalDivider(color = palette.outlineVariant)
                Body(Modifier.weight(1f), details)
            }
        } else Body { overview(); details() }
    }
}

@Composable
fun Section(title: String, action: @Composable (() -> Unit)? = null) {
    Row(Modifier.revealResult(title).fillMaxWidth().padding(top = 20.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = face.titleLarge)
        action?.invoke()
    }
}

@Composable fun Hint(text: String, modifier: Modifier = Modifier, color: Color = palette.onSurfaceVariant) {
    Text(text, modifier, color, style = face.bodyMedium)
}

@Composable fun Gap(size: Int = 12) = Spacer(Modifier.height(size.dp))

@Composable
fun PaddedIcon(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) { Icon(icon, label) }
}

@Composable
fun ListRow(
    icon: ImageVector?, title: String, subtitle: String?, modifier: Modifier = Modifier,
    color: Color = palette.primary, tail: @Composable (() -> Unit)? = null, onClick: (() -> Unit)? = null,
) {
    val clickable = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier
    Row(modifier.revealResult(title).fillMaxWidth().heightIn(min = 60.dp).then(clickable).padding(vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.size(24.dp), color)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = palette.onSurface, style = face.titleMedium)
            if (!subtitle.isNullOrBlank()) Hint(subtitle)
        }
        if (tail != null) tail() else if (onClick != null)
            Icon(Icons.Rounded.ChevronRight, null, tint = palette.onSurfaceVariant)
    }
}

@Composable
fun Toggle(
    label: String, checked: Boolean, hint: String? = null, icon: ImageVector? = null,
    enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    ListRow(icon, label, hint,
        Modifier.toggleable(checked, enabled, Role.Switch, onValueChange = onChange),
        tail = { Switch(checked, null, enabled = enabled) },
    )
}

@Composable
fun Stat(name: String, value: String, modifier: Modifier = Modifier, color: Color = palette.onSurface) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, style = face.bodyMedium, color = palette.onSurfaceVariant)
        Text(value, style = face.titleLarge, color = color)
    }
}

@Composable
fun StatLine(name: String, value: String, color: Color = palette.onSurface) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(name, Modifier.weight(1f), color = palette.onSurfaceVariant, style = face.bodyLarge)
        Text(value, color = color, style = face.titleMedium)
    }
}

@Composable
fun Primary(label: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, modifier.fillMaxWidth().heightIn(min = 58.dp), enabled = enabled, shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
        Icon(icon, null, Modifier.size(21.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = face.labelLarge, textAlign = TextAlign.Center)
    }
}

@Composable
fun Secondary(label: String, icon: ImageVector?, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    FilledTonalButton(onClick, modifier.heightIn(min = 50.dp), enabled = enabled, shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
        if (icon != null) { Icon(icon, null, Modifier.size(19.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label, style = face.titleSmall, textAlign = TextAlign.Center)
    }
}

@Composable
fun Banner(text: String, icon: ImageVector = Icons.Rounded.Info, warn: Boolean = false, action: String? = null, onClick: () -> Unit = {}) {
    val color = if (warn) palette.onTertiaryContainer else palette.onSecondaryContainer
    Surface(color = if (warn) palette.tertiaryContainer else palette.secondaryContainer, shape = MaterialTheme.shapes.medium) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, tint = color)
            Column(Modifier.weight(1f)) {
                Text(text, color = color, style = face.bodyMedium)
                if (action != null) TextButton(onClick, contentPadding = PaddingValues(0.dp)) {
                    Text(action, color = color)
                }
            }
        }
    }
}

@Composable
fun <T> Choices(
    choices: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (choice in choices) {
            FilterChip(selected == choice, { onSelect(choice) }, label = {
                Text(label(choice), Modifier.padding(vertical = 4.dp))
            })
        }
    }
}

@Composable
fun SliderRow(
    title: String, value: Int, range: IntRange, step: Int, label: String,
    format: (Int) -> String = Int::toString, update: (Int) -> Unit,
) {
    var dragging by remember { mutableStateOf<Int?>(null) }
    val v = dragging ?: value
    StatLine(title, if (dragging == null) label else format(v), palette.primary)
    Slider(v.toFloat(), { raw ->
        dragging = (range.first + ((raw - range.first) / step).roundToInt() * step).coerceIn(range)
    }, valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = ((range.last - range.first) / step - 1).takeIf { it in 1..99 } ?: 0,
        onValueChangeFinished = { dragging?.let(update); dragging = null })
}

@Composable
fun Confirm(
    title: String, message: String, action: String, onDismiss: () -> Unit,
    destructive: Boolean = false, dismissLabel: String = "Cancel", onConfirm: () -> Unit,
) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(action, color = if (destructive) palette.error else palette.primary) }
        },
        dismissButton = { TextButton(onDismiss) { Text(dismissLabel) } },
    )
}

@Composable
fun TimeRow(label: String, minute: Int, icon: ImageVector = Icons.Rounded.Schedule, onChange: (Int) -> Unit) {
    val context = LocalContext.current
    val use24 = Local24.current
    ListRow(icon, label, null, tail = { Text(clockLabel(minute), color = palette.primary, style = face.titleMedium) }) {
        context.pickTime(minute, use24, onChange)
    }
}

fun Context.pickTime(minute: Int, use24: Boolean, onChange: (Int) -> Unit) {
    TimePickerDialog(this, { _, h, m -> onChange(h * 60 + m) }, minute / 60, minute % 60, use24).show()
}

fun Context.pickDate(date: LocalDate, onChange: (LocalDate) -> Unit) {
    DatePickerDialog(this, { _, y, m, d -> onChange(LocalDate.of(y, m + 1, d)) },
        date.year, date.monthValue - 1, date.dayOfMonth).show()
}

fun Context.appSettings(action: String = Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
    val intent = Intent(action, "package:$packageName".toUri())
    runCatching { startActivity(intent) }.onFailure {
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())) }
    }
}
