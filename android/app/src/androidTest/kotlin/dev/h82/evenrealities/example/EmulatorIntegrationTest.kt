package dev.h82.evenrealities.example

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.h82.evenrealities.EmulatorGattTransport
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.LinkPhase
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.testing.EmulatorControl
import org.json.JSONObject
import org.json.JSONArray
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmulatorIntegrationTest {
    @Test fun firmwareControlAndSdkShareSession() {
        val args = InstrumentationRegistry.getArguments()
        val ws = args.getString("bridgeUrl").orEmpty()
        val token = args.getString("bridgeToken").orEmpty()
        val control = args.getString("controlUrl").orEmpty()
        val controlToken = args.getString("controlToken").orEmpty()
        assumeTrue("Provide bridgeUrl, bridgeToken, controlUrl and controlToken", listOf(ws, token, control, controlToken).all { it.isNotBlank() })
        val controller = EmulatorControl(control, controlToken)
        val status = JSONObject(controller.command("status"))
        assertTrue(status.getString("backend") == "renode" && status.getBoolean("executes_firmware"))
        val before = JSONObject(controller.command("snapshot")).getLong("time_ms")
        val advance = JSONObject(controller.command("advance", JSONObject().put("ms", 100)))
        val after = JSONObject(controller.command("snapshot")).getLong("time_ms")
        assertTrue(advance.getLong("advanced_ms") == 100L && after >= advance.getLong("time_ms") && after > before)
        EvenRealities(EmulatorGattTransport(ws, token)).use { session ->
            session.startScan()
            await("three advertised devices") { session.snapshot.value.devices.size == 3 }
            session.stopScan()
            session.snapshot.value.devices.forEach { session.connect(it.role, it.deviceId) }
            await("three connected roles") {
                val links = session.snapshot.value.links
                val expected = setOf(DeviceRole.G2_RIGHT, DeviceRole.G2_LEFT, DeviceRole.R1)
                links.size == 3 && links.map { it.role }.toSet() == expected && links.all { it.phase == LinkPhase.READY }
            }
            assertTrue(controller.command("bridge_commands").contains("connect"))
            fun firmwareFrames(kind: String): Int {
                val events = JSONArray(controller.command("events", JSONObject().put("limit", 100000)))
                return (0 until events.length()).count { index ->
                    val event = events.getJSONObject(index)
                    event.optString("kind") == kind && event.optJSONObject("data")?.optString("peer") == "g2_r"
                }
            }
            val outgoingBefore = firmwareFrames("wire_in")
            val incomingBefore = firmwareFrames("wire_out")
            runBlocking { withTimeout(30_000) { session.applySetting("action.settings.g2-set-brightness", """{"level":81}""") } }
            await("firmware-confirmed brightness") { !session.deviceSettings.value.pending && session.deviceSettings.value.brightness == 81uL }
            await("firmware frames in both directions") { firmwareFrames("wire_in") > outgoingBefore && firmwareFrames("wire_out") > incomingBefore }
        }
    }
    private fun await(name: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 120_000_000_000L
        while (!predicate() && System.nanoTime() < deadline) Thread.sleep(100)
        assertTrue("Timed out waiting for $name", predicate())
    }
}
