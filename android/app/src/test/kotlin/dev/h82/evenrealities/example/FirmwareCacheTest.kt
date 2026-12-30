package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.FirmwareRequest
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class FirmwareCacheTest {
    @Test fun cacheMissAndInvalidImportDoNotPublishFirmware() {
        val root = Files.createTempDirectory("firmware-cache-test").toFile()
        try {
            FirmwareRequest(root.absolutePath, DeviceRole.G2_RIGHT, "2.5.1.12").use { request ->
                assertNull(request.readCache())
                assertTrue(request.sourceUrl().startsWith("https://"))
                assertEquals(4_627_169uL, request.sourceSize())
                assertThrows(Exception::class.java) { request.importSource(byteArrayOf(1, 2, 3)) }
                assertNull(request.readCache())
            }
        } finally { root.deleteRecursively() }
    }
    @Test fun cancellationIsPermanentAndDoesNotStartAnyNetwork() {
        val root = Files.createTempDirectory("firmware-cache-cancel-test").toFile()
        try {
            FirmwareRequest(root.absolutePath, DeviceRole.R1, "2.5.1.0007").use { request ->
                request.cancel()
                assertThrows(Exception::class.java) { request.readCache() }
                assertFalse(root.listFiles().orEmpty().any())
            }
        } finally { root.deleteRecursively() }
    }
}
