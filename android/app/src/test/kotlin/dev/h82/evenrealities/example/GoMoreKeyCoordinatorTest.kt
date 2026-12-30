package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

private class FakeKeyStore : GoMoreSecretStore {
    val values = java.util.concurrent.ConcurrentHashMap<String, String>()
    var saves = 0
    override fun load(identity: String) = values[identity]
    override fun save(identity: String, key: String) { saves++; values[identity] = key }
}
private class FakeGoMoreSession : GoMoreSessionPort {
    override val isEmulator = true
    override val snapshot = MutableStateFlow(CompanionSession().use { it.snapshot() })
    override val setup = MutableStateFlow(GoMoreSetupSnapshot(false, 0u, GoMoreSetupPhase.IDLE, null, null))
    val requests = Channel<String>(Channel.UNLIMITED)
    private var nextAttempt = 0uL
    fun ready(phase: GoMoreSetupPhase) {
        val state = snapshot.value
        snapshot.value = state.copy(links = state.links.map { if (it.role == DeviceRole.R1) it.copy(deviceId = "r1", generation = 1u, phase = LinkPhase.READY) else it })
        setup.value = GoMoreSetupSnapshot(true, 1u, phase, null, null)
    }
    override suspend fun enableSetup() { requests.send("enable") }
    override suspend fun submitKey(key: String): ULong {
        val attempt = ++nextAttempt
        setup.value = setup.value.copy(phase = GoMoreSetupPhase.APPLYING_KEY, confirmedKeyAttemptId = null)
        requests.send("key")
        return attempt
    }
}

class GoMoreKeyCoordinatorTest {
    @Test fun commonPolicyIsEnabledOnceAndNoNativeDailyRequestsAreIssued() = runBlocking {
        val port = FakeGoMoreSession(); val store = FakeKeyStore(); val coordinator = GoMoreKeyCoordinator(port, store)
        try {
            assertEquals("enable", withTimeout(3000) { port.requests.receive() })
            port.ready(GoMoreSetupPhase.READING_DAILY)
            port.snapshot.value = port.snapshot.value.copy(scanning = true)
            assertNull(withTimeoutOrNull(150) { port.requests.receive() })
            assertTrue(store.values.isEmpty())
        } finally { coordinator.close() }
    }
    @Test fun onlyMatchingKeyAcknowledgementStoresManualKey() = runBlocking {
        val port = FakeGoMoreSession(); val store = FakeKeyStore(); val coordinator = GoMoreKeyCoordinator(port, store)
        try {
            withTimeout(3000) { port.requests.receive() }; port.ready(GoMoreSetupPhase.COMPLETE)
            val key = "x".repeat(64)
            coordinator.submit("action.glassapps.ring-set-go-more-pkey", key)
            assertEquals("key", withTimeout(3000) { port.requests.receive() })
            withTimeout(3000) { coordinator.status.first { it.startsWith("Waiting") } }
            assertTrue(store.values.isEmpty())
            port.setup.value = port.setup.value.copy(phase = GoMoreSetupPhase.READING_FIRMWARE, confirmedKeyAttemptId = 1u)
            withTimeout(3000) { coordinator.status.first { it.startsWith("Ring acknowledged") } }
            assertEquals(key, store.values["renode:r1"]); assertEquals(1, store.saves)
            assertNull(withTimeoutOrNull(150) { port.requests.receive() })
        } finally { coordinator.close() }
    }
    @Test fun rejectedStaleAndCancelledKeysAreNeverStored() = runBlocking {
        for (outcome in listOf("rejected", "stale", "cancelled")) {
            val port = FakeGoMoreSession(); val store = FakeKeyStore(); val coordinator = GoMoreKeyCoordinator(port, store)
            try {
                withTimeout(3000) { port.requests.receive() }; port.ready(GoMoreSetupPhase.COMPLETE)
                coordinator.submit("action.glassapps.ring-set-go-more-pkey", "x".repeat(64))
                withTimeout(3000) { port.requests.receive() }
                withTimeout(3000) { coordinator.status.first { it.startsWith("Waiting") } }
                port.setup.value = when (outcome) {
                    "rejected" -> port.setup.value.copy(phase = GoMoreSetupPhase.FAILED)
                    "stale" -> port.setup.value.copy(generation = 2u, confirmedKeyAttemptId = 1u)
                    else -> port.setup.value.copy(generation = 0u, phase = GoMoreSetupPhase.IDLE)
                }
                withTimeout(3000) { coordinator.status.first { it.startsWith("Key was not saved") } }
                assertTrue(store.values.isEmpty()); assertEquals(0, store.saves)
            } finally { coordinator.close() }
        }
    }
    @Test fun restoredKeyIsSubmittedOnceAndNotSavedAgain() = runBlocking {
        val port = FakeGoMoreSession(); val store = FakeKeyStore().apply { values["renode:r1"] = "x".repeat(64) }
        val coordinator = GoMoreKeyCoordinator(port, store)
        try {
            withTimeout(3000) { port.requests.receive() }; port.ready(GoMoreSetupPhase.WAITING_FOR_KEY)
            assertEquals("key", withTimeout(3000) { port.requests.receive() })
            port.setup.value = port.setup.value.copy(phase = GoMoreSetupPhase.READING_FIRMWARE, confirmedKeyAttemptId = 1u)
            withTimeout(3000) { coordinator.status.first { it.startsWith("Saved ring key acknowledged") } }
            assertEquals(0, store.saves); assertNull(withTimeoutOrNull(150) { port.requests.receive() })
        } finally { coordinator.close() }
    }
}
