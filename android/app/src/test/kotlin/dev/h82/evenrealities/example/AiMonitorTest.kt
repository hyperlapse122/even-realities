package dev.h82.evenrealities.example

import org.junit.Assert.*
import org.junit.Test

class AiMonitorTest {
    private val monitor = AiMonitor(ConversationHistory({}))

    private fun wake() {
        monitor.linkChanged(4u, ready = true, error = null)
        monitor.received(4u, """{"commandId":1,"sessionId":77,"ctrl":{"status":1}}""")
    }

    @Test fun wakeSurvivesLaterLinkUpdates() {
        wake()
        monitor.linkChanged(4u, ready = true, error = null)
        assertTrue(monitor.view.active)
        assertEquals(77, monitor.view.sessionId)
    }

    @Test fun endingOnTheGlassesDropsTheUnansweredTurn() {
        wake()
        monitor.pendingTurn = 9
        val before = monitor.endedSessions
        monitor.received(4u, """{"commandId":1,"sessionId":77,"ctrl":{"status":3}}""")
        assertFalse(monitor.view.active)
        assertNull(monitor.pendingTurn)
        assertNotEquals(before, monitor.endedSessions)
    }

    @Test fun lostLinkEndsTheSessionAndKeepsTheReason() {
        wake()
        monitor.linkChanged(4u, ready = false, error = "Link lost")
        assertFalse(monitor.view.active)
        assertEquals("Link lost", monitor.view.error)
    }

    @Test fun anotherConnectionCannotEndTheSessionOrAskForHistory() {
        wake()
        assertNull(monitor.received(3u, """{"sessionId":77,"ctrl":{"status":3},"history":{"pageRequest":{"requestId":1}}}"""))
        assertTrue(monitor.view.active)
    }

    @Test fun finalReplyFragmentCompletesTheTurn() {
        wake()
        monitor.pendingTurn = 9
        monitor.received(4u, """{"sessionId":77,"reply":{"turnId":9,"text":"a","fTextEnd":0}}""")
        assertEquals(9L, monitor.pendingTurn)
        monitor.received(4u, """{"sessionId":77,"reply":{"turnId":9,"text":"b","fTextEnd":1}}""")
        assertNull(monitor.pendingTurn)
    }
}
