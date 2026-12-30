package dev.h82.evenrealities.example

import dev.h82.evenrealities.SafeSessionDiagnostic
import dev.h82.evenrealities.SessionLog
import dev.h82.evenrealities.bindings.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

/** Words that the status, settings, console and tool screens derive from SDK state. */
class StatusTextTest {
    private fun snapshot() = CompanionSession().use { it.snapshot() }
    private fun link(role: DeviceRole, phase: LinkPhase, done: Boolean = phase == LinkPhase.READY, bond: BondState = BondState.SKIPPED, detail: String? = null) =
        LinkSnapshot(role, "peer", 1uL, phase, done, done, 247u, null, bond, detail)
    private fun settings() = CompanionSession().use { it.deviceSettings() }

    @Test fun finishedPairingStillReportsTheCurrentLinks() {
        val base = snapshot()
        val pairing = base.offlinePairing.copy(phase = OfflinePairingPhase.COMPLETE, status = "Complete: G2 + R1")
        fun text(vararg links: LinkSnapshot) = base.copy(offlinePairing = pairing, links = links.toList()).pairingText()
        val g2 = link(DeviceRole.G2_RIGHT, LinkPhase.READY); val r1 = link(DeviceRole.R1, LinkPhase.READY)
        assertEquals("Complete: G2 + R1", text(g2, r1))
        assertEquals("Paired. G2 ready, R1 disconnected.", text(g2, link(DeviceRole.R1, LinkPhase.FAILED)))
        assertEquals("Paired. G2 disconnected, R1 ready.", text(r1))
    }

    @Test fun handshakeStepsShowWhereALinkIsStuck() {
        fun steps(vararg links: LinkSnapshot) = snapshot().copy(links = links.toList())
        assertNull(steps(link(DeviceRole.G2_RIGHT, LinkPhase.IDLE)).glassesSteps())
        assertEquals("Authentication: not yet · Command channel: not yet · Time: not yet", steps(link(DeviceRole.G2_RIGHT, LinkPhase.AUTHENTICATING)).glassesSteps())
        assertEquals("Authentication: done · Command channel: open · Time: synced", steps(link(DeviceRole.G2_RIGHT, LinkPhase.READY)).glassesSteps())
        assertEquals("Pairing: done · Time: synced · System bond: failed (timeout)",
            steps(link(DeviceRole.R1, LinkPhase.READY, bond = BondState.FAILED, detail = "timeout")).ringSteps())
    }

    @Test fun onlyTheLostPeerOffersReconnect() {
        val lost = link(DeviceRole.R1, LinkPhase.FAILED)
        assertEquals("Reconnect", connectLabel(lost, "peer")); assertEquals("Connect", connectLabel(lost, "other")); assertEquals("Connect", connectLabel(null, "peer"))
    }

    @Test fun ringReadingsDisappearWithTheLink() {
        assertEquals("Ring disconnected. Previous health data is unavailable.", vitalsText(false, "HR 72 bpm"))
        assertEquals("HR 72 bpm", vitalsText(true, "HR 72 bpm")); assertEquals("Waiting for ring data.", vitalsText(true, null))
    }

    @Test fun switchesShowTheReportedValueAndUnreportedWearDetectionAsOn() {
        val unknown = settings()
        val shown = listOf("auto-brightness", "silent-mode", "wear-detection", "head-up", "head-up-calibration").associateWith { unknown.shown("action.settings.g2-set-$it") }
        assertEquals(mapOf("auto-brightness" to false, "silent-mode" to false, "wear-detection" to true, "head-up" to false, "head-up-calibration" to false), shown)
        val known = unknown.copy(wearDetection = false, silentMode = true, battery = 81uL)
        assertFalse(known.shown("action.settings.g2-set-wear-detection")); assertTrue(known.shown("action.settings.g2-set-silent-mode"))
        assertEquals("Brightness: unknown · Silent mode: on · Wear detection: off", known.summary())
        assertEquals("${known.summary()} · waiting for the glasses", known.copy(pending = true).summary())
    }

