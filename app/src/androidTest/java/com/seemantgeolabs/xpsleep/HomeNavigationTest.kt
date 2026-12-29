package com.seemantgeolabs.xpsleep

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.core.Preferences
import com.seemantgeolabs.xpsleep.ui.HomeBar
import com.seemantgeolabs.xpsleep.ui.HomeRail
import com.seemantgeolabs.xpsleep.ui.SleepTheme
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeNavigationTest {
    @get:Rule val ui = createComposeRule(effectContext = StandardTestDispatcher())
    private val destinations = mapOf(
        "Sleep" to Page.SLEEP, "Alarms" to Page.ALARMS, "Sounds" to Page.SOUNDS,
        "Journal" to Page.JOURNAL, "Trends" to Page.TRENDS,
    )
    private var selected by mutableStateOf(Page.SLEEP)
    private var scale by mutableFloatStateOf(1f)

    private fun render(content: @Composable () -> Unit) {
        ui.setContent {
            val density = Density(LocalDensity.current.density, scale)
            CompositionLocalProvider(LocalDensity provides density) { SleepTheme(Preferences(), content) }
        }
    }

    private fun labelSize(name: String): Float {
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(name, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> assertTrue(action(results)) }
        val text = results.single()
        val layout = "$name at $scale: ${text.size} within ${text.layoutInput.constraints}, " +
            "${text.layoutInput.style.fontSize}, ${text.multiParagraph.width} × ${text.multiParagraph.height}, " +
            "line ends at ${text.getLineEnd(0)}, width=${text.didOverflowWidth}, height=${text.didOverflowHeight}"
        assertFalse(layout, text.hasVisualOverflow)
        assertEquals(1, text.lineCount)
        assertEquals(name.length, text.getLineEnd(0))
        return with(text.layoutInput.density) { text.layoutInput.style.fontSize.toDp().value }
    }

    private fun checkTarget(node: SemanticsNodeInteraction, page: Page) {
        node.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            .performClick().assertIsSelected()
        ui.runOnIdle { assertEquals(page, selected) }
    }

    @Test fun phoneLabelsGrowTogetherAndEveryNameFitsAtDoubleSize() {
        var width by mutableIntStateOf(320)
        render { Box(Modifier.width(width.dp)) { HomeBar(selected) { selected = it } } }
        val normal = destinations.keys.map(::labelSize)
        for (size in listOf(320, 360)) {
            ui.runOnIdle { width = size; scale = 2f }
            val large = destinations.keys.map(::labelSize)
            assertTrue("Widths at $size dp: $large", large.max() - large.min() < 0.5f)
            assertTrue("Normal: $normal, large: $large", large.min() > normal.max())
        }
        for ((name, page) in destinations) checkTarget(ui.onNodeWithText(name), page)
    }

    @Test fun theNavigationRailLeavesRoomForThePageWhenItsLabelsAppear() {
        var height by mutableIntStateOf(409)
        render {
            Row(Modifier.width(320.dp).height(height.dp)) {
                HomeRail(selected) { selected = it }
                Box(Modifier.weight(1f).fillMaxHeight().testTag("page"))
            }
        }
        val page = ui.onNodeWithTag("page")
        page.assertWidthIsAtLeast(239.dp).assertIsDisplayed()
        for (font in listOf(1f, 1.3f, 2f)) {
            ui.runOnIdle { height = 500; scale = font }
            page.assertWidthIsAtLeast(239.dp).assertIsDisplayed()
            for (name in destinations.keys) labelSize(name)
        }
    }

    @Test fun shortRailsKeepTheSpokenNameAndTallRailsShowTheWholeLabel() {
        var height by mutableIntStateOf(409)
        scale = 2f
        render { Box(Modifier.height(height.dp)) { HomeRail(selected) { selected = it } } }
        for ((name, page) in destinations) {
            ui.onNodeWithText(name).assertDoesNotExist()
            checkTarget(ui.onNodeWithContentDescription(name), page)
        }
        ui.runOnIdle { height = 410 }
        for ((name, page) in destinations) {
            ui.onNodeWithText(name).performScrollTo()
            assertTrue(labelSize(name) > 12f)
            checkTarget(ui.onNodeWithText(name), page)
        }
    }
}
