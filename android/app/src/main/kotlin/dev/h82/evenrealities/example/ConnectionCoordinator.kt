package dev.h82.evenrealities.example

import android.content.Context
import dev.h82.evenrealities.bindings.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

data class ConnectionUiState(val loaded: Boolean = false, val locked: Boolean = false, val target: ConnectionTarget = ConnectionTarget.Hardware,
    val emulators: List<DiscoveredEmulator> = emptyList(), val discovering: Boolean = false, val probing: Boolean = false, val error: String? = null)

/** Platform credential storage and DNS-SD adapter around the shared connection policy. */
internal class ConnectionCoordinator(
    private val context: Context,
    private val probeFactory: ProbeSocketFactory = OkHttpProbeSocketFactory(),
    private val environment: (String) -> String? = System::getenv,
    private val loadTarget: () -> String?,
    private val saveTarget: (String) -> Unit,
) : AutoCloseable {
    constructor(context: Context) : this(
        context,
        SecureValueStore(context.applicationContext.noBackupFilesDir, "dev.h82.evenrealities.connection"),
    )

    private constructor(context: Context, values: SecureValueStore) : this(
        context,
        loadTarget = { values.load("connection-target")?.toString(Charsets.UTF_8) },
        saveTarget = { values.save("connection-target", it.toByteArray(Charsets.UTF_8)) },
    )

    private val _state = MutableStateFlow(ConnectionUiState())
    val state = _state.asStateFlow()
    @Volatile private var run: EmulatorDiscoveryRun? = null
    private var browser: AndroidEmulatorDiscovery? = null
    private val browsing = AtomicBoolean(false)
    private var probe: Deferred<BridgeProbeResult>? = null

    suspend fun initialize() {
        var readFailed = false
        val persisted = try {
            withContext(Dispatchers.IO) { loadTarget() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            readFailed = true
            null
        }
        val selection = startupSelection(persisted, environment)
        _state.update {
            it.copy(loaded = true, locked = selection.locked, target = selection.target,
                error = if (readFailed) "Could not restore the saved connection." else null)
        }
    }

    private suspend fun select(target: ConnectionTarget, encoded: String): Boolean {
        val error = try {
            withContext(Dispatchers.IO) { saveTarget(encoded) }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "Connection changed for this session only. Could not securely save the connection."
        }
        _state.update { it.copy(target = target, error = error) }
        // Stay on the connection screen if it needs to show the save error.
        return error == null
    }

    suspend fun chooseHardware(): Boolean {
        if (_state.value.locked || _state.value.probing) return false
        return select(ConnectionTarget.Hardware, checkNotNull(encodeUserTarget(ConnectionTarget.Hardware)))
    }

    suspend fun chooseEmulator(address: String, code: String, discovered: Boolean): Boolean = coroutineScope {
        if (_state.value.locked || _state.value.probing) return@coroutineScope false
        val url = if (discovered) address else parseBridgeAddress(address)
        val token = parsePairingCode(code)
        val service = if (discovered) _state.value.emulators.find { it.url == address } else null
        val label = service?.id ?: if (discovered) "Discovered emulator" else "Manual emulator"
        val source = if (discovered) ConnectionEmulatorSource.MDNS else ConnectionEmulatorSource.MANUAL
        val target = if (url != null && token != null) ConnectionTarget.Emulator(url, token, label, source) else null
        val encoded = target?.let(::encodeUserTarget)
        if (target == null || encoded == null) {
            _state.update { it.copy(error = "Enter a valid bridge address and eight-character pairing code.") }
            return@coroutineScope false
        }
        _state.update { it.copy(probing = true, error = null) }
        try {
            val pending = async { probeEmulatorBridge(target.url, target.token, probeFactory) }
            probe = pending
            val result = pending.await()
            if (probe !== pending) return@coroutineScope false
            probe = null
            when (result) {
                is BridgeProbeResult.Rejected -> {
                    _state.update { it.copy(error = result.message) }
                    false
                }
                BridgeProbeResult.Accepted -> select(target, encoded)
            }
        } finally {
            probe = null
            _state.update { it.copy(probing = false) }
        }
    }
    fun startDiscovery() {
        stopDiscovery()
        _state.update { it.copy(emulators = emptyList()) }
        val policy = EmulatorDiscoveryRun(); run = policy
        val type = policy.start(true) ?: return
        browsing.set(true)
        fun report(event: EmulatorDiscoveryEvent) {
            if (!browsing.get()) return
            runCatching { policy.report(event); policy.snapshot() }.getOrNull()?.let { snapshot ->
                _state.update {
                    if (browsing.get() && run === policy) it.copy(emulators = snapshot.emulators, error = snapshot.error ?: it.error)
                    else it
                }
            }
        }
        val native = AndroidEmulatorDiscovery(context,
            found = { id, host, port, txt -> report(EmulatorDiscoveryEvent.Found(ResolvedEmulatorService(id, host, port, txt))) },
            lost = { report(EmulatorDiscoveryEvent.Lost(it)) }, ready = { report(EmulatorDiscoveryEvent.Ready) },
            failed = { report(EmulatorDiscoveryEvent.Error(it)) })
        browser = native
        val started = native.start(type)
        if (!started) report(EmulatorDiscoveryEvent.Error("Discovery is unavailable"))
        _state.update { it.copy(discovering = started) }
    }
    fun stopDiscovery() {
        val pending = probe
        probe = null
        pending?.cancel()
        browsing.set(false); browser?.close(); browser = null
        run?.let { it.stop(); it.close() }; run = null
        _state.update { it.copy(discovering = false) }
    }
    override fun close() = stopDiscovery()
}