    @Test fun acknowledgementNamesTheSettingAndItsFailure() {
        val base = settings()
        assertEquals("Settings: nothing confirmed yet", base.acknowledgementText())
        assertEquals("Settings: waiting for the glasses", base.copy(pending = true).acknowledgementText())
        assertEquals("Settings: G2_WEAR_TX saved", base.copy(lastAck = SettingAcknowledgement("G2_WEAR_TX", true, 0uL, null)).acknowledgementText())
        assertEquals("Settings: G2_WEAR_TX failed (code 3)", base.copy(lastAck = SettingAcknowledgement("G2_WEAR_TX", false, 3uL, null)).acknowledgementText())
        assertEquals("Charging: unknown", chargingText(null)); assertEquals("Charging: no", chargingText(0uL)); assertEquals("Charging: yes", chargingText(2uL))
    }

    @Test fun shortcutNamesFollowTheFirmwareCodes() {
        assertEquals(13, shortcutApps.size); assertEquals("Even AI", shortcutApps[1]); assertEquals("Translate", shortcutApps[7]); assertEquals("EvenHub", shortcutApps[12])
    }

    @Test fun lastSampleKeepsTheTimeAndHidesTheBytes() {
        assertEquals("Last health sample: none", lastSampleText(null))
        val history = HealthHistory("", "", "", "", "", "", listOf("2026-12-18 03:04:05 HEART_RATE [m2/c1/s0 st=0x0] 72 bpm aabbcc", "older"), "", "", "")
        assertEquals("Last health sample: 2026-12-18 03:04:05", lastSampleText(history))
    }

    @Test fun consoleFiltersByDirectionAndTextWithoutExposingPayloads() {
        val lines = consoleLines(
            listOf(SessionLog(DeviceRole.G2_RIGHT, "0000-5402", 9u, 12, 1000), SessionLog(DeviceRole.R1, "0000-0013", null, 5, 2000)),
            listOf(SafeSessionDiagnostic("G2_AUTH_TX", DeviceRole.G2_RIGHT, 1uL, 20uL, 1u), SafeSessionDiagnostic("G2_AUTH_RX", DeviceRole.G2_RIGHT, 1uL, 8uL, 1u), SafeSessionDiagnostic("LINK_CLOSED", DeviceRole.R1, 1uL, 0uL, 0u)),
        )
        assertEquals(5, lines.matching("", null).size)
        assertEquals(listOf("G2_AUTH_TX"), lines.matching("", LogDirection.TX).map { it.summary.substringBefore(" ") })
        assertEquals(3, lines.matching("", LogDirection.RX).size); assertEquals(1, lines.matching("", LogDirection.SYS).size)
        assertEquals(2, lines.matching(" g2_auth ", null).size); assertEquals(0, lines.matching("g2_auth", LogDirection.SYS).size)
        assertEquals("newest received line first", "R1", lines.matching("bytes ·", LogDirection.RX).last { !it.summary.startsWith("G2") }.summary.substringBefore(" "))
        assertTrue(lines.take(3).all { it.summary.endsWith("[redacted]") })
        assertEquals(120, List(200) { ConsoleLine(LogDirection.RX, "x") }.matching("", null).size)
    }

    @Test fun ipv4IsPreferredOverAScopedAddress() {
        val v6 = InetAddress.getByName("fe80::1"); val v4 = InetAddress.getByName("192.168.1.20")
        assertEquals("192.168.1.20", preferredHost(listOf(v6, v4))); assertEquals(v6.hostAddress, preferredHost(listOf(v6))); assertEquals("", preferredHost(emptyList()))
    }

    @Test fun notificationTransferTextsReadTheSdkState() {
        val state = JSONObject(CompanionSession().use { it.notificationSnapshotJson() })
        assertEquals("Capture queue: 0 pending · 0 processed · 0 dropped", queueText(state))
        assertEquals("List checksum: none yet", WhitelistDraft.crcText(state)); assertEquals("Check on the glasses: not done yet", WhitelistDraft.checkText(state))
        assertEquals("Transfer: none yet", WhitelistDraft.transferText(state))
        state.put("whitelistCrc", 0xfedcba98L).put("whitelistStatus", 2).put("fileService", JSONObject().put("status", "START failed")).put("settingsError", "timeout")
        assertEquals("List checksum: 0xfedcba98", WhitelistDraft.crcText(state)); assertEquals("Check on the glasses: the lists match", WhitelistDraft.checkText(state))
        assertEquals("Transfer: START failed (timeout)", WhitelistDraft.transferText(state))
        assertEquals("Do not disturb filter: priority only", dndText(2)); assertEquals("Do not disturb filter: unavailable", dndText(null))
    }
}
