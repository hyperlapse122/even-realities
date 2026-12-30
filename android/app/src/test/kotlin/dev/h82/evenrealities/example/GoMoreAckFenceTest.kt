package dev.h82.evenrealities.example

import org.junit.Assert.assertEquals
import org.junit.Test

class GoMoreAckFenceTest {
    @Test fun savesOnlyMatchingSuccessfulRequestOnTheSameReadyRing() {
        val ticket = KeyActionTicket(5u, 100u, 42u, 1u, 0u, 12u)
        assertEquals(KeyAckDecision.WAIT, keyAckDecision(ticket, ticket, KeyAckPhase.PENDING, true))
        assertEquals(KeyAckDecision.SAVE, keyAckDecision(ticket, ticket, KeyAckPhase.SUCCEEDED, true))
        assertEquals(KeyAckDecision.ABORT, keyAckDecision(ticket, ticket, KeyAckPhase.OTHER, true))
        assertEquals(KeyAckDecision.ABORT, keyAckDecision(ticket, ticket, KeyAckPhase.SUCCEEDED, false))
        assertEquals(KeyAckDecision.ABORT, keyAckDecision(ticket, ticket.copy(generation = 6u), KeyAckPhase.SUCCEEDED, true))
        assertEquals(KeyAckDecision.ABORT, keyAckDecision(ticket, ticket.copy(attemptId = 101u), KeyAckPhase.SUCCEEDED, true))
        assertEquals(KeyAckDecision.ABORT, keyAckDecision(ticket, ticket.copy(serial = 43u), KeyAckPhase.SUCCEEDED, true))
        assertEquals(KeyAckDecision.ABORT, keyAckDecision(ticket, ticket.copy(sub = 13u), KeyAckPhase.SUCCEEDED, true))
    }
}
