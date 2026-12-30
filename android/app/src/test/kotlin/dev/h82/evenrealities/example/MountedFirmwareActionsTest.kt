package dev.h82.evenrealities.example

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.io.File

class MountedFirmwareActionsTest : MountedFirmware() {
    @Test fun everyOriginalActionHasOneControlOnItsScreen() {
        val seen = mutableSetOf<String>()
        fun matches(tag: String) = SemanticsMatcher("tag $tag or one of its variants") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.let { it == tag || it.startsWith("$tag-") } == true
        }
        fun collect(path: String) {
            val node = app.onNodeWithTag("screen-$path")
            for (action in destinations.first { it.path == path }.actions) {
                val tag = action.replace('.', '-')
                val shown = try { node.performScrollToNode(matches(tag)); true } catch (_: AssertionError) { false }
                if (shown) seen += action
            }
        }
        // Bluetooth without a permission offers the request.
        showDevices()
        until("Bluetooth is selected") { text(devices, "connection-kind") == "Bluetooth" }
        collect(devices)
        app.onNodeWithTag("tab-/").performClick()
        useEmulator()
        press(devices, "action-devices-start-scan")
        until("devices found") { find(devices, "action-devices-connect-ring") && find(devices, "action-devices-connect-g2") }
        collect(devices)
        link(*roles.keys.toTypedArray())

        go("/more/tools/notifications"); press("/more/tools/notifications", "action-tools-send-sample-notification")
        go("/more/tools/notes")
        for (label in listOf("Note title", "Note body")) app.onNode(hasSetTextAction() and hasText(label)).performTextReplacement("Bring milk")
        press("/more/tools/notes", "action-tools-mock-add-note")
        val item = "/more/tools/quicklist"
        go(item)
        app.onNode(hasTestTag("quicklist-draft")).performTextReplacement("Milk")
        press(item, "action-tools-mock-add-quick-item")
        go("/apps/quicklist")
        app.onNode(hasTestTag("quicklist-draft")).performTextReplacement("Bread")
        press("/apps/quicklist", "action-glassapps-g2-quicklist-add")
        for (destination in destinations.filter { it.actions.isNotEmpty() && it.path != devices }) {
            go(destination.path)
            collect(destination.path)
            if (destination.path == "/more/console") {
                find(destination.path, "console-raw-hex-input")
                app.onNode(hasText("R1") and hasClickAction()).performScrollTo().performClick()
                collect(destination.path)
            }
            app.onAllNodesWithTag("unsupported-action").assertCountEquals(0)
        }
        assertEquals(emptyList<String>(), destinations.flatMap { it.actions }.filterNot { it in seen })
    }

    @Test fun healthRequestsReachTheRingAndLocalDataStaysOnThePhone() {
        val health = "/apps/health-device"
        useEmulator()
        connect("g2", "g2-left", "ring")
        go(health)
        for ((action, name, command) in listOf(
            Triple("r1-health-heart-rate-test", "R1 Health Heart Rate Test", "01"), Triple("r1-health-heart-rate-stop", "R1 Health Heart Rate Stop", "01"),
            Triple("r1-health-spo2-test", "R1 Health Spo2 Test", "02"), Triple("r1-health-hrv-test", "R1 Health Hrv Test", "04"),
            Triple("r1-health-vivo-test", "R1 Health Vivo Test", null), Triple("r1-health-force-awake-sleep", "R1 Health Force Awake Sleep", null),
            Triple("ring-request-go-more-status", "Request Go More Status", null))) {
            val since = host.mark()
            request(health, "action-glassapps-$action", name)
            val frames = host.writes("r1", "", since).filter { it.length >= 26 && it.substring(12, 14) == "02" }.map { it.substring(22, 24) }
            if (command != null) assertTrue("$name wrote $frames", command in frames)
            else assertTrue("$name wrote nothing", host.writes("r1", "", since).isNotEmpty())
        }
        press(health, "action-glassapps-r1-health-analyze-raw")
        until("analysis") { text(health, "health-operation").contains("applied") }
        val export = File(app.activity.cacheDir, "ready.json").apply { delete(); createNewFile() }
        press(health, "action-glassapps-go-more-ready-export")
        val shadow = shadowOf(app.activity)
        val picker = shadow.nextStartedActivityForResult
        app.runOnUiThread { shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(export))) }
        until("export finished") { text(health, "health-operation") == "Exported to the selected file." }
        assertTrue(org.json.JSONObject(export.readText()).getInt("rawFrameCount") > 0)
        press(health, "action-glassapps-go-more-raw-clear")
        app.onNodeWithText("Confirm").assertDoesNotExist()
        app.onAllNodes(hasText("Clear") and hasClickAction()).onLast().performClick()
        until("frames cleared") { text(health, "health-operation") == "RAW cleared." }

        go("/more/console")
        for ((action, name) in listOf("ring-time-sync" to "Time Sync", "ring-read-config" to "Read Config", "ring-start-hrv" to "Start Hrv")) {
            val since = host.mark()
            request("/more/console", "action-console-$action", name)
            assertTrue("$name wrote nothing", host.writes("r1", "", since).isNotEmpty())
        }
    }
}
