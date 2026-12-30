package dev.h82.evenrealities.example

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.io.File

/** The firmware screen against the original updaters. An update leaves its device mid-transfer, so these tests have their own firmware. */
class MountedFirmwareUpdateTest : MountedFirmware() {
    private val firmware = "/apps/firmware"
    private fun answerPicker(file: File) {
        val shadow = shadowOf(app.activity)
        val request = shadow.nextStartedActivityForResult
        app.runOnUiThread { shadow.receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file))) }
        app.waitForIdle()
    }
    private fun pick(label: String, file: File) {
        app.onNodeWithText(label).performScrollTo().performClick()
        app.waitForIdle()
        answerPicker(file)
    }
    private fun cached(path: String): File {
        val root = System.getenv("EVEN_FIRMWARE_CACHE")
        assumeTrue("Set EVEN_FIRMWARE_CACHE to use the original firmware files", !root.isNullOrBlank())
        return File(root, path).also { check(it.isFile) { "$path is not in the firmware cache" } }
    }

    @Test fun eachLensReportsItsOwnUpdateAndClearingReturnsTheFormToTheStart() {
        val bundle = cached("g2/2.5.1.12/bundle.bin")
        useEmulator()
        connect("g2", "g2-left")
        go(firmware)
        app.onNodeWithTag("action-glassapps-g2-firmware-update-latest").performScrollTo().assertIsNotEnabled()
        for (lens in listOf("left", "right")) {
            press(firmware, "g2-firmware-lens-$lens")
            pick("Choose firmware bundle", bundle)
            press(firmware, "action-glassapps-g2-firmware-update-latest")
            app.onNodeWithText("Update $lens lens?").assertIsDisplayed()
            app.onNodeWithText("Start update").performClick()
            // The emulator has no G2 update service. A real lens is covered by the SDK's firmware transfer tests.
            until("the $lens lens answers") { text(firmware, "g2-firmware-status") == "G2 OTA service unavailable" }
            press(firmware, "action-glassapps-clear-ota-state")
            until("state cleared", 60) { text(firmware, "firmware-reset-status") == "Firmware state cleared." }
            assertEquals("", text(firmware, "g2-firmware-status")); assertEquals("", text(firmware, "g2-firmware-progress"))
            app.onNodeWithTag("action-glassapps-g2-firmware-update-latest").assertIsNotEnabled()
        }
    }

    @Test fun ringUpdateReleasesTheRingLinkAndCanBeCancelled() {
        val init = cached("r1/2.5.1.0007/application.dat"); val application = cached("r1/2.5.1.0007/application.bin")
        useEmulator()
        connect("ring")
        go(firmware)
        press(firmware, "r1-firmware-ring")
        pick("Choose init packet", init); pick("Choose application", application)
        press(firmware, "action-glassapps-r1-firmware-update-latest")
        app.onNodeWithText("Start update").performClick()
        until("transfer starts", 60) { text(firmware, "r1-firmware-progress").let { it.isNotBlank() && !it.startsWith("Idle") } }
        go(devices)
        until("session link released") { phase("R1") != "READY" }
        go(firmware)
        app.onNodeWithText("Cancel R1 update").performScrollTo().performClick()
        until("update stopped", 60) { text(firmware, "r1-firmware-progress").startsWith("Cancelled") }
    }
}
