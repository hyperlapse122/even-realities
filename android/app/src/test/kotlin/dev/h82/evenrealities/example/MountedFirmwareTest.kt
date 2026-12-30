package dev.h82.evenrealities.example

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MountedFirmwareTest : MountedFirmware() {
    @Test fun lostLensShowsItsErrorAndReconnectsFromTheSameCard() {
        useEmulator()
        connect("g2", "ring")
        host.drop("g2_r")
        until("lens lost") { phase("G2_RIGHT") == "FAILED" }
        assertTrue(text(devices, "link-error-G2_RIGHT").isNotBlank())
        assertEquals("Reconnect", text(devices, "action-devices-connect-g2"))
        assertEquals("READY", phase("R1"))

        press(devices, "action-devices-connect-g2")
        until("lens back") { phase("G2_RIGHT") == "READY" }
        assertEquals("", text(devices, "link-error-G2_RIGHT"))
        assertTrue(find(devices, "action-dashboard-disconnect-g2"))
    }

    @Test fun droppedRingReconnectsWithoutReplacingTheLenses() {
        useEmulator()
        connect("g2", "g2-left", "ring")
        val before = bridge("""{"cmd":"connections"}""").getJSONObject("result").getJSONArray("connections")
        val since = host.mark()
        host.drop("r1")
        until("ring lost") { phase("R1") == "FAILED" }
        assertEquals("Reconnect", text(devices, "action-devices-connect-ring"))
        press(devices, "action-devices-connect-ring")
        until("ring back") { phase("R1") == "READY" }
        assertEquals("READY", phase("G2_RIGHT")); assertEquals("READY", phase("G2_LEFT"))
        val after = bridge("""{"cmd":"connections"}""").getJSONObject("result").getJSONArray("connections")
        assertEquals(before.getJSONObject(0).toString(), after.getJSONObject(0).toString())
        assertEquals(before.getJSONObject(1).toString(), after.getJSONObject(1).toString())
        // A replaced lens would authenticate again, which is service 0x80 on the control channel.
        assertTrue(host.writes("g2_r", "5401", since).none { it.length > 14 && it.substring(12, 14) == "80" && it.contains("0804") })
    }

    @Test fun statusShowsFirmwareReadingsAndTheRingMeasurement() {
        useEmulator()
        connect("g2", "g2-left", "ring")
        assertEquals("Backend: renode", text(devices, "backend-value"))
        assertEquals("Runs device firmware: yes", text(devices, "executes-firmware-value"))
        assertEquals("Bond control: no · MAC addresses: yes", text(devices, "capabilities-value"))
        assertTrue(text(devices, "device-capabilities-value").startsWith("G2 left microphone: yes"))
        // Robolectric grants no Bluetooth permission, so this proves the phone's adapter is not consulted.
        assertEquals("Bluetooth ready", text(devices, "bluetooth-state"))

        val status = "/more/status"
        gear("/more" to "tab-status")
        until("battery") { Regex("Battery: \\d+%").matches(text(status, "status-battery")) }
        assertTrue(text(status, "state-g2-settings").startsWith("Brightness: "))

        host.command("r1.wear", JSONObject().put("worn", true))
        go("/apps/health-device")
        val since = host.mark()
        request("/apps/health-device", "action-glassapps-r1-health-heart-rate-test", "R1 Health Heart Rate Test")
        host.command("r1.setHeartRate", JSONObject().put("value", 72))
        gear("/more" to "tab-status")
        // This firmware reports the reading as a daily frame, which the original app also stores without showing a rate.
        until("the reading leaves the ring", 60) { host.notifications("r1", "", since).any { it.length == 70 && it.substring(22, 26) == "0101" && it.substring(56, 58) == "48" } }
        until("ring sample") { Regex("Last health sample: \\d{4}-.*").matches(text(status, "state-r1-last-health")) }
        assertTrue(text(status, "state-r1-vitals").startsWith("HR unknown bpm"))
        press(status, "action-dashboard-disconnect-ring")
        until("ring reading cleared") { text(status, "state-r1-vitals") == "Ring disconnected. Previous health data is unavailable." }
    }

    @Test fun rawConsoleBytesAndBridgeWritesReachTheFirmwareUnchanged() {
        useEmulator()
        connect("g2")
        gear("/more" to "tab-console")
        val raw = "aa21010c01010a0308b00b"
        press("/more/console", "console-raw-hex-input")
        app.onNodeWithTag("console-raw-hex-input").performTextReplacement(raw.chunked(2).joinToString(" "))
        val since = host.mark()
        press("/more/console", "action-console-g2-send-raw")
        until("console bytes") { raw in host.writes("g2_r", "5401", since) }

        val status = bridge("""{"id":1,"cmd":"status"}""").getJSONObject("result")
        assertTrue(status.getBoolean("adapterPresent"))
        val g2 = status.getJSONObject("g2")
        assertEquals("ready", g2.getString("stage")); assertTrue(g2.getBoolean("ready")); assertTrue(g2.getBoolean("authorized"))
        assertFalse(g2.getBoolean("leftConnected"))
        val link = status.getJSONArray("connections").getJSONObject(0)
        assertTrue(link.getBoolean("ready"))
        assertEquals("00002760-08c2-11e1-9073-0e8ac72e5401", link.getString("writeUuid"))

        val next = host.mark()
        var reply: JSONObject? = null
        val sender = Thread { reply = bridge("""{"id":7,"cmd":"send","target":"Right","data":"aa:21 01-0c 01 01 0a 03 08 b0 0b"}""") }.apply { start() }
        until("bridge reply") { !sender.isAlive }
        val result = checkNotNull(reply).getJSONObject("result")
        assertEquals("g2", result.getString("role")); assertEquals(11, result.getInt("written"))
        assertEquals(link.getString("address"), result.getString("address"))
        assertTrue(raw in host.writes("g2_r", "5401", next))
        assertEquals(BridgeActivity("BRIDGE_RAW_TX", "g2 raw write 11B"), checkNotNull(LocalBridgeRegistry.active).activity.value.first())
    }

    @Test fun settingChangesFromOneScreenShowOnTheOther() {
        useEmulator()
        connect("g2")
        val screen = "/more/settings/wear"
        val wear = "action-settings-g2-set-wear-detection"
        fun shown() = find(screen, wear) && app.onNodeWithTag(wear).fetchSemanticsNode()
            .config[SemanticsProperties.ToggleableState] == androidx.compose.ui.state.ToggleableState.On
        repeat(2) {
            go(screen)
            val before = shown()
            press(screen, wear)
            val expected = if (before) "off" else "on"
            until("$screen reports $expected") { text(screen, "reported-$wear") == "On the glasses: $expected" }
            assertEquals(!before, shown())
            assertTrue(text(screen, "settings-last-ack").isNotBlank())
            go("/more/status")
            until("status reports $expected") {
                text("/more/status", "state-g2-settings").let { it.contains("Wear detection: $expected") && !it.contains("waiting") }
            }
        }
    }

    @Test fun oneSettingChangeAddsOneReplyToTheConsoleLog() {
        val console = "/more/console"
        val wear = "action-settings-g2-set-wear-detection"
        useEmulator()
        connect("g2")
        go(console)
        clearConsole()
        val screen = "/more/settings/wear"
        go(screen)
        val before = text(screen, "reported-$wear")
        press(screen, wear)
        until("the glasses confirm") { text(screen, "reported-$wear").let { it != before && (it.endsWith(": on") || it.endsWith(": off")) } }
        go(console)
        assertTrue(find(console, "console-log-query"))
        app.onNodeWithTag("console-log-query").performTextReplacement("G2_SETTING_INFO_RX")
        app.waitForIdle()
        app.onAllNodesWithTag("console-log-line").assertCountEquals(1)
    }

    @Test fun aBrightnessChangeKeepsTheAutoBrightnessTheGlassesConfirmed() {
        val screen = "/more/settings/brightness"
        val auto = "action-settings-g2-set-auto-brightness"
        val level = "action-settings-g2-set-brightness"
        useEmulator()
        connect("g2")
        go(screen)
        until("auto brightness is reported") { text(screen, "reported-$auto").let { it.endsWith("on") || it.endsWith("off") } }
        if (text(screen, "reported-$auto").endsWith("off")) press(screen, auto)
        until("auto brightness on") { text(screen, "reported-$auto") == "On the glasses: on" }
        go("/more/status")
        press("/more/status", "g2-brightness")
        until("status brightness") { text("/more/status", "state-g2-settings").startsWith("Brightness: 80") }

        go(screen)
        assertTrue(find(screen, "slider-$level"))
        app.onNodeWithTag("slider-$level").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(55f) }
        val since = host.mark()
        press(screen, level)
        until("settings brightness") { text(screen, "reported-$level") == "On the glasses: 55" }
        assertEquals("On the glasses: on", text(screen, "reported-$auto"))
        // Setting body: brightness message with autoAdjust 1 and level 55.
        assertTrue(host.writes("g2_r", "5401", since).any { "0a0408011037" in it })
    }

    @Test fun oneSessionLivesAcrossScreensAndReleasesItsLinkWithTheActivity() {
        useEmulator()
        connect("g2")
        val first = checkNotNull(LocalBridgeRegistry.active)
        for (tab in listOf("/", "/ai", "/apps", "/more")) {
            app.onNodeWithTag("tab-$tab").performClick()
            app.waitForIdle()
            assertSame(first, LocalBridgeRegistry.active)
            assertTrue(bridge("""{"id":1,"cmd":"status"}""").getJSONObject("result").getJSONObject("g2").getBoolean("ready"))
        }
        app.activityRule.scenario.recreate()
        app.waitForIdle()
        assertNotNull(LocalBridgeRegistry.active)
        assertNotSame(first, LocalBridgeRegistry.active)
        // The lens takes one link, so a second connection works only after the first session let go.
        app.onNodeWithTag("tab-/").performClick()
        useEmulator()
        connect("g2")
        app.activityRule.scenario.close()
        assertNull(LocalBridgeRegistry.active)
    }
}
