package dev.h82.evenrealities.example

import org.junit.Assert.*
import org.junit.Test

class MockToolsTest {
    @Test fun weatherAndEventsValidateAndNormalize() {
        assertThrows(IllegalArgumentException::class.java) { MockTools.weather(" ", "20", "Clear", "1") }
        assertThrows(IllegalArgumentException::class.java) { MockTools.weather("Busan", "NaN", "Rain", "1") }
        assertEquals(MockWeather("Busan", 23, "Rain", 2), MockTools.weather("  Busan ", "23.9", " Rain ", "2.8"))
        assertThrows(IllegalArgumentException::class.java) { MockTools.event(" ", "10:00", "Room") }
        assertEquals(MockEvent("Review", "10:00", "Room A"), MockTools.event(" Review ", " 10:00 ", " Room A "))
    }
    @Test fun textSentToGlassesIsBounded() {
        val (title, body) = MockTools.clippedPage("x".repeat(29), "y".repeat(421))
        assertEquals(28, title.length); assertEquals(420, body.length)
    }
}
