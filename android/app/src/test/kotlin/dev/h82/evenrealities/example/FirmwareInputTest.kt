package dev.h82.evenrealities.example

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class FirmwareInputTest {
    @Test fun preservesExactBytesAndRejectsShortAndLongInputs() {
        assertArrayEquals(byteArrayOf(1, 2, 3), FirmwareInput.read(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3))
        assertThrows(IllegalArgumentException::class.java) { FirmwareInput.read(ByteArrayInputStream(byteArrayOf(1)), 2) }
        assertThrows(IllegalArgumentException::class.java) { FirmwareInput.read(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 2) }
    }
    @Test fun cancellationStopsPreparationBeforeBytesCanBeSubmitted() {
        var checks = 0
        assertThrows(CancellationException::class.java) {
            FirmwareInput.read(ByteArrayInputStream(ByteArray(20_000)), 20_000) {
                if (++checks == 2) throw CancellationException("cancelled")
            }
        }
        assertEquals(2, checks)
    }
    @Test fun ioFailuresRemainFailures() {
        val input = object : java.io.InputStream() { override fun read(): Int = throw IOException("failed") }
        assertThrows(IOException::class.java) { FirmwareInput.read(input, 1) }
    }
}
