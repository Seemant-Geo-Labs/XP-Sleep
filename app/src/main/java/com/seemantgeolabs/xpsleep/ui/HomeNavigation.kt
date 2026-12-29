package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.Page

private data class Tab(val page: Page, val label: String, val icon: ImageVector)
private val tabs = listOf(
    Tab(Page.SLEEP, "Sleep", Icons.Rounded.Bedtime), Tab(Page.ALARMS, "Alarms", Icons.Rounded.Alarm),
    Tab(Page.SOUNDS, "Sounds", Icons.Rounded.GraphicEq), Tab(Page.JOURNAL, "Journal", Icons.AutoMirrored.Rounded.MenuBook),
    Tab(Page.TRENDS, "Trends", Icons.Rounded.Insights),
)

/** Scale all five names together, up to the width of a single Material navigation item. */
@Composable
private fun widestLabel(): Int {
    val measurer = rememberTextMeasurer()
    val style = face.labelSmall
    return remember(measurer, style) { tabs.maxOf { measurer.measure(it.label, style).size.width } }
}

@Composable
private fun TabLabel(name: String, widest: Int) {
    BoxWithConstraints {
        val style = face.labelSmall
        val size = with(LocalDensity.current) {
            val room = (maxWidth - 4.dp).toPx()
            val scale = (room / widest).coerceIn(0.5f, 1f)
            (style.fontSize.toPx() * scale).toSp()
        }
        Text(name, Modifier.fillMaxWidth(), maxLines = 1, textAlign = TextAlign.Center, style = style, fontSize = size)
    }
}

@Composable
internal fun HomeBar(page: Page, select: (Page) -> Unit) {
    val widest = widestLabel()
    NavigationBar(containerColor = palette.surfaceContainerLow, tonalElevation = 0.dp) {
        for (tab in tabs) NavigationBarItem(page == tab.page, { select(tab.page) },
            icon = { Icon(tab.icon, null) }, label = { TabLabel(tab.label, widest) },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = palette.onPrimaryContainer, selectedTextColor = palette.primary,
                indicatorColor = palette.primaryContainer, unselectedIconColor = palette.onSurfaceVariant,
            ))
    }
}

@Composable
internal fun HomeRail(page: Page, select: (Page) -> Unit) {
    // Size the rail before measuring the centered labels, which use all available width.
    BoxWithConstraints(Modifier.width(80.dp).fillMaxHeight()) {
        val compact = constraints.maxHeight < with(LocalDensity.current) { 410.dp.roundToPx() }
        val widest = if (compact) null else widestLabel()
        NavigationRail(containerColor = palette.surfaceContainerLow, windowInsets = WindowInsets(0, 0, 0, 0)) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (tab in tabs) NavigationRailItem(page == tab.page, { select(tab.page) },
                    icon = { Icon(tab.icon, if (widest == null) tab.label else null) },
                    label = if (widest == null) null else ({ TabLabel(tab.label, widest) }))
            }
        }
    }
}
