package dev.h82.evenrealities

import dev.h82.evenrealities.bindings.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

private const val CONTROL = "8ec90001-f315-4f60-9fb8-838830daea50"
private const val BUTTONLESS = "8ec90003-f315-4f60-9fb8-838830daea50"

private class FakeTransfer(private val responseTimeoutMs: ULong? = null) : R1FirmwareTransfer(NoHandle) {
    var sent = false
    var completed = false
    var cancelled = false
    var noticeEmitted = false
    private var deadline: ULong? = null
    private var timedOut = false
    override fun nextWrite(nowMs: ULong): R1DfuWrite? {
        if (!completed && deadline?.let { nowMs >= it } == true) timedOut = true
        if (sent) return null
        sent = true
        return R1DfuWrite(1u, CONTROL, byteArrayOf(2), true)
    }
    override fun writeCompleted(ticket: ULong, error: String?, nowMs: ULong): Boolean {
        deadline = responseTimeoutMs?.let { nowMs + it }
        return true
    }
    override fun notification(bytes: ByteArray, nowMs: ULong): Boolean {
        completed = bytes.contentEquals(byteArrayOf(0x60, 2, 1))
        return completed
    }
    override fun progress(): R1DfuProgress {
        val phase = when {
            timedOut -> R1DfuPhase.FAILED
            cancelled -> R1DfuPhase.CANCELLED
            completed -> R1DfuPhase.COMPLETE
            else -> R1DfuPhase.CONFIGURE
        }
        return R1DfuProgress(phase, false, if (completed) 1u else 0u, 1u, 0u, 0u, deadline,
            if (timedOut) "R1 response timeout" else null, null)
    }
    override fun drainEvents(): List<R1DfuEvent> = emptyList()
    override fun drainNotices(): List<R1DfuNotice> = if (noticeEmitted) emptyList() else listOf(R1DfuNotice(R1DfuNoticeKind.RESUME, "R1_DFU_RESUME", "Resuming", 1u)).also { noticeEmitted = true }
    override fun cancel() { cancelled = true }
}
private class DfuTransport(
    private val buttonless: CharacteristicPresence,
    private val earlyDisconnect: Boolean = false,
    private val suppressReply: Boolean = false,
    private val connectFailure: String? = null,
    private val subscribeFailure: String? = null,
) : GattTransport {
    lateinit var listener: GattTransport.Listener
    var generation = 0uL
    var connects = 0
    var writes = 0
    var disconnects = 0
    val transferWrite = CompletableDeferred<Unit>()
    val calls = mutableListOf<String>()
    override fun startScan(listener: GattTransport.Listener) = Unit
    override fun stopScan() = Unit
    override fun connect(id: String, generation: ULong, listener: GattTransport.Listener) {
        connects++
        calls += "connect"
        this.listener = listener
        this.generation = generation
        if (connectFailure != null && connects == 1) listener.disconnected(id, generation, connectFailure)
        else listener.connected(id, generation, 247)
    }
    override fun characteristicPresence(id: String, characteristic: String) =
        if (characteristic == BUTTONLESS && connects == 1) buttonless else CharacteristicPresence.PRESENT
    override fun disconnect(id: String) {
        disconnects++
        calls += "disconnect"
        listener.disconnected(id, generation, null)
    }
    override fun subscribe(id: String, characteristic: String) {
        calls += "subscribe:$characteristic"
        listener.subscribed(id, generation, if (characteristic == BUTTONLESS) subscribeFailure else null)
    }
    override fun write(id: String, characteristic: String, value: ByteArray, withResponse: Boolean) {
        writes++
        calls += "write:$characteristic"
        if (earlyDisconnect && connects == 1) listener.disconnected(id, generation, null)
        listener.wrote(id, generation, null)
        if (characteristic == CONTROL) {
            if (!suppressReply) listener.notification(id, generation, characteristic, byteArrayOf(0x60, 2, 1))
            transferWrite.complete(Unit)
        }
    }
    override fun close() = Unit
}
class R1FirmwareUpdaterTest {
    @Test fun absentButtonlessFallsBackAndDrivesTransfer() = runBlocking {
        val transport = DfuTransport(CharacteristicPresence.ABSENT); val transfer = FakeTransfer(); var disconnected = false
        val update = R1FirmwareUpdater(transport, { disconnected = true }, { _, _, _ -> transfer })
        try {
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            val state = withTimeout(3000) { update.status.first { it.stage == "Complete" || it.stage == "Failed" } }
            assertEquals(state.error, "Complete", state.stage); assertTrue(disconnected)
            assertEquals("R1_DFU_RESUME", state.notices.single().label)
            assertEquals(2, transport.connects); assertEquals(1, transport.writes); assertTrue(transfer.completed)
        } finally { update.close() }
    }
    @Test fun unknownButtonlessDoesNotTriggerFallback() = runBlocking {
        val transport = DfuTransport(CharacteristicPresence.UNKNOWN)
        val update = R1FirmwareUpdater(transport, {}, { _, _, _ -> FakeTransfer() })
        try {
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            val state = withTimeout(3000) { update.status.first { it.stage == "Failed" } }
            assertTrue(state.error!!.contains("unavailable or unknown")); assertEquals(1, transport.connects); assertEquals(0, transport.writes)
        } finally { update.close() }
    }
    @Test fun earlyButtonlessDisconnectFencesLateWriteAndReachesBootloader() = runBlocking {
        val transport = DfuTransport(CharacteristicPresence.PRESENT, earlyDisconnect = true)
        val update = R1FirmwareUpdater(transport, {}, { _, _, _ -> FakeTransfer() })
        try {
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            val state = withTimeout(3000) { update.status.first { it.stage == "Complete" || it.stage == "Failed" } }
            assertEquals(state.error, "Complete", state.stage); assertEquals(2, transport.connects); assertEquals(2, transport.writes)
            assertTrue(transport.calls.indexOf("subscribe:$BUTTONLESS") in 0 until transport.calls.indexOf("write:$BUTTONLESS"))
            assertTrue(transport.calls.indexOf("subscribe:$CONTROL") in 0 until transport.calls.indexOf("write:$CONTROL"))
        } finally { update.close() }
    }
    @Test fun invalidFirmwareAndPeerAreRejectedBeforeDisconnectingSession() = runBlocking {
        val transport = DfuTransport(CharacteristicPresence.ABSENT)
        var disconnected = false
        val update = R1FirmwareUpdater(transport, { disconnected = true })
        try {
            assertThrows(IllegalArgumentException::class.java) {
                update.start(" ", "2.5.1.0007", byteArrayOf(), byteArrayOf(), true)
            }
            for (version in listOf("2.5.1.0007", "2.5.9.9999")) {
                update.start("r1", version, byteArrayOf(1), byteArrayOf(2), true)
                val state = withTimeout(3000) { update.status.first { it.stage == "Failed" } }
                assertTrue(state.error, state.error!!.contains("pinned R1"))
            }
            assertFalse(disconnected); assertEquals(0, transport.connects); assertEquals(0, transport.writes)
        } finally { update.close() }
    }
    @Test fun failedConnectionIsCleanedBeforeImmediateRetry() = runBlocking {
        val transport = DfuTransport(CharacteristicPresence.PRESENT, earlyDisconnect = true, connectFailure = "Connection failed")
        val update = R1FirmwareUpdater(transport, {}, { _, _, _ -> FakeTransfer() })
        try {
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            val failed = withTimeout(3000) { update.status.first { it.stage == "Failed" } }
            assertTrue(failed.error!!.contains("Connection failed"))
            assertEquals(1, transport.connects)
            assertEquals(0, transport.writes)
            assertTrue(transport.disconnects > 0)
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            val retried = withTimeout(3000) { update.status.first { it.stage == "Complete" || it.stage == "Failed" } }
            assertEquals(retried.error, "Complete", retried.stage)
        } finally { update.close() }
    }
    @Test fun indicationFailureStopsWithoutWritingOrReconnecting() = runBlocking {
        val detail = "Buttonless indication could not be enabled"
        val transport = DfuTransport(CharacteristicPresence.PRESENT, subscribeFailure = detail)
        val update = R1FirmwareUpdater(transport, {}, { _, _, _ -> FakeTransfer() })
        try {
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            val failed = withTimeout(3000) { update.status.first { it.stage == "Failed" } }
            assertEquals(detail, failed.error)
            assertEquals(listOf("connect", "subscribe:$BUTTONLESS", "disconnect"), transport.calls)
        } finally { update.close() }
    }
    @Test fun buttonlessDisconnectTimeoutReleasesProbeBeforeReconnecting() = runBlocking {
        val transport = DfuTransport(CharacteristicPresence.PRESENT)
        val update = R1FirmwareUpdater(transport, {}, { _, _, _ -> FakeTransfer() })
        try {
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            val terminal = withTimeout(3000) { update.status.first { it.stage in setOf("Complete", "Failed") } }
            assertEquals(terminal.error, "Complete", terminal.stage)
            assertEquals(listOf("connect", "subscribe:$BUTTONLESS", "write:$BUTTONLESS", "disconnect",
                "connect", "subscribe:$CONTROL", "write:$CONTROL", "disconnect"), transport.calls)
        } finally { update.close() }
    }
    @Test fun responseDeadlineFailureDisconnectsAndStopsWrites() = runBlocking {
        val transport = DfuTransport(CharacteristicPresence.ABSENT, suppressReply = true)
        val update = R1FirmwareUpdater(transport, {}, { _, _, _ -> FakeTransfer(responseTimeoutMs = 30u) })
        try {
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            val terminal = withTimeout(3000) { update.status.first { it.stage == "Failed" } }
            assertEquals("R1 response timeout", terminal.error)
            assertEquals(2, transport.disconnects)
            assertEquals(1, transport.writes)
        } finally { update.close() }
    }
    @Test fun cancelDuringSessionReleaseNeverConnectsFirmware() = runBlocking {
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val transport = DfuTransport(CharacteristicPresence.ABSENT)
        val update = R1FirmwareUpdater(transport, { entered.complete(Unit); withContext(NonCancellable) { release.await() } }, { _, _, _ -> FakeTransfer() })
        try {
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            withTimeout(3000) { entered.await() }
            update.cancel(); release.complete(Unit)
            withTimeout(3000) { update.status.first { it.stage == "Cancelled" } }
            assertEquals(0, transport.connects)
        } finally { release.complete(Unit); update.close() }
        Unit
    }
    @Test fun resetRetiresOnlyPreviousTransferAndDoesNotWaitForItsSuccessor() = runBlocking {
        val transport = DfuTransport(CharacteristicPresence.ABSENT)
        val firstEntered = CompletableDeferred<Unit>(); val secondEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>(); val releaseSecond = CompletableDeferred<Unit>()
        var calls = 0
        val update = R1FirmwareUpdater(transport, {
            when (++calls) {
                1 -> { firstEntered.complete(Unit); withContext(NonCancellable) { releaseFirst.await() } }
                2 -> { secondEntered.complete(Unit); releaseSecond.await() }
            }
        }, { _, _, _ -> FakeTransfer() })
        try {
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            withTimeout(3000) { firstEntered.await() }
            val previous = requireNotNull(update.beginReset())
            assertEquals("Idle", update.status.value.stage)
            val resetting = async { previous.join() }
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            assertEquals("Validating", update.status.value.stage)
            assertFalse(secondEntered.isCompleted)
            releaseFirst.complete(Unit)
            withTimeout(3000) { secondEntered.await() }
            withTimeout(3000) { resetting.await() }
            assertFalse(releaseSecond.isCompleted)
            assertNotEquals("Idle", update.status.value.stage)
            releaseSecond.complete(Unit)
            withTimeout(3000) { update.status.first { it.stage == "Complete" } }
        } finally { releaseFirst.complete(Unit); releaseSecond.complete(Unit); update.close() }
        Unit
    }
    @Test fun repeatedResetKeepsEarlierCleanupBarrierForNewestTransfer() = runBlocking {
        val transport = DfuTransport(CharacteristicPresence.ABSENT)
        val firstEntered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); val successorEntered = CompletableDeferred<Unit>()
        var calls = 0
        val update = R1FirmwareUpdater(transport, {
            if (++calls == 1) { firstEntered.complete(Unit); withContext(NonCancellable) { release.await() } }
            else successorEntered.complete(Unit)
        }, { _, _, _ -> FakeTransfer() })
        try {
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            withTimeout(3000) { firstEntered.await() }
            val first = requireNotNull(update.beginReset())
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            val second = requireNotNull(update.beginReset()); withTimeout(3000) { second.join() }
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            assertFalse(successorEntered.isCompleted)
            release.complete(Unit); withTimeout(3000) { first.join(); successorEntered.await() }
            withTimeout(3000) { update.status.first { it.stage == "Complete" } }
        } finally { release.complete(Unit); update.close() }
        Unit
    }
    @Test fun resetClearsFailedTransferToIdle() = runBlocking {
        val transport = DfuTransport(CharacteristicPresence.UNKNOWN, connectFailure = "failure")
        val update = R1FirmwareUpdater(transport, {}, { _, _, _ -> FakeTransfer() })
        try {
            update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
            withTimeout(3000) { update.status.first { it.stage == "Failed" } }
            update.beginReset()?.join()
            assertEquals(R1UpdateStatus(), update.status.value)
        } finally { update.close() }
    }
    @Test fun cancelAndCloseDisconnectWhileAwaitingReplyAndRejectConcurrentStarts() = runBlocking {
        for (dispose in listOf(false, true)) {
            val transport = DfuTransport(CharacteristicPresence.ABSENT, suppressReply = true)
            val transfer = FakeTransfer()
            val update = R1FirmwareUpdater(transport, {}, { _, _, _ -> transfer })
            try {
                update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
                withTimeout(3000) { transport.transferWrite.await() }
                assertThrows(IllegalStateException::class.java) {
                    update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
                }
                if (dispose) update.close() else update.cancel()
                val terminal = withTimeout(3000) { update.status.first { it.stage == "Cancelled" } }
                assertNull(terminal.error)
                assertTrue(transfer.cancelled)
                assertEquals(2, transport.disconnects)
                assertEquals(1, transport.writes)
                if (dispose) {
                    assertThrows(IllegalStateException::class.java) {
                        update.start("r1", "version", byteArrayOf(), byteArrayOf(), true)
                    }
                }
            } finally { update.close() }
        }
    }
}
