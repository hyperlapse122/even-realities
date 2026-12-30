package dev.h82.evenrealities.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Mount the actual activity on the JVM. No instrumentation destination or hardware is selected. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class MountedAppTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun everyCatalogScreenOpensFromItsParent() {
        val visited = mutableSetOf<String>()
        for (destination in destinations) {
            val path = destination.path
            var current = when {
                path == "/connection" || path == "/" -> "/"
                else -> "/" + path.removePrefix("/").substringBefore("/")
            }
            app.onNodeWithTag("tab-$current").performClick()
            app.onNodeWithTag("screen-$current").assertIsDisplayed()
            for (child in path.removePrefix(current).split('/').filter(String::isNotBlank)) {
                val next = current.trimEnd('/') + "/" + child
                val target = when (current) {
                    "/apps" -> "apps-section-tab-$child"
                    "/more" -> "tab-$child"
                    "/more/settings" -> "settings-$child-toggle"
                    "/more/tools" -> "tools-$child-card-toggle"
                    else -> "open-$next"
                }
                app.onNodeWithTag("screen-$current").performScrollToNode(hasTestTag(target))
                if (current == "/more") {
                    app.onNodeWithTag(target).assertContentDescriptionEquals("${child.replaceFirstChar(Char::uppercaseChar)} tab")
                }
                app.onNodeWithTag(target).performClick()
                app.onNodeWithTag("screen-$next").assertIsDisplayed()
                current = next
            }
            assertEquals(path, current)
            val expected = when (path) {
                "/apps/health-device" -> listOf("g2-push-notification-settings", "g2-set-whitelist-disabled")
                "/apps/firmware" -> listOf("r1-firmware-update-latest")
                else -> emptyList()
            }
            for (control in expected) {
                val tag = "action-glassapps-$control"
                app.onNodeWithTag("screen-$current").performScrollToNode(hasTestTag(tag))
                app.onAllNodesWithTag(tag).assertCountEquals(1)
            }
            app.onAllNodesWithTag("unsupported-action").assertCountEquals(0)
            visited += current
        }
        assertEquals(43, visited.size)
        assertEquals(12, visited.count { it.startsWith("/apps/") })
        assertEquals(7, visited.count { it.startsWith("/more/settings/") })
        assertEquals(12, visited.count { it.startsWith("/more/tools/") })
    }

    @Test fun homeOpensAllPrimaryTasksDirectly() {
        val expected = mapOf(
            "devices" to "/more/devices", "status" to "/more/status", "display" to "/more/settings/brightness",
            "talk" to "/ai", "transcribe" to "/apps/transcribe", "conversate" to "/apps/conversate",
            "note" to "/apps/note", "translate" to "/apps/translate", "image-hub" to "/apps/image-hub",
            "notify" to "/more/tools/notifications", "send" to "/more/tools/send-text",
        )
        for ((key, route) in expected) {
            app.onNodeWithTag("tab-/").performClick()
            app.onNodeWithTag("screen-/").performScrollToNode(hasTestTag("home-$key"))
            app.onNodeWithTag("home-$key").performClick()
            app.onNodeWithTag("screen-$route").assertIsDisplayed()
        }
    }

    @Test fun connectionFormRequiresAPairingCode() {
        app.onNodeWithTag("open-/connection").performClick()
        app.onNodeWithTag("bridge-url").assertIsDisplayed()
        app.onNodeWithTag("bridge-token").assertIsDisplayed()
        app.onNodeWithTag("use-emulator").assertIsNotEnabled()
    }

    @Test fun diagnosticDetailsStartCollapsedAndAnnounceBothTransitions() {
        app.onNodeWithTag("tab-/more").performClick()
        app.onNodeWithTag("screen-/more").performScrollToNode(hasTestTag("tab-diagnostics"))
        app.onNodeWithTag("tab-diagnostics").performClick()
        val toggle = app.onNodeWithTag("device-toggle")
        val collapsed = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed")
        toggle.assert(collapsed)
        app.onNodeWithTag("detail-body").assertDoesNotExist()
        toggle.performClick()
        toggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        app.onNodeWithTag("detail-body").assertExists()
        toggle.performClick()
        toggle.assert(collapsed)
        app.onNodeWithTag("detail-body").assertDoesNotExist()
    }

    @Test fun openingHeadGesturesLeavesTheAdvancedFormUnmounted() {
        app.onNodeWithTag("tab-/more").performClick()
        app.onNodeWithTag("tab-settings").performClick()
        app.onNodeWithTag("settings-head-toggle").performClick()
        app.onNodeWithTag("action-settings-g2-set-head-up").assertIsDisplayed()
        app.onNodeWithTag("action-settings-g2-restore-factory").assertDoesNotExist()
        app.onNodeWithTag("screen-/more/settings/advanced").assertDoesNotExist()
    }
}
