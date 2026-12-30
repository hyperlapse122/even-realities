package dev.h82.evenrealities.example

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch

class SessionSlotTest {
    private val order: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Test fun theNextSessionOpensOnlyAfterThePreviousOneCloses() = runBlocking {
        val closing = CountDownLatch(1); val mayClose = CountDownLatch(1)
        val replacing = launch(Dispatchers.Default) {
            SessionSlot().replace({ AutoCloseable { closing.countDown(); mayClose.await(); order += "closed" } }) { order += "opened" }
        }
        closing.await()
        assertEquals(emptyList<String>(), order.toList())
        mayClose.countDown(); withTimeout(5_000) { replacing.join() }
        assertEquals(listOf("closed", "opened"), order.toList())
    }

    @Test fun aFailedCloseDoesNotBlockTheNextSession() = runBlocking {
        withTimeout(5_000) { SessionSlot().replace({ AutoCloseable { throw IllegalStateException("boom") } }) { order += "opened" } }
        assertEquals(listOf("opened"), order.toList())
    }

    @Test fun aHungCloseReleasesTheNextSessionOnlyAtTheLimit() = runBlocking {
        val hung = CountDownLatch(1)
        try {
            val started = System.nanoTime()
            withTimeout(5_000) { SessionSlot(limitMs = 300).replace({ AutoCloseable { hung.await() } }) { order += "opened" } }
            assertEquals(listOf("opened"), order.toList())
            assertTrue("opened before the limit", System.nanoTime() - started >= 300_000_000)
        } finally { hung.countDown() }
    }

    @Test fun twoReplacementsNeverOverlap() = runBlocking {
        val slot = SessionSlot(); var live = 0; var most = 0
        List(8) { launch(Dispatchers.Default) {
            slot.replace({ if (live > 0) AutoCloseable { live-- } else null }) { live++; most = maxOf(most, live) }
        } }.joinAll()
        assertEquals(1, most); assertEquals(1, live)
    }
}
