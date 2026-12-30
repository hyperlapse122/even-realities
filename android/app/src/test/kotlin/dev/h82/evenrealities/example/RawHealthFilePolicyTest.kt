package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class RawHealthFilePolicyTest {
    @Test fun sharedStorageRestoresExportsAndClearsOnlyCurrentSource() {
        val directory = Files.createTempDirectory("even-health-").toFile()
        try {
            val external = directory.resolve("user-selected-copy.tsv").apply { writeText("shared copy") }
            val frame = GoMoreFrame(1_700_000_000_000L, 2, 1, 2, 0, "heartRate", "12:34", "bpm=77", listOf(GoMoreValue("bpm", 77)), "AABB")
            AppStorage(directory.absolutePath).use { storage ->
                storage.initializeHealth(HealthSource.RENODE); storage.initializeHealth(HealthSource.HARDWARE)
                storage.appendHealth(HealthSource.RENODE, frame); storage.appendHealth(HealthSource.HARDWARE, frame)
                assertEquals(1u, storage.healthCount(HealthSource.RENODE))
                assertTrue(storage.exportHealth(HealthSource.RENODE)!!.text.contains("bpm=77"))
                assertNotNull(storage.exportHealth(HealthSource.HARDWARE))
                storage.writeDocument(AppDocument.HEALTH_READY, "{\"ok\":true}")
                storage.clearHealth(HealthSource.RENODE)
                assertEquals(0u, storage.healthCount(HealthSource.RENODE))
                assertNull(storage.exportHealth(HealthSource.RENODE))
            }
            assertFalse(directory.resolve("go_more_raw.renode.tsv").exists())
            assertFalse(directory.resolve("go_more_raw_export.renode.tsv").exists())
            assertTrue(directory.resolve("go_more_raw.hardware.tsv").exists())
            assertTrue(directory.resolve("go_more_raw_export.hardware.tsv").exists())
            assertTrue(directory.resolve("health_ready.json").exists()); assertEquals("shared copy", external.readText())
            AppStorage(directory.absolutePath).use { restored ->
                restored.initializeHealth(HealthSource.RENODE); restored.initializeHealth(HealthSource.HARDWARE)
                assertEquals(0u, restored.healthCount(HealthSource.RENODE)); assertEquals(1u, restored.healthCount(HealthSource.HARDWARE))
            }
        } finally { directory.deleteRecursively() }
    }
}
