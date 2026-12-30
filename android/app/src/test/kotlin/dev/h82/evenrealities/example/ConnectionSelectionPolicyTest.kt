package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.ConnectionTarget
import org.junit.Assert.*
import org.junit.Test

class ConnectionSelectionPolicyTest {
    @Test fun emptyEnvironmentUsesPersistedOrHardware() {
        assertEquals(ConnectionTarget.Hardware, startupSelection(null) { "" }.target)
        val saved = dev.h82.evenrealities.bindings.encodeUserTarget(ConnectionTarget.Emulator("ws://localhost:47811/", "01234567", "Manual emulator", dev.h82.evenrealities.bindings.ConnectionEmulatorSource.MANUAL))
        assertTrue(startupSelection(saved) { null }.target is ConnectionTarget.Emulator)
    }
    @Test fun incompleteOverrideLocksInvalidAndNeverCreatesEitherFactory() {
        val selection = startupSelection(null) { if (it == "EVEN_EMULATOR_WS_URL") "ws://localhost:47811/" else null }
        assertTrue(selection.locked); assertTrue(selection.target is ConnectionTarget.Invalid)
        var calls = 0
        val result = createSelectedConnection(selection.target, { calls++; "hardware" }, { calls++; "emulator" })
        assertTrue(result is ConnectionFactoryResult.Failed); assertEquals(0, calls)
    }
    @Test fun validOverrideUsesOnlyEmulatorAndPreservesCredential() {
        val selection = startupSelection(null) { if (it == "EVEN_EMULATOR_WS_URL") "ws://localhost:47811/" else "01234567" }
        assertTrue(selection.locked)
        var hardware = 0; var emulator = 0
        val result = createSelectedConnection(selection.target, { hardware++; "hardware" }, { target -> emulator++; assertEquals("01234567", target.token); "emulator" })
        assertEquals(ConnectionFactoryResult.Ready("emulator"), result); assertEquals(0, hardware); assertEquals(1, emulator)
    }
    @Test fun factoryFailureDoesNotFallbackOrExposeSecrets() {
        var emulator = 0
        val result = createSelectedConnection(ConnectionTarget.Hardware, { error("private-token") }, { emulator++; "emulator" })
        assertEquals(ConnectionFactoryResult.Failed("Could not start Android Bluetooth."), result)
        assertEquals(0, emulator)
        val target = startupSelection(null) { if (it == "EVEN_EMULATOR_WS_URL") "ws://localhost:47811/" else "01234567" }.target
        var hardware = 0
        val emulatorFailure = createSelectedConnection(target, { hardware++; "hardware" }, { error("private-token") })
        assertEquals(ConnectionFactoryResult.Failed("Could not start emulator connection."), emulatorFailure)
        assertEquals(0, hardware)
        val locked = startupSelection(null) { throw SecurityException("private-token") }
        assertTrue(locked.locked); assertTrue(locked.target is ConnectionTarget.Invalid)
        assertFalse((locked.target as ConnectionTarget.Invalid).message.contains("private-token"))
    }
}
