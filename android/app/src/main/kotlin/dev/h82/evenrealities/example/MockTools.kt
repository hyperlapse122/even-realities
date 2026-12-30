package dev.h82.evenrealities.example


internal data class MockWeather(val city: String, val temperature: Int, val condition: String, val icon: Int)
internal data class MockEvent(val title: String, val time: String, val location: String)

/** Deterministic local examples matching the source app. These are not real translations. */
internal object MockTools {
    fun weather() = MockWeather("Seoul", 22, "Sunny", 1)
    fun events() = listOf(MockEvent("Design review", "10:00-11:00", "Meeting room A"), MockEvent("Lunch walk", "12:30-13:00", "Park"), MockEvent("Development meeting", "15:00-16:00", "Online"))
    fun weather(city: String, temperature: String, condition: String, icon: String): MockWeather {
        require(city.isNotBlank() && condition.isNotBlank()) { "Weather city and condition are required" }
        val number = temperature.toDoubleOrNull()
        require(number != null && number.isFinite() && number >= Int.MIN_VALUE && number <= Int.MAX_VALUE) { "Weather temperature must be a number" }
        val iconNumber = icon.toDoubleOrNull()?.takeIf { it.isFinite() && it >= Int.MIN_VALUE && it <= Int.MAX_VALUE }?.toInt() ?: 0
        return MockWeather(city.trim(), number.toInt(), condition.trim(), iconNumber)
    }
    fun event(title: String, time: String, location: String): MockEvent {
        require(title.isNotBlank()) { "Event title is required" }
        return MockEvent(title.trim(), time.trim(), location.trim())
    }
    fun clippedPage(title: String, body: String) = title.take(28) to body.take(420)
}
