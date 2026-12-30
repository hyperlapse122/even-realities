package dev.h82.evenrealities.example

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.h82.evenrealities.bindings.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Production navigation, session setup and Compose form, with a controlled OS resolver and probe. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class MountedConnectionTest {
    @get:Rule val app = createAndroidComposeRule<ComponentActivity>()
    private val manual = ConnectionTarget.Emulator("ws://127.0.0.1:47811/", "ABCD2345",
        "Manual emulator", ConnectionEmulatorSource.MANUAL)
    private lateinit var fixture: ConnectionCoordinatorTest.Fixture
    private lateinit var coordinator: ConnectionCoordinator
    private lateinit var original: LocalBleBridge

    private fun mount(saved: ConnectionTarget? = null, locked: Boolean = false) {
        fixture = ConnectionCoordinatorTest.Fixture(saved)
        coordinator = fixture.coordinator { key ->
            when {
                !locked -> null
                key == "EVEN_EMULATOR_WS_URL" -> "ws://127.0.0.1:9000/"
                key == "EVEN_EMULATOR_TOKEN" -> "build-token"
                else -> null
            }
        }
        val activity = app.activity
        app.setContent { MaterialTheme { activity.ExampleApp(coordinator) } }
        app.waitUntil(10_000) { coordinator.state.value.loaded && LocalBridgeRegistry.active != null }
        original = checkNotNull(LocalBridgeRegistry.active)
        node("open-/connection").performClick()
        node("screen-/connection").assertIsDisplayed()
    }

    private fun node(tag: String) = app.onNodeWithTag(tag)
    private fun socket(): ConnectionCoordinatorTest.Socket {
        var next: ConnectionCoordinatorTest.Socket? = null
        app.waitUntil(5_000) { next = fixture.probes.tryReceive().getOrNull(); next != null }
        return checkNotNull(next)
    }

    private fun waitForReplacement() {
        app.waitUntil(5_000) { LocalBridgeRegistry.active?.let { it !== original } == true }
        app.waitForIdle()
    }

    @Test fun followsReResolvedAddressAndOnlyReplacesTheSessionAfterProbeSuccess() {
        mount()
        app.runOnIdle { fixture.resolve("192.168.1.20") }
        node("connection-discovered-0").performClick()
        node("bridge-url").assertTextContains("ws://192.168.1.20:47811/emu")
        app.runOnIdle { fixture.resolve("192.168.1.21") }
        node("bridge-url").assertTextContains("ws://192.168.1.21:47811/emu")
        node("bridge-token").performTextReplacement("abcd-2345")
        node("use-emulator").performClick()
        val pending = socket()
        assertEquals("ws://192.168.1.21:47811/emu", pending.url)
        assertSame(original, LocalBridgeRegistry.active)
        assertNull(fixture.saved)
        pending.accept()
        waitForReplacement()
        node("screen-/more/devices").assertIsDisplayed()
        node("connection-kind").assertTextEquals("Firmware emulator")
        assertEquals(ConnectionTarget.Emulator(pending.url, "ABCD2345", "studio", ConnectionEmulatorSource.MDNS),
            decodeUserTarget(fixture.saved))
    }

    @Test fun lostAdvertisementBlocksTheProbeUntilTheSelectedServiceReturns() {
        mount()
        app.runOnIdle { fixture.resolve("192.168.1.20") }
        node("connection-discovered-0").performClick()
        node("bridge-token").performTextReplacement("abcd-2345")
        node("use-emulator").assertIsEnabled()
        app.runOnIdle { fixture.lose() }
        node("connection-discovered-0").assertDoesNotExist()
        node("use-emulator").assertIsNotEnabled()
        app.onNodeWithText("Emulator no longer available.", substring = true).assertExists()
        assertTrue(fixture.probes.tryReceive().isFailure)
        assertSame(original, LocalBridgeRegistry.active)
        app.runOnIdle { fixture.resolve("192.168.1.22") }
        node("bridge-url").assertTextContains("ws://192.168.1.22:47811/emu")
        node("use-emulator").assertIsEnabled().performClick()
        val probe = socket()
        assertEquals("ws://192.168.1.22:47811/emu", probe.url)
        probe.accept()
        waitForReplacement()
        assertEquals(1, fixture.writes)
    }

    @Test fun manualEditStopsTrackingTheAdvertisementEvenWhenItChangesAgain() {
        mount()
        app.runOnIdle { fixture.resolve("192.168.1.20") }
        node("connection-discovered-0").performClick()
        node("bridge-url").performTextReplacement("127.0.0.1:47811")
        app.runOnIdle { fixture.resolve("192.168.1.21") }
        node("bridge-url").assertTextContains("127.0.0.1:47811")
    }

    @Test fun restoredSelectionCanReturnToBluetooth() {
        mount(manual)
        node("bridge-url").assertTextContains(manual.url)
        val password = node("bridge-token").fetchSemanticsNode().config
        assertTrue(password.contains(SemanticsProperties.Password))
        node("use-emulator").assertIsEnabled()
        node("connection-use-hardware").performClick()
        waitForReplacement()
        node("connection-kind").assertTextEquals("Bluetooth")
        assertEquals(ConnectionTarget.Hardware, decodeUserTarget(fixture.saved))
    }

    private fun cancelVia(target: String) {
        mount(manual)
        node("bridge-url").performTextReplacement("10.0.0.9:47811")
        node("use-emulator").performClick()
        val pending = socket()
        node("connection-use-hardware").assertIsNotEnabled()
        node(target).performClick()
        app.waitUntil(5_000) { pending.closed }
        pending.accept()
        app.waitForIdle()
        assertEquals(manual, coordinator.state.value.target)
        assertEquals(0, fixture.writes)
        assertSame(original, LocalBridgeRegistry.active)
    }

    @Test fun closingCancelsAnOpenProbe() = cancelVia("navigate-up")
    @Test fun switchingTabCancelsAnOpenProbe() = cancelVia("tab-/more")

    @Test fun rejectionRemainsVisibleOnTheFormAndKeepsThePreviousSession() {
        mount()
        node("bridge-url").performTextReplacement("127.0.0.1:47811")
        node("bridge-token").performTextReplacement("ABCD2345")
        node("use-emulator").performClick()
        socket().events.failed(401)
        app.waitUntil(5_000) { coordinator.state.value.error != null }
        node("connection-probe-status").assertTextEquals("The bridge rejected the pairing code.")
        node("screen-/connection").assertIsDisplayed()
        assertEquals(0, fixture.writes)
        assertSame(original, LocalBridgeRegistry.active)
    }

    @Test fun secureWriteFailureWarnsButKeepsTheNewSelection() {
        mount(manual)
        fixture.failSave = true
        node("connection-use-hardware").performClick()
        waitForReplacement()
        node("connection-probe-status").assertTextContains("Could not securely save", substring = true)
        assertEquals(manual, decodeUserTarget(fixture.saved))
        node("navigate-up").performClick()
        node("connection-kind").assertTextEquals("Bluetooth")
    }

    @Test fun fixedBuildHasNoChoicesAndClosingReturnsToDevices() {
        mount(manual, locked = true)
        node("connection-locked").assertIsDisplayed()
        for (id in listOf("use-emulator", "connection-use-hardware", "bridge-token", "bridge-url")) {
            node(id).assertDoesNotExist()
        }
        assertFalse(coordinator.state.value.discovering)
        node("connection-close").performClick()
        node("connection-kind").assertTextEquals("Firmware emulator")
        assertSame(original, LocalBridgeRegistry.active)
        assertEquals(0, fixture.writes)
    }
}
