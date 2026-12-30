package dev.h82.evenrealities.example

import org.junit.Assert.*
import org.junit.Test

class FileRequestTest {
    @Test fun validatesFileTypeAndDevicePath() {
        assertTrue(FileRequest.validPath("user/example.bin"))
        assertFalse(FileRequest.validPath("user/../secret"))
        assertFalse(FileRequest.validPath("é"))
        assertFalse(FileRequest.validPath("x".repeat(64)))
        assertEquals(0xffffffffL, FileRequest.type("4294967295"))
        assertNull(FileRequest.type("4294967296")); assertNull(FileRequest.type("-1"))
    }
    @Test fun readsBinaryAndEnforcesBound() {
        assertArrayEquals(byteArrayOf(0, -1, 42), FileRequest.read(byteArrayOf(0, -1, 42).inputStream()))
        assertThrows(IllegalArgumentException::class.java) { FileRequest.read(ByteArray(FileRequest.MAX_BYTES + 1).inputStream()) }
    }
}
