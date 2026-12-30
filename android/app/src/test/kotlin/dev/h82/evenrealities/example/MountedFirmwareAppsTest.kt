package dev.h82.evenrealities.example

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.test.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Apps and console controls whose effect is only visible in what the firmware receives. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MountedFirmwareAppsTest : MountedFirmware() {
    /** Service of a G2 frame: aa 21, sequence, length, packet total, packet number, service, flags. */
    private fun services(since: Long) = host.writes("g2_r", "5401", since).filter { it.startsWith("aa21") && it.length >= 16 }.map { it.substring(12, 14) }

    @Test fun aChosenImageReachesTheGlassesAndTheConsoleLogCanBeCleared() {
        useEmulator()
        connect("g2")
        go("/apps/image-hub")
        val file = File(app.activity.cacheDir, "picked.png")
        val picture = Bitmap.createBitmap(48, 24, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        file.outputStream().use { assertTrue(picture.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        app.onNode(hasText("Choose image") and hasClickAction()).performScrollTo().performClick()
        val shadow = shadowOf(app.activity)
        val picker = shadow.nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
        app.runOnUiThread { shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file))) }
        until("image size") { text("/apps/image-hub", "image-hub-size") == "48 × 24 pixels" }
        val since = host.mark()
        press("/apps/image-hub", "action-glassapps-g2-even-hub-show-bitmap")
        until("EvenHub page", 60) { "e0" in services(since) }
        until("page open", 60) { "Page open" in visible() }

        go("/more/console")
        press("/more/console", "action-console-g2-send-heartbeat-now")
        clearConsole()
    }

    @Test fun delegatedAppActionsReachTheirDevice() {
        val health = "/apps/health-device"
        useEmulator()
        connect("g2", "g2-left", "ring")
        go(health)
        for ((action, name) in listOf("r1-health-request-daily" to "R1 Health Request Daily", "r1-health-sport-start" to "R1 Health Sport Start",
            "r1-health-sport-stop" to "R1 Health Sport Stop")) {
            if ("daily" in action) app.onNodeWithTag("screen-$health").performScrollToNode(hasText("Connected R1 firmware version"))
            if ("daily" in action) app.onNode(hasSetTextAction() and hasText("Connected R1 firmware version")).performScrollTo().performTextReplacement("2.5.1.0007")
            val since = host.mark()
            request(health, "action-glassapps-$action", name)
            val result = visible().first { it.startsWith("$name: ") }
            // This firmware has no sport command. The app has to say so instead of claiming success.
            if ("daily" in action) {
                assertEquals("$name: confirmed by the device", result)
                assertTrue(host.writes("r1", "", since).isNotEmpty())
            } else assertTrue(result, "is unsupported" in result)
        }
        val key = "k".repeat(64)
        app.onNodeWithTag("screen-$health").performScrollToNode(hasText("GoMore key (64 ASCII characters)"))
        app.onNode(hasSetTextAction() and hasText("GoMore key (64 ASCII characters)")).performScrollTo().performTextReplacement(key)
        for (action in listOf("ring-set-go-more-pkey", "ring-activate-go-more-local", "ring-send-offline-algo-key")) {
            val since = host.mark()
            press(health, "action-glassapps-$action")
            // Only the first press carries the typed key; a request that is still open refuses the next one.
            until("$action reaches the ring", 60) { host.writes("r1", "", since).any { action != "ring-set-go-more-pkey" || "6b".repeat(64) in it } }
        }
        val bind = host.mark()
        press(health, "action-glassapps-g2-retry-ring-bind")
        val ringName = "EVEN R1_000101".toByteArray().joinToString("") { "%02x".format(it) }
        until("ring information", 60) { host.writes("g2_r", "5401", bind).any { ringName in it } }

        val tools = "/more/tools/whitelist"
        go(tools)
        for (action in listOf("g2-push-notification-settings", "g2-set-whitelist-disabled")) {
            val since = host.mark()
            // The SDK refuses a glasses request while another one runs and says so. Press again, as a user would.
            until("$action reaches the notification service", 90) {
                press(tools, "action-glassapps-$action")
                until("$action has an answer") { "04" in services(since) || visible().any { "another pending operation" in it } }
                "04" in services(since)
            }
        }
    }
}
