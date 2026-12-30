package dev.h82.evenrealities.example

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*

class HealthClearFenceTest {
    @Test fun clearRejectsFrameCapturedBeforeReadCompletes() {
        val fence = HealthClearFence()
        val queuedBeforeRead = fence.capture()
        fence.clear()
        assertFalse(fence.accepts(queuedBeforeRead))
        assertTrue(fence.accepts(fence.capture()))
    }
    @Test fun framesCapturedDuringReadRemainEligibleWithoutClear() {
        val fence = HealthClearFence()
        val first = fence.capture()
        val second = fence.capture()
        assertTrue(fence.accepts(first))
        assertTrue(fence.accepts(second))
    }
    @Test fun pendingFrameWaitsForLoadingAndClearPreventsReappearance() = runBlocking {
        val fence = HealthClearFence()
        val readFinished = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val records = mutableListOf("existing")
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            val captured = fence.capture()
            entered.complete(Unit)
            readFinished.await()
            if (fence.accepts(captured)) records += "pending"
        }
        entered.await()
        fence.clear()
        readFinished.complete(Unit)
        records.clear()
        pending.join()
        assertTrue(records.isEmpty())
    }
    @Test fun pendingFrameIsMergedAfterLoadingWhenNoClearOccurs() = runBlocking {
        val fence = HealthClearFence()
        val readFinished = CompletableDeferred<Unit>()
        val records = mutableListOf("existing")
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            val captured = fence.capture()
            readFinished.await()
            if (fence.accepts(captured)) records += "pending"
        }
        assertEquals(listOf("existing"), records)
        readFinished.complete(Unit)
        pending.join()
        assertEquals(listOf("existing", "pending"), records)
    }
}
