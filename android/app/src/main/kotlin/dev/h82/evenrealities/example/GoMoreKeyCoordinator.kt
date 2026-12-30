package dev.h82.evenrealities.example

import android.content.Context
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicBoolean

internal interface GoMoreSessionPort {
    val snapshot: StateFlow<SessionSnapshot>
    val setup: StateFlow<GoMoreSetupSnapshot>
    val isEmulator: Boolean
    suspend fun enableSetup()
    suspend fun submitKey(key: String): ULong
}
internal interface GoMoreSecretStore {
    fun load(identity: String): String?
    fun save(identity: String, key: String)
}

/** Rust owns the R1 setup policy; Android owns only user-supplied secret persistence. */
internal class GoMoreKeyCoordinator internal constructor(
    private val session: GoMoreSessionPort,
    private val store: GoMoreSecretStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : AutoCloseable {
    constructor(context: Context, session: EvenRealities) : this(
        object : GoMoreSessionPort {
            override val snapshot = session.snapshot
            override val setup = session.goMoreSetup
            override val isEmulator get() = session.isEmulator
            override suspend fun enableSetup() = session.setGoMoreAutoSetupEnabled(true)
            override suspend fun submitKey(key: String) = session.submitGoMoreSetupKey(key)
        },
        object : GoMoreSecretStore {
            private val secure = SecureGoMoreKeyStore(context.applicationContext.noBackupFilesDir)
            override fun load(identity: String) = secure.load(identity)
            override fun save(identity: String, key: String) = secure.save(identity, key)
        },
    )
    private val busy = AtomicBoolean(false)
    private val _status = MutableStateFlow("")
    val status = _status.asStateFlow()
    private fun identity(deviceId: String) = "${if (session.isEmulator) "renode" else "hardware"}:$deviceId"
    suspend fun load(deviceId: String): String? = withContext(Dispatchers.IO) { store.load(identity(deviceId)) }
    private fun ring(snapshot: SessionSnapshot) = snapshot.links.firstOrNull { it.role == DeviceRole.R1 && it.phase == LinkPhase.READY }
    private suspend fun awaitKeyAck(generation: ULong, attempt: ULong) {
        val (setup, snapshot) = withTimeout(60_000) {
            combine(session.setup, session.snapshot) { setup, snapshot -> setup to snapshot }.first { (setup, snapshot) ->
                setup.generation != generation || ring(snapshot)?.generation != generation ||
                    setup.confirmedKeyAttemptId == attempt || setup.phase == GoMoreSetupPhase.FAILED
            }
        }
        check(setup.generation == generation && ring(snapshot)?.generation == generation && setup.confirmedKeyAttemptId == attempt) {
            "The ring did not acknowledge the key."
        }
    }
    init {
        scope.launch {
            try { session.enableSetup() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { _status.value = "Could not enable ring health setup." }
        }
        scope.launch {
            var restoredGeneration: ULong? = null
            combine(session.setup, session.snapshot) { setup, snapshot -> setup to snapshot }.collect { (setup, snapshot) ->
                val link = ring(snapshot)
                if (setup.phase != GoMoreSetupPhase.WAITING_FOR_KEY || link == null || link.generation != setup.generation || restoredGeneration == setup.generation) return@collect
                if (!busy.compareAndSet(false, true)) return@collect
                restoredGeneration = setup.generation
                scope.launch {
                    try {
                        val key = load(link.deviceId) ?: return@launch
                        if (session.setup.value.generation != link.generation || session.setup.value.phase != GoMoreSetupPhase.WAITING_FOR_KEY) return@launch
                        val attempt = session.submitKey(key)
                        _status.value = "Restoring the saved ring key; awaiting confirmation."
                        awaitKeyAck(link.generation, attempt)
                        _status.value = "Saved ring key acknowledged; health setup continues."
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { _status.value = "Could not restore the saved ring key." }
                    finally { busy.set(false) }
                }
            }
        }
    }
    fun submit(action: String, key: String) {
        if (action !in setOf("action.glassapps.ring-set-go-more-pkey", "action.glassapps.ring-send-offline-algo-key", "action.glassapps.ring-activate-go-more-local")) {
            _status.value = "Unsupported ring key request."; return
        }
        if (!busy.compareAndSet(false, true)) { _status.value = "A key request is already pending."; return }
        scope.launch {
            try {
                require(key.length == 64 && key.all { it.code < 128 })
                val link = ring(session.snapshot.value) ?: error("Connect the ring first.")
                val attempt = session.submitKey(key)
                _status.value = "Waiting for the ring to acknowledge the key."
                awaitKeyAck(link.generation, attempt)
                withContext(Dispatchers.IO) { store.save(identity(link.deviceId), key) }
                _status.value = "Ring acknowledged the key; it is stored securely on this phone. Health setup continues."
            } catch (_: TimeoutCancellationException) { _status.value = "Key was not saved. The ring did not respond." }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { _status.value = "Key was not saved. Check the ring connection and try again." }
            finally { busy.set(false) }
        }
    }
    override fun close() { scope.cancel() }
}
