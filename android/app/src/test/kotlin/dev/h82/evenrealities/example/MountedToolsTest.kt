package dev.h82.evenrealities.example

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.net.ServerSocket

/** Tools, console and Talk controls of the real activity while no device is connected. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class MountedToolsTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val manager get() = app.activity.getSystemService(NotificationManager::class.java)

    @Before fun freshNotificationRecords() {
        ReflectionHelpers.setField(NotificationCapture, "storage", null)
    }

    private fun node(tag: String): SemanticsNodeInteraction = app.onNodeWithTag(tag).also { if (!it.isDisplayed()) it.performScrollTo() }
    private fun tap(tag: String) { node(tag).performClick(); app.waitForIdle() }
    private fun openTool(name: String) {
        app.onNodeWithTag("tab-/more").performClick()
        app.onNodeWithTag("screen-/more").performScrollToNode(hasTestTag("tab-tools"))
        app.onNodeWithTag("tab-tools").performClick()
        app.onNodeWithTag("screen-/more/tools").performScrollToNode(hasTestTag("tools-$name-card-toggle"))
        app.onNodeWithTag("tools-$name-card-toggle").performClick()
        app.onNodeWithTag("screen-/more/tools/$name").assertIsDisplayed()
    }

    @Test fun samplePresetsAreSavedAndPreferencesSurviveARestart() {
        openTool("notifications")
        for ((tag, title) in listOf("tools-quick-notif-delivery" to "Shipment started", "tools-quick-notif-kakao" to "Alex Kim",
            "tools-quick-notif-calendar" to "Design review 10:00", "tools-quick-notif-weather" to "Clear today 22°C")) {
            tap(tag)
            app.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        }
        tap("tools-pref-forward-incoming"); tap("tools-pref-avoid-disturb")
        val forward = node("tools-pref-forward-incoming").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ToggleableState]
        val seconds = app.onNodeWithTag("tools-pref-duration").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
        val next = "Display time: ${Regex("\\d+").find(seconds)!!.value.toInt() + 1} s"
        tap("tools-pref-duration-plus")
        node("tools-pref-duration").assertTextEquals(next)

        app.activityRule.scenario.recreate()
        openTool("notifications")
        node("tools-pref-duration").assertTextEquals(next)
        node("tools-pref-forward-incoming").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState, forward))
        app.onNodeWithText("Shipment started").performScrollTo().assertIsDisplayed()
        tap("action-tools-clear-recent-notifications")
        app.onNodeWithText("No captured notifications.").performScrollTo().assertIsDisplayed()
    }

    @Test fun postingPermissionIsRequestedDeniedAndReadAgainOnReturn() {
        shadowOf(manager).setNotificationsEnabled(false)
        openTool("notifications")
        node("tools-notification-permission").assertTextEquals("Permission to post notifications: not granted")
        tap("tools-request-notification-permission")
        val request = shadowOf(app.activity).lastRequestedPermission
        assertArrayEquals(arrayOf(Manifest.permission.POST_NOTIFICATIONS), request.requestedPermissions)
        app.runOnUiThread {
            ReflectionHelpers.setField(Activity::class.java, app.activity, "mHasCurrentPermissionsRequest", false)
            app.activity.onRequestPermissionsResult(request.requestCode, arrayOf(Manifest.permission.POST_NOTIFICATIONS), intArrayOf(PackageManager.PERMISSION_DENIED))
        }
        app.waitForIdle()
        tap("tools-notification-app-settings")
        assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(app.activity).nextStartedActivity.action)

        // The user allows it in system settings and comes back.
        shadowOf(manager).setNotificationsEnabled(true)
        app.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        app.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        app.waitForIdle()
        node("tools-notification-permission").assertTextEquals("Permission to post notifications: granted")
        app.onNodeWithTag("tools-request-notification-permission").assertDoesNotExist()
        app.onNodeWithTag("tools-notification-app-settings").assertDoesNotExist()
    }

    @Test fun bridgeStartsStopsAndObeysTheDebugBroadcasts() {
        openTool("bridge")
        val port = ServerSocket(0).use { it.localPort }
        app.onNodeWithText("8765").performTextReplacement("70000")
        tap("action-tools-start-ble-bridge")
        node("tools-bridge-error").assertTextEquals("Enter a valid port.")
        app.onNodeWithText("70000").performTextReplacement("$port")
        tap("action-tools-start-ble-bridge")
        fun state(text: String) = app.waitUntil(5_000) {
            app.onNodeWithTag("tools-bridge-state").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text.startsWith(text)
        }
        state("Running · 127.0.0.1:$port")
        node("tools-bridge-forward").assertTextEquals("adb forward tcp:$port tcp:$port")
        app.onNodeWithTag("action-tools-start-ble-bridge").assertIsNotEnabled()
        tap("action-tools-stop-ble-bridge")
        state("Stopped")
        fun broadcast(action: String) = LocalBridgeReceiver().onReceive(app.activity, Intent("dev.h82.evenrealities.example.$action").putExtra("port", port))
        broadcast("DEBUG_BLE_BRIDGE_START"); state("Running · 127.0.0.1:$port")
        broadcast("OTHER"); state("Running")
        broadcast("DEBUG_BLE_BRIDGE_STOP"); state("Stopped")
    }

    @Test fun anErrorKeepsWhatTheUserTyped() {
        app.onNodeWithTag("tab-/more").performClick()
        app.onNodeWithTag("screen-/more").performScrollToNode(hasTestTag("tab-console"))
        app.onNodeWithTag("tab-console").performClick()
        app.onNodeWithTag("session-error").assertDoesNotExist()
        node("console-page-text").performTextReplacement("My draft")
        tap("action-console-g2-even-hub-show")
        app.waitUntil(5_000) {
            runCatching { app.onNodeWithTag("screen-/more/console").performScrollToNode(hasTestTag("session-error")) }.isSuccess
        }
        app.onNodeWithTag("screen-/more/console").performScrollToNode(hasTestTag("console-page-text"))
        app.onNodeWithTag("console-page-text").assert(hasText("My draft"))
    }

    @Test fun talkStartsWithTheLocalMockAndAnUnusedPhoneMicrophone() {
        app.onNodeWithTag("tab-/ai").performClick()
        val screen = app.onNodeWithTag("screen-/ai")
        app.onNodeWithText("Local mock responses are examples, not AI-generated answers.").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Host bridge URL").assertDoesNotExist()
        app.onNodeWithText("Ask from phone recording").performScrollTo().assertIsNotEnabled()
        app.onNodeWithText("Ask from glasses recording").performScrollTo().assertIsNotEnabled()
        node("phone-mic-counters").assertTextEquals("0 chunks · 0 bytes captured · 0 bytes retained · 0 gaps")
        app.onNodeWithTag("ai-last-answer").assertDoesNotExist()
        val actions = destinations.single { it.path == "/ai" }.actions
        assertEquals(18, actions.size)
        for (action in actions) {
            val tag = action.replace('.', '-')
            screen.performScrollToNode(SemanticsMatcher(tag) { node ->
                node.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }?.let { it == tag || it.startsWith("$tag-") } == true
            })
        }
        node("action-ai-g2-even-ai-ask-mock").performClick()
        app.waitUntil(5_000) { app.onAllNodesWithTag("ai-last-answer").fetchSemanticsNodes().isNotEmpty() }
        node("ai-request-status").assertTextEquals("Answer saved locally; connect glasses to send it.")
    }
}

/** A setting switch on its own, for a value that the glasses never reported. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingSwitchTest {
    @get:Rule val app = androidx.compose.ui.test.junit4.createComposeRule()

    @Test fun theFirstPressTurnsOffAnUnreportedSettingShownAsOn() {
        val sent = mutableListOf<Boolean>()
        app.setContent { MaterialTheme { Column { SettingSwitch("Wear detection", null, true, true, "wear", null, "action.settings.g2-set-wear-detection") { sent += it } } } }
        app.onNodeWithTag("wear").assertIsOn().performClick()
        app.onNodeWithTag("wear").assertIsOff()
        assertEquals(listOf(false), sent)
    }
}
