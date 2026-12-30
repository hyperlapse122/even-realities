package dev.h82.evenrealities.example

import org.junit.Assert.*
import org.junit.Test

class ConversationHistoryTest {
    @Test fun completedTurnsPersistRestoreAndDelete() {
        var data = "[]"
        val history = ConversationHistory({ data = it }, data)
        val turn = history.add(" hello ", " answer ", 12000)
        assertEquals(12L, turn.createdAt); assertEquals("hello", turn.question)
        val restored = ConversationHistory({ data = it }, data)
        assertEquals(listOf(turn), restored.snapshot())
        restored.delete(turn.id); assertTrue(ConversationHistory({}, data).snapshot().isEmpty())
        assertTrue(ConversationHistory({ data = it }, data).add("next", "answer", 13000).id > turn.id)
    }
    @Test fun onlyMostRecentHundredAndBlankInputRejected() {
        var data = "[]"; val history = ConversationHistory({ data = it })
        repeat(105) { history.add("q$it", "a$it", it.toLong() * 1000) }
        assertEquals(100, history.snapshot().size); assertEquals("q5", history.snapshot().first().question)
        assertEquals(100, ConversationHistory({}, data).requestRecords().length())
        assertThrows(IllegalArgumentException::class.java) { history.add(" ", "answer", 0) }
        assertEquals(emptyList<ConversationTurn>(), ConversationHistory({}, "invalid").snapshot())
    }
}
