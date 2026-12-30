package dev.h82.evenrealities.consumer

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.h82.evenrealities.testing.EmulatorControl
import dev.h82.evenrealities.bindings.R1FirmwareTransfer
import dev.h82.evenrealities.bindings.SdkException
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TestingArtifactTest {
    @Test fun testOnlyControlRejectsAnEmptyMethod() {
        val control = EmulatorControl("http://127.0.0.1:1", "unused")
        assertThrows(IllegalArgumentException::class.java) { control.command("") }
    }
    @Test fun rejectsInvalidR1FirmwareBytes() {
        assertThrows(SdkException.InvalidInput::class.java) {
            R1FirmwareTransfer("2.5.1.0007", byteArrayOf(1, 2), byteArrayOf(3, 4))
        }
    }
}
