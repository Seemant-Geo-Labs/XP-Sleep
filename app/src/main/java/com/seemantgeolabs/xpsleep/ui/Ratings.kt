package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.core.ratingText
import kotlin.math.roundToInt

@Composable
fun Ratings(value: Double?, update: (Double?) -> Unit) {
    var adjust by rememberSaveable(value) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        for (i in 1..5) {
            val selected = value == i.toDouble()
            val share = ((value ?: 0.0) - i + 1).toFloat().coerceIn(0f, 1f)
            IconButton({ update(if (selected) null else i.toDouble()) }, Modifier.semantics {
                if (selected) stateDescription = "Selected. Tap again to clear."
            }) {
                RatingStar(i, share)
            }
        }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Hint(value?.let { "${it.ratingText()} / 5" } ?: "No rating", Modifier.align(Alignment.CenterVertically))
        TextButton({ adjust = true }) { Text("Set exact rating") }
        if (value != null) TextButton({ update(null) }) { Text("Clear rating") }
    }
    if (adjust) ExactRating(value, { adjust = false }) { rating ->
        adjust = false
        update(rating)
    }
}

@Composable
private fun RatingStar(index: Int, share: Float) {
    val accent = palette.tertiary
    Box(Modifier.size(32.dp)) {
        Icon(Icons.Rounded.StarBorder, quantity(index, "star"), Modifier.fillMaxSize(),
            tint = if (share > 0) accent else palette.onSurfaceVariant)
        if (share > 0) Icon(Icons.Rounded.Star, null, Modifier.fillMaxSize().drawWithContent {
            val left = if (layoutDirection == LayoutDirection.Rtl) size.width * (1 - share) else 0f
            clipRect(left = left, right = left + size.width * share) { this@drawWithContent.drawContent() }
        }, tint = accent)
    }
}

@Composable
private fun ExactRating(value: Double?, cancel: () -> Unit, save: (Double) -> Unit) {
    var quarters by rememberSaveable(value) { mutableIntStateOf(((value ?: 2.5) * 4).roundToInt()) }
    val rating = quarters / 4.0
    val label = "${rating.ratingText()} / 5"
    AlertDialog(onDismissRequest = cancel, title = { Text("Morning rating") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Hint("Choose 0 for very tired or 5 for well rested. Each step is a quarter star.")
                Gap()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    PaddedIcon(Icons.Rounded.Remove, "Decrease rating", quarters > 0) { quarters-- }
                    Text(label, style = face.headlineSmall)
                    PaddedIcon(Icons.Rounded.Add, "Increase rating", quarters < 20) { quarters++ }
                }
                Slider(rating.toFloat(), { quarters = (it * 4).roundToInt() },
                    Modifier.semantics { contentDescription = "Rating"; stateDescription = label },
                    valueRange = 0f..5f, steps = 19)
            }
        },
        confirmButton = { Button({ save(rating) }) { Text("Set rating") } },
        dismissButton = { TextButton(cancel) { Text("Cancel") } })
}
