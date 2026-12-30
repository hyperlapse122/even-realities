package dev.h82.evenrealities.example

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app sections against the original inventory, on the mounted Activity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class AppActionsTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun everyOriginalAppActionBelongsToExactlyOneSection() {
        val shared = listOf("g2-even-hub-show", "g2-even-hub-close", "ring-read-config", "ring-start-hrv", "ring-time-sync").map { "action.console.$it" }
        assertEquals((originalActions("glassapps") + shared).sorted(), appActions.map { it.id }.sorted())
        assertEquals(appActions.size, appActions.map { it.testTag }.toSet().size)
        assertEquals(setOf("translate", "note", "quicklist", "teleprompt", "transcribe", "conversate", "navigation", "terminal",
            "dashboard", "image-hub", "health-device", "firmware").map { "/apps/$it" }.toSet(), appActions.map { it.path }.toSet())
    }

    @Test fun everySectionRendersItsActionsWithALabel() {
        val missing = mutableListOf<String>()
        app.onNodeWithTag("tab-/apps").performClick()
        for ((path, actions) in appActions.groupBy { it.path }) {
            app.onNodeWithTag("tab-/apps").performClick()
            val tab = "apps-section-tab-${path.substringAfterLast('/')}"
            app.onNodeWithTag("screen-/apps").performScrollToNode(hasTestTag(tab)); app.onNodeWithTag(tab).performClick()
            if (path == "/apps/quicklist") {
                app.onNodeWithTag("quicklist-draft").performScrollTo().performTextInput("Buy milk")
                app.onNodeWithTag("action-glassapps-g2-quicklist-add").performScrollTo().performClick()
            }
            for (action in actions) {
                val tag = when (action.id) {
                    "action.glassapps.g2-quicklist-add" -> "action-glassapps-g2-quicklist-add"
                    "action.glassapps.g2-navigation-switch-transport" -> "${action.testTag}-1"
                    else -> action.testTag
                }
                val found = runCatching { app.onNodeWithTag("screen-$path").performScrollToNode(hasTestTag(tag)) }.isSuccess
                if (!found) { missing += action.id; continue }
                val node = app.onNodeWithTag(tag).fetchSemanticsNode()
                val label = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text } +
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString("")
                if (label.length <= 2) missing += "${action.id} has no label"
            }
        }
        assertEquals(emptyList<String>(), missing)
    }

    @Test fun limitsOfFirmwareHardwareAndTheSystemAreShownNextToTheirActions() {
        val limited = appActions.filter { it.constraint != null }
        val text = limited.joinToString("\n") { it.constraint.orEmpty() }
        for (word in listOf("2.5.0.14", "DashboardExt", "MAC", "picker", "firmware bundle")) assertTrue(word, word in text)
        for (action in limited) {
            app.onNodeWithTag("tab-/apps").performClick()
            val tab = "apps-section-tab-${action.path.substringAfterLast('/')}"
            app.onNodeWithTag("screen-/apps").performScrollToNode(hasTestTag(tab)); app.onNodeWithTag(tab).performClick()
            app.onNodeWithTag("screen-${action.path}").performScrollToNode(hasTestTag("constraint-${action.testTag}"))
            app.onNodeWithTag("constraint-${action.testTag}").assertTextEquals(action.constraint!!)
        }
    }
}
