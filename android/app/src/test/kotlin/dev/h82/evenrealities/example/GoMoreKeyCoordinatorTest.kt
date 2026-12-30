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
    override val setup = MutableStateFlow(CompanionSession().use { it.gomoreSetup() })
    val localKeys = Channel<String?>(Channel.UNLIMITED)
    @Volatile var accepted: String? = null
    private var offered: String? = null
    val requests = Channel<String>(Channel.UNLIMITED)
    private var nextAttempt = 0uL
    fun ready(phase: GoMoreSetupPhase) {
        val state = snapshot.value
        snapshot.value = state.copy(links = state.links.map { if (it.role == DeviceRole.R1) it.copy(deviceId = "r1", generation = 1u, phase = LinkPhase.READY) else it })
        setup.value = setup.value.copy(enabled = true, generation = 1u, phase = phase)
    }
    override suspend fun enableSetup() { requests.send("enable") }
    /** The ring accepts the key that was last sent to it. */
    fun acknowledge(attempt: ULong, key: String? = offered) {
        accepted = key
        setup.value = setup.value.copy(phase = GoMoreSetupPhase.READING_FIRMWARE, confirmedKeyAttemptId = attempt)
    }
    override suspend fun enableLocalKey(storedKey: String?) { accepted = storedKey; localKeys.send(storedKey) }
    override suspend fun acknowledgedKey() = accepted
    override suspend fun activateLocalKey(): ULong? =
        if (snapshot.value.links.any { it.role == DeviceRole.R1 && it.phase == LinkPhase.READY }) submitKey(accepted ?: "d".repeat(64)) else null
    override suspend fun submitKey(key: String): ULong {
        offered = key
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
            port.acknowledge(1u)
            withTimeout(3000) { coordinator.status.first { it.startsWith("Ring acknowledged") } }
            assertEquals(mapOf("renode:r1" to key, "renode:shared" to key), store.values.toMap()); assertEquals(2, store.saves)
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
    @Test fun savedKeyIsSuppliedBeforeSetupAndNotSavedAgain() = runBlocking {
        val manual = "x".repeat(64)
        val port = FakeGoMoreSession(); val store = FakeKeyStore().apply { values["renode:shared"] = manual; values["renode:r1"] = manual }
        val coordinator = GoMoreKeyCoordinator(port, store)
        try {
            withTimeout(3000) { port.requests.receive() }
            assertEquals(manual, port.localKeys.tryReceive().getOrNull())
            port.ready(GoMoreSetupPhase.WAITING_FOR_KEY)
            assertEquals(manual, withTimeout(3000) { port.localKeys.receive() })
            port.acknowledge(1u, manual)
            withTimeout(3000) { coordinator.status.first { it.startsWith("Ring acknowledged") } }
            assertEquals(0, store.saves)
        } finally { coordinator.close() }
    }
    @Test fun acknowledgedGeneratedKeyIsSavedAndReusedForAnotherRing() = runBlocking {
        val generated = "g".repeat(64); val store = FakeKeyStore()
        FakeGoMoreSession().let { port ->
            val coordinator = GoMoreKeyCoordinator(port, store)
            try {
                withTimeout(3000) { port.requests.receive() }
                assertNull(withTimeout(3000) { port.localKeys.receive() })
                port.ready(GoMoreSetupPhase.APPLYING_KEY); port.acknowledge(1u, generated)
                withTimeout(3000) { coordinator.status.first { it.startsWith("Ring acknowledged") } }
            } finally { coordinator.close() }
        }
        assertEquals(generated, store.values["renode:r1"])
        val restarted = FakeGoMoreSession(); val coordinator = GoMoreKeyCoordinator(restarted, store)
        try { assertEquals(generated, withTimeout(3000) { restarted.localKeys.receive() }) } finally { coordinator.close() }
    }
    @Test fun localActivationNeedsNoTypedKeyAndWaitsForARing() = runBlocking {
        val port = FakeGoMoreSession(); val store = FakeKeyStore(); val coordinator = GoMoreKeyCoordinator(port, store)
        try {
            withTimeout(3000) { port.requests.receive() }
            coordinator.submit("action.glassapps.ring-activate-go-more-local", "")
            withTimeout(3000) { coordinator.status.first { it.startsWith("Local key ready") } }
            assertTrue(store.values.isEmpty())
            port.ready(GoMoreSetupPhase.WAITING_FOR_KEY)
            // The first request may still be finishing.
            withTimeout(3000) {
                do coordinator.submit("action.glassapps.ring-send-offline-algo-key", "")
                while (withTimeoutOrNull(50) { port.requests.receive() } == null)
            }
            port.acknowledge(1u)
            withTimeout(3000) { coordinator.status.first { it.startsWith("Ring acknowledged") } }
            assertEquals("d".repeat(64), store.values["renode:shared"])
        } finally { coordinator.close() }
    }
}
