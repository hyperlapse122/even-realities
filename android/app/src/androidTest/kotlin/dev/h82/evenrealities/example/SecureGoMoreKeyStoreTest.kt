package dev.h82.evenrealities.example

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

@RunWith(AndroidJUnit4::class)
class SecureGoMoreKeyStoreTest {
    @Test fun encryptedKeyIsBoundToIdentityAndRestoresWithoutPlaintextOnDisk() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = System.nanoTime().toString()
        val directory = File(context.noBackupFilesDir, "key-test-$suffix").apply { mkdirs() }
        val alias = "dev.h82.evenrealities.test.$suffix"
        try {
            val store = SecureGoMoreKeyStore(directory, alias)
            val key = "A".repeat(64)
            store.save("renode:r1", key)
            val data = directory.listFiles()!!.single().readBytes()
            assertFalse(data.toString(Charsets.ISO_8859_1).contains(key))
            assertEquals(key, SecureGoMoreKeyStore(directory, alias).load("renode:r1"))
            assertNull(store.load("hardware:r1"))
            assertTrue(runCatching { store.save("renode:r1", "short") }.isFailure)
            assertEquals(key, store.load("renode:r1"))
        } finally {
            directory.deleteRecursively()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }
}
