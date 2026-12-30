package dev.h82.evenrealities.example
import org.junit.Assert.*
import org.junit.Test
class AiSessionStateTest {
    @Test fun wakeExitAndStaleGeneration() {
        val model = AiSessionState(); model.bind(4u)
        assertTrue(model.apply(4u, """{"sessionId":42,"ctrl":{"status":1,"errorCode":0}}""").active)
        assertEquals(42L, model.view.sessionId)
        model.apply(4u, """{"config":{"voiceSwitch":0}}"""); assertEquals(true, model.view.voiceEnabled)
        model.apply(4u, """{"config":{"voiceSwitch":1}}"""); assertEquals(false, model.view.voiceEnabled)
        model.bind(5u); assertFalse(model.view.active)
        model.apply(4u, """{"ctrl":{"status":1}}"""); assertFalse(model.view.active)
        model.apply(5u, """{"ctrl":{"status":1}}"""); assertTrue(model.view.active)
        model.disconnected("connection lost"); assertFalse(model.view.active); assertEquals("connection lost", model.view.error)
        model.apply(5u, """{"ctrl":{"status":1}}"""); model.apply(5u, """{"ctrl":{"status":3}}"""); assertFalse(model.view.active)
    }
    @Test fun streamsChunksAndIgnoresUnmatchedHistory() {
        val model = AiSessionState(); model.bind(9u)
        model.apply(9u, """{"reply":{"turnId":1,"cmdCnt":0,"text":"hel"}}""")
        model.apply(9u, """{"reply":{"turnId":1,"cmdCnt":1,"text":"lo","fTextEnd":1}}""")
        assertEquals("hello", model.view.answer)
        model.markLocalTurn(99)
        model.apply(9u, """{"reply":{"turnId":99,"cmdCnt":0,"text":"echo"}}""")
        assertEquals("hello", model.view.answer)
        model.apply(9u, """{"reply":{"turnId":2,"cmdCnt":1,"text":"new"}}""")
        assertEquals("new", model.view.answer)
        model.registerHistory(3, 1)
        model.apply(9u, """{"history":{"pageItem":{"requestId":4,"direction":1}}}""")
        assertTrue(model.view.historyRecords.isEmpty())
        model.apply(9u, """{"history":{"pageItem":{"requestId":3,"direction":1}}}""")
        assertEquals(1, model.view.historyRecords.size)
        model.apply(9u, """{"history":{"pageEnd":{"requestId":3,"direction":1,"status":2}}}""")
        assertEquals("History error 2", model.view.error)
    }
    @Test fun pendingHistoryTimesOutAndIgnoresLateResponse() {
        val model = AiSessionState(); model.bind(2u); model.registerHistory(1, 2)
        assertTrue(model.expireHistory(1)); assertFalse(model.expireHistory(1))
        model.apply(2u, """{"history":{"pageItem":{"requestId":1,"direction":2}}}""")
        assertTrue(model.view.historyRecords.isEmpty()); assertEquals("History request timed out", model.view.error)
    }
}
