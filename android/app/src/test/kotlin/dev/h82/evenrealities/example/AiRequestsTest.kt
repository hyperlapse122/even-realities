package dev.h82.evenrealities.example
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
class AiRequestsTest {
    @Test fun asksUseSelectedProviderAnswerAndWakeState() {
        val body = AiRequests.ask(42, true, false, "question", "provider answer", 8)
        assertEquals(42L, body.getLong("sessionId")); assertTrue(body.getBoolean("renode")); assertFalse(body.getBoolean("active"))
        assertEquals("provider answer", body.getString("answer")); assertEquals(8L, body.getLong("turnId"))
        assertThrows(IllegalArgumentException::class.java) { AiRequests.ask(0, false, true, "q", " ", 1) }
    }
    @Test fun historyPreservesRequestCorrelationAndRejectsBadBounds() {
        val body = AiRequests.history(3, true, true, 9, 2, 123, 20, JSONArray())
        assertEquals(9L, body.getLong("requestId")); assertEquals(2, body.getInt("direction")); assertTrue(body.has("records"))
        assertThrows(IllegalArgumentException::class.java) { AiRequests.history(1, false, true, -1, 1, 0, 20) }
        assertThrows(IllegalArgumentException::class.java) { AiRequests.base(0x1_0000_0000L, true, true) }
    }
}
