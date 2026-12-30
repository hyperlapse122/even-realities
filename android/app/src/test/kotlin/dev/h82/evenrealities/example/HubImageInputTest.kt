package dev.h82.evenrealities.example
import org.junit.Assert.*
import org.junit.Test
class HubImageInputTest {
    @Test fun samplesLargeImagesAndPreservesSmallOnes() {
        assertEquals(1, HubImageInput.sampleSize(8, 8))
        assertEquals(4, HubImageInput.sampleSize(4096, 4096))
        assertThrows(IllegalArgumentException::class.java) { HubImageInput.sampleSize(0, 5) }
    }
    @Test fun rawFixtureMatchesOriginalEightByEightCheckerboard() {
        val payload = HubImageInput.fixture(); val pixels = payload.getJSONArray("argb")
        assertEquals(64, pixels.length()); assertEquals(0xffe6e6e6L, pixels.getLong(0)); assertEquals(0xff202020L, pixels.getLong(1)); assertEquals(pixels.getLong(0), pixels.getLong(9))
    }
}
