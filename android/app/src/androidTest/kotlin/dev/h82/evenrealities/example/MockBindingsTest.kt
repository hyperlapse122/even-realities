package dev.h82.evenrealities.example

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.h82.evenrealities.bindings.*
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MockBindingsTest {
    @Test fun originalTranslationQuicklistAndBriefing() {
        assertEquals("今日の天気はどうですか", mockTranslate("How is the weather today?", "ja"))
        assertEquals("[Mock KO] hello", mockTranslate(" hello ", "ko"))
        assertEquals("No tasks.", mockQuicklistText(emptyList()))
        assertEquals("☑ Task one\n☐ Task two", mockQuicklistText(listOf(MockQuickItem("Task one", true), MockQuickItem("Task two", false))))
        val weather = MockWeather("Seoul", "Sunny", 22)
        assertEquals("Seoul Sunny 22°C\nNo events today.", mockBriefingText(weather, emptyList()))
    }
}
