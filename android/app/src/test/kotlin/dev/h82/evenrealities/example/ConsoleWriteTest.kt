package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.DeviceRole
import org.junit.Assert.assertEquals
import org.junit.Test

class ConsoleWriteTest {
    @Test fun roleSelectionChangesOnlyTheDefaultCharacteristic() {
        val right = consoleDefaultCharacteristic(DeviceRole.G2_RIGHT)
        val ring = consoleDefaultCharacteristic(DeviceRole.R1)
        assertEquals(ring, consoleCharacteristicForRoleChange(DeviceRole.G2_RIGHT, DeviceRole.R1, right.uppercase()))
        assertEquals(right, consoleCharacteristicForRoleChange(DeviceRole.R1, DeviceRole.G2_LEFT, ring))
        assertEquals("custom", consoleCharacteristicForRoleChange(DeviceRole.G2_RIGHT, DeviceRole.R1, "custom"))
    }
    @Test fun errorsAreActionableAndDoNotEchoUntrustedInput() {
        assertEquals("The write exceeds the connection MTU.", consoleWriteError("write_too_large"))
        assertEquals("The write failed. Check the connection and retry.", consoleWriteError("untrusted secret"))
    }
}
