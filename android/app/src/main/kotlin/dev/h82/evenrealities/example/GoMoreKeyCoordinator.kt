package dev.h82.evenrealities.example

import android.content.Context
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

internal interface GoMoreSessionPort {
    val snapshot: StateFlow<SessionSnapshot>
    val setup: StateFlow<GoMoreSetupSnapshot>
    val isEmulator: Boolean
    suspend fun enableSetup()
    suspend fun enableLocalKey(storedKey: String?)
    suspend fun submitKey(key: String): ULong
    /** Null when no ring is ready. The session then sends the key to the next ring that needs one. */
    suspend fun activateLocalKey(): ULong?
    suspend fun acknowledgedKey(): String?
}
internal interface GoMoreSecretStore {
    fun load(identity: String): String?
    fun save(identity: String, key: String)
}

/** Rust owns the R1 setup policy and the local key; Android keeps the acknowledged key in protected storage. */
internal class GoMoreKeyCoordinator internal constructor(
    private val session: GoMoreSessionPort,
    private val store: GoMoreSecretStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : AutoCloseable {
    constructor(session: EvenRealities, store: GoMoreSecretStore) : this(
        object : GoMoreSessionPort {
            override val snapshot = session.snapshot
            override val setup = session.goMoreSetup
            override val isEmulator get() = session.isEmulator
            override suspend fun enableSetup() = session.setGoMoreAutoSetupEnabled(true)
            override suspend fun enableLocalKey(storedKey: String?) = session.enableGoMoreLocalKey(storedKey)
            override suspend fun activateLocalKey() = session.activateGoMoreLocalKey()
            override suspend fun acknowledgedKey() = session.acknowledgedGoMoreKey()
            override suspend fun submitKey(key: String) = session.submitGoMoreSetupKey(key)
        }, store,
    )
    constructor(context: Context, session: EvenRealities) : this(session, object : GoMoreSecretStore {
        private val secure = SecureGoMoreKeyStore(context.applicationContext.noBackupFilesDir)
        override fun load(identity: String) = secure.load(identity)
        override fun save(identity: String, key: String) = secure.save(identity, key)
    })
    private val busy = AtomicBoolean(false)
    private val saving = Mutex()
    private val _status = MutableStateFlow("")
    val status = _status.asStateFlow()
    private fun identity(deviceId: String) = "${if (session.isEmulator) "renode" else "hardware"}:$deviceId"
    private suspend fun load(deviceId: String): String? = withContext(Dispatchers.IO) { store.load(identity(deviceId)) }
    /** Every acknowledged key is saved here, whether the app or the user supplied it. */
    private suspend fun saveAcknowledged(deviceId: String): Boolean = saving.withLock {
        val key = session.acknowledgedKey() ?: return false
        withContext(Dispatchers.IO) {
            for (id in setOf(identity(deviceId), identity(SHARED))) if (store.load(id) != key) store.save(id, key)
        }
        true
    }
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
            // The session must hold the saved key before setup can ask for one.
            try { supply(SHARED, orDerive = true); session.enableSetup() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { _status.value = "Could not enable ring health setup."; return@launch }
            launch {
                session.snapshot.map { ring(it)?.deviceId }.filter { !it.isNullOrBlank() }.distinctUntilChanged().collect {
                    try { supply(it!!, orDerive = false) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { _status.value = "Could not restore the saved ring key." }
                }
            }
            session.setup.map { it.generation to it.confirmedKeyAttemptId }.distinctUntilChanged().collect { (generation, attempt) ->
                val link = ring(session.snapshot.value)
                if (attempt == null || link == null || link.generation != generation) return@collect
                try { if (saveAcknowledged(link.deviceId)) _status.value = SAVED }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { _status.value = "The ring accepted the key, but this phone could not save it." }
            }
        }
    }
    private suspend fun supply(deviceId: String, orDerive: Boolean) {
        val stored = try { load(deviceId) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (!orDerive) throw e; _status.value = "Could not restore the saved ring key."; null }
        if (stored != null || orDerive) session.enableLocalKey(stored)
    }
    fun submit(action: String, key: String) {
        if (action !in setOf("action.glassapps.ring-set-go-more-pkey", "action.glassapps.ring-send-offline-algo-key", "action.glassapps.ring-activate-go-more-local")) {
            _status.value = "Unsupported ring key request."; return
        }
        if (!busy.compareAndSet(false, true)) { _status.value = "A key request is already pending."; return }
        scope.launch {
            try {
                val manual = action == "action.glassapps.ring-set-go-more-pkey"
                if (manual) require(key.length == 64 && key.all { it.code < 128 })
                val link = ring(session.snapshot.value)
                if (manual && link == null) error("Connect the ring first.")
                val attempt = if (manual) session.submitKey(key) else session.activateLocalKey()
                if (attempt == null || link == null) {
                    _status.value = "Local key ready. Connect a ring to activate it."; return@launch
                }
                _status.value = "Waiting for the ring to acknowledge the key."
                awaitKeyAck(link.generation, attempt)
                check(saveAcknowledged(link.deviceId))
                _status.value = SAVED
            } catch (_: TimeoutCancellationException) { _status.value = "Key was not saved. The ring did not respond." }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { _status.value = "Key was not saved. Check the ring connection and try again." }
            finally { busy.set(false) }
        }
    }
    private companion object {
        /** Holds the last acknowledged key for a ring that this phone has not seen. */
        const val SHARED = "shared"
        const val SAVED = "Ring acknowledged the key; it is stored securely on this phone. Health setup continues."
    }
    override fun close() { scope.cancel() }
}
