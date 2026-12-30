package dev.h82.evenrealities.example
import org.junit.Assert.*
import org.junit.Test
class G2BundleInputTest {
    @Test fun acceptsOnlyPinnedBundleLengthBeforeSdkHashValidation() {
        assertThrows(IllegalArgumentException::class.java) { G2BundleInput.read(byteArrayOf(1).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { G2BundleInput.read(ByteArray(G2BundleInput.SIZE + 1).inputStream()) }
        assertEquals(G2BundleInput.SIZE, G2BundleInput.read(ByteArray(G2BundleInput.SIZE).inputStream()).size)
    }
}
