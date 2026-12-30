package dev.h82.evenrealities.example

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.h82.evenrealities.bindings.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RawHealthFilesTest {
    @Test fun sharedStorageClearsPrivateRawAndLeavesSeparateCopies() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "raw-health-${System.nanoTime()}").apply { mkdirs() }
        try {
            val frame = GoMoreFrame(1_700_000_000_000L, 2, 1, 2, 0, "heartRate", "12:34", "bpm=77", listOf(GoMoreValue("bpm", 77)), "AABB")
            val external = File(directory, "user-selected-copy.tsv").apply { writeText("shared copy") }
            AppStorage(directory.absolutePath).use { storage ->
                storage.initializeHealth(HealthSource.RENODE); storage.initializeHealth(HealthSource.HARDWARE)
                storage.appendHealth(HealthSource.RENODE, frame); storage.appendHealth(HealthSource.HARDWARE, frame)
                assertNotNull(storage.exportHealth(HealthSource.RENODE)); assertNotNull(storage.exportHealth(HealthSource.HARDWARE))
                storage.writeDocument(AppDocument.HEALTH_READY, "{\"ok\":true}")
                storage.clearHealth(HealthSource.RENODE)
                assertEquals(0u, storage.healthCount(HealthSource.RENODE)); assertEquals(1u, storage.healthCount(HealthSource.HARDWARE))
            }
            assertFalse(File(directory, "go_more_raw.renode.tsv").exists())
            assertFalse(File(directory, "go_more_raw_export.renode.tsv").exists())
            assertTrue(File(directory, "health_ready.json").exists()); assertEquals("shared copy", external.readText())
        } finally { directory.deleteRecursively() }
    }
}
