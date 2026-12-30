package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.FirmwareRequest
import dev.h82.evenrealities.bindings.FirmwareRequestException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

/** Explicit opt-in downloads pinned official firmware into a private temporary cache. */
class FirmwareRealSourceTest {
    @Test fun officialPinnedG2SourceIsVerifiedThenReadFromCache() = runBlocking {
        assumeTrue("Official firmware download not requested", System.getenv("EVEN_TEST_REAL_FIRMWARE") == "1")
        val root = Files.createTempDirectory("even-firmware-private-test").toFile()
        try {
            FirmwareRequest(root.absolutePath, DeviceRole.G2_RIGHT, "2.5.1.12").use { request ->
                val fetched = withTimeout(180_000) { prepareOfficialFirmware(request) }
                assertFalse(fetched.fromCache); assertEquals(4_627_169, fetched.files.bundle.size)
                val verified = request.verifiedFiles()
                assertEquals("2.5.1.12", verified.version)
                val file = verified.files.single()
                assertEquals("bundle.bin", file.name)
                val path = java.io.File(java.net.URI(file.uri)).canonicalFile
                assertTrue(path.toPath().startsWith(root.canonicalFile.toPath()))
                assertEquals(4_627_169uL, file.size)
                assertArrayEquals(fetched.files.bundle, path.readBytes())
            }
            FirmwareRequest(root.absolutePath, DeviceRole.G2_RIGHT, "2.5.1.12").use { request ->
                val cached = withTimeout(30_000) { prepareOfficialFirmware(request) }
                assertTrue(cached.fromCache); assertEquals(4_627_169, cached.files.bundle.size)
            }
            val snapshot = root.resolve("sources/g2").walkTopDown().filter { it.isFile }.single()
            java.io.RandomAccessFile(snapshot, "rw").use { file ->
                val first = file.readUnsignedByte(); file.seek(0); file.write(first xor 1)
            }
            FirmwareRequest(root.absolutePath, DeviceRole.G2_RIGHT, "2.5.1.12").use { request ->
                val offlineFailure = runCatching { prepareOfflineFirmware(request) }.exceptionOrNull()
                assertTrue(offlineFailure is FirmwareRequestException.OfflineInvalid)
                val repaired = withTimeout(180_000) { prepareOfficialFirmware(request) }
                assertFalse(repaired.fromCache); assertEquals(4_627_169, repaired.files.bundle.size)
                assertEquals(4_627_169, prepareOfflineFirmware(request).bundle.size)
            }
        } finally { root.deleteRecursively() }
        Unit
    }
    @Test fun officialPinnedR1SourcesAreVerifiedExtractedAndReadFromCache() = runBlocking {
        assumeTrue("Official firmware download not requested", System.getenv("EVEN_TEST_REAL_FIRMWARE") == "1")
        val root = Files.createTempDirectory("even-r1-firmware-private-test").toFile()
        try {
            for ((version, expected) in listOf("2.5.1.0007" to 624_852, "2.5.0.0005" to 619_252)) {
                FirmwareRequest(root.absolutePath, DeviceRole.R1, version).use { request ->
                    val fetched = withTimeout(180_000) { prepareOfficialFirmware(request) }
                    assertFalse(fetched.fromCache); assertEquals(expected, fetched.files.application.size); assertEquals(141, fetched.files.initPacket.size)
                    val verified = request.verifiedFiles()
                    assertEquals(version, verified.version)
                    val files = verified.files.associateBy { it.name }
                    assertEquals(setOf("application.bin", "application.dat"), files.keys)
                    val application = java.io.File(java.net.URI(requireNotNull(files["application.bin"]).uri)).canonicalFile
                    val init = java.io.File(java.net.URI(requireNotNull(files["application.dat"]).uri)).canonicalFile
                    assertTrue(application.toPath().startsWith(root.canonicalFile.toPath())); assertTrue(init.toPath().startsWith(root.canonicalFile.toPath()))
                    assertArrayEquals(fetched.files.application, application.readBytes()); assertArrayEquals(fetched.files.initPacket, init.readBytes())
                }
                FirmwareRequest(root.absolutePath, DeviceRole.R1, version).use { request ->
                    val cached = withTimeout(30_000) { prepareOfficialFirmware(request) }
                    assertTrue(cached.fromCache); assertEquals(expected, cached.files.application.size); assertEquals(141, cached.files.initPacket.size)
                }
            }
        } finally { root.deleteRecursively() }
        Unit
    }
}
