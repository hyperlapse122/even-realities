package dev.h82.evenrealities

import dev.h82.evenrealities.bindings.CompanionSession
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.DeviceSettings
import dev.h82.evenrealities.bindings.SettingAcknowledgement
import dev.h82.evenrealities.bindings.SettingTicket
import dev.h82.evenrealities.bindings.SdkException
import dev.h82.evenrealities.bindings.validateRawCharacteristic
import dev.h82.evenrealities.bindings.EffectKind
import dev.h82.evenrealities.bindings.SessionSnapshot
import dev.h82.evenrealities.bindings.ProtocolEvent
import dev.h82.evenrealities.bindings.TransportEffect
import dev.h82.evenrealities.bindings.classifyDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class DeviceNotification(val role: DeviceRole, val characteristic: String, val data: ByteArray, val receivedAtMs: Long, val sequence: ULong? = null)
/** Redacted protocol metadata; payload contents are never retained in this log. */
data class GattTraffic(val direction: String, val role: DeviceRole, val deviceId: String, val characteristic: String, val data: ByteArray, val timeMs: Long, val sequence: ULong? = null)
data class SessionLog(val role: DeviceRole, val characteristic: String, val service: UByte?, val byteCount: Int, val receivedAtMs: Long)
data class SafeSessionDiagnostic(val label: String, val role: DeviceRole, val generation: ULong, val byteCount: ULong, val fragmentCount: UInt) {
    val hex: String get() = "[redacted]"
}
private val safeSessionDiagnosticLabels = setOf(
    "G2_AUTH_TX", "G2_AUTH_RX", "G2_PIPE_ROLE_TX", "G2_PIPE_ROLE_RX",
    "G2_TIME_SYNC_TX", "G2_TIME_SYNC_RX", "G2_CFG_REQUEST_TX", "G2_CFG_REPORT_RX",
    "R1_PAIR_AUTH_TX", "R1_PAIR_AUTH_RX", "R1_TIME_SYNC_TX", "R1_TIME_SYNC_RX",
    "G2_BRIGHTNESS_TX", "G2_SILENT_TX", "G2_WEAR_TX", "G2_SETTING_INFO_RX",
)
internal fun safeSessionDiagnostics(entries: List<dev.h82.evenrealities.bindings.SessionDiagnostic>): List<SafeSessionDiagnostic> =
    entries.filter { it.label in safeSessionDiagnosticLabels }
        .map { SafeSessionDiagnostic(it.label, it.role, it.generation, it.byteCount, it.fragmentCount) }
internal fun appendLog(logs: List<SessionLog>, event: SessionLog): List<SessionLog> = (logs + event).takeLast(200)

/** Owns one shared G2/R1 session and the selected transport. */
class EvenRealities(private val transport: GattTransport, initialOwnership: dev.h82.evenrealities.bindings.RingOwnership?) : AutoCloseable {
    constructor(transport: GattTransport) : this(transport, null)
    val isEmulator: Boolean get() = transport is EmulatorGattTransport
    private val session = CompanionSession().apply { initialOwnership?.let(::restoreRingOwnership) }
    @Volatile private var sessionThread: Thread? = null
    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "even-session").also { sessionThread = it }
    }
    private val closed = AtomicBoolean(false)
    private val _snapshot = MutableStateFlow(session.snapshot())
    val snapshot: StateFlow<SessionSnapshot> = _snapshot.asStateFlow()
    private val _deviceSettings = MutableStateFlow(session.deviceSettings())
    /** Queue/readback state; pending becomes false only after the queued settings batch settles. */
    val deviceSettings: StateFlow<DeviceSettings> = _deviceSettings.asStateFlow()
    private val _notificationState = MutableStateFlow(session.notificationSnapshotJson())
    /** JSON includes recent notification content; treat it as private user data. */
    val notificationState: StateFlow<String> = _notificationState.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private val _notifications = MutableSharedFlow<DeviceNotification>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Raw data can contain personal information. Subscribers are responsible for handling it. */
    val notifications: SharedFlow<DeviceNotification> = _notifications.asSharedFlow()
    private val _events = MutableSharedFlow<ProtocolEvent>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<ProtocolEvent> = _events.asSharedFlow()
    private val _traffic = MutableSharedFlow<GattTraffic>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val traffic: SharedFlow<GattTraffic> = _traffic.asSharedFlow()
    private val rawWaiters = mutableMapOf<ULong, Pair<DeviceRole, kotlin.coroutines.Continuation<Unit>>>()
    private val unobservedRaw = mutableMapOf<ULong, DeviceRole>()
    private val _logs = MutableStateFlow<List<SessionLog>>(emptyList())
    val logs: StateFlow<List<SessionLog>> = _logs.asStateFlow()
    private val _sessionDiagnostics = MutableStateFlow<List<SafeSessionDiagnostic>>(emptyList())
    /** Selected session events contain metadata only; their bytes are always redacted. */
    val sessionDiagnostics: StateFlow<List<SafeSessionDiagnostic>> = _sessionDiagnostics.asStateFlow()
    private val _goMoreSetup = MutableStateFlow(session.gomoreSetup())
    /** Generation-scoped R1 health setup. Secret keys are never included. */
    val goMoreSetup: StateFlow<dev.h82.evenrealities.bindings.GoMoreSetupSnapshot> = _goMoreSetup.asStateFlow()
    private var lastSessionDiagnostics: List<SafeSessionDiagnostic> = emptyList()
    private fun emitEvents() {
        session.drainEvents().forEach { event ->
            _events.tryEmit(event)
            _logs.value = appendLog(_logs.value, SessionLog(event.role, event.characteristic, event.service, event.payload.size, event.receivedAtMs))
        }
        val fresh = safeSessionDiagnostics(session.sessionDiagnostics())
        val overlap = (minOf(lastSessionDiagnostics.size, fresh.size) downTo 0).first { count ->
            lastSessionDiagnostics.takeLast(count) == fresh.take(count)
        }
        _sessionDiagnostics.value = (_sessionDiagnostics.value + fresh.drop(overlap)).takeLast(128)
        lastSessionDiagnostics = fresh
        _goMoreSetup.value = session.gomoreSetup()
    }
    fun clearLogs() { ensureOpen(); dispatch {
        session.enqueueAction("action.console.clear-logs", "{}")
        _logs.value = emptyList(); _sessionDiagnostics.value = emptyList()
    } }
    private val devices = mutableMapOf<String, DeviceRole>()
    private val queued = mutableMapOf<DeviceRole, ArrayDeque<TransportEffect>>()
    private val effectOrder = java.util.IdentityHashMap<TransportEffect, Long>()
    private var nextQueueOrder = 0L
    private var installationEpoch = 0L
    private var installationPeers: G2RecoveryPeers? = null
    private val installationRecoveryMutex = Mutex()
    private fun clearQueued(role: DeviceRole) { queued.remove(role)?.forEach { effectOrder.remove(it) } }
    private val inFlight = mutableMapOf<DeviceRole, TransportEffect>()
    private data class PendingRead(val id: String, val generation: ULong, val characteristic: String, val order: Long, val continuation: kotlinx.coroutines.CancellableContinuation<ByteArray>)
    private data class PendingMtu(val id: String, val generation: ULong, val mtu: Int, val order: Long, val continuation: kotlinx.coroutines.CancellableContinuation<Int>)
    private val readQueue = mutableMapOf<DeviceRole, ArrayDeque<PendingRead>>()
    private val activeReads = mutableMapOf<DeviceRole, PendingRead>()
    private val mtuQueue = mutableMapOf<DeviceRole, ArrayDeque<PendingMtu>>()
    private val activeMtus = mutableMapOf<DeviceRole, PendingMtu>()
    private val queueLimit = 32
    private val forcedFailures = mutableMapOf<Pair<String, ULong>, String>()
    private var draining = false
    private val r1Updater = R1FirmwareUpdater(transport, { submit { session.disconnect(DeviceRole.R1) } })
    val r1FirmwareStatus: StateFlow<R1UpdateStatus> = r1Updater.status
    /** Uses only a ring previously discovered in this session; firmware is validated before disconnect. */
    fun startR1FirmwareUpdate(peer: String, version: String, initPacket: ByteArray, application: ByteArray) {
        check(!closed.get()) { "Session is closed" }
        require(snapshot.value.devices.any { it.role == DeviceRole.R1 && it.deviceId == peer }) { "Select a discovered R1 device" }
        r1Updater.start(peer, version, initPacket, application, transport is EmulatorGattTransport)
    }
    fun cancelR1FirmwareUpdate() = r1Updater.cancel()
    /** Clears the G2 state and retires only the R1 update active when reset begins. */
    suspend fun clearFirmwareState() = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        ensureOpen()
        val previous = r1Updater.beginReset()
        try { submit { installationEpoch++; installationPeers = null; session.enqueueAction("action.glassapps.clear-ota-state", "{}") } }
        finally { previous?.join() }
    }
    private fun updatingR1(): Boolean = r1FirmwareStatus.value.stage !in setOf("Idle", "Complete", "Cancelled", "Failed")

    init {
        session.setBondSupported(transport.supportsBond)
        if (transport !is EmulatorGattTransport) session.setModeledRingBindingSupported(false)
        executor.scheduleAtFixedRate({
            if (!closed.get()) try { session.tick(transport.nowMillis()); drain(); emitEvents(); _snapshot.value = session.snapshot(); _deviceSettings.value = session.deviceSettings(); _notificationState.value = session.notificationSnapshotJson() }
            catch (e: Exception) { _error.value = e.message ?: "Session timer failed" }
        }, 1, 1, TimeUnit.SECONDS)
    }

    private fun dispatch(block: () -> Unit) {
        if (closed.get()) return
        try {
            executor.execute {
                if (closed.get()) return@execute
                try { block(); drain(); emitEvents(); _snapshot.value = session.snapshot(); _deviceSettings.value = session.deviceSettings(); _notificationState.value = session.notificationSnapshotJson() }
                catch (e: Exception) { _error.value = e.message ?: "Session failed"; _snapshot.value = session.snapshot(); _deviceSettings.value = session.deviceSettings(); _notificationState.value = session.notificationSnapshotJson() }
            }
        } catch (_: RejectedExecutionException) { }
    }
    private fun clock() {
        val now = Instant.now()
        val (currentOffset, sleepOffset) = clockOffsets(now, ZoneId.systemDefault())
        session.setClockWithSleepOffset(now.epochSecond, currentOffset, sleepOffset)
    }
    private fun validateCharacteristic(role: DeviceRole, characteristic: String): String = try {
        validateRawCharacteristic(role, characteristic)
    } catch (_: SdkException.InvalidInput) {
        throw GattOperationException("unknown_characteristic", "Unknown characteristic")
    }
    private fun ensureOpen() { if (closed.get()) throw GattOperationException("transport_disposed", "Session is closed") }
    fun startScan() { ensureOpen(); dispatch { _error.value = null; session.startScan() } }
    fun stopScan() { ensureOpen(); dispatch { session.stopScan() } }
    fun connect(role: DeviceRole, deviceId: String) { ensureOpen(); dispatch { check(role != DeviceRole.R1 || !updatingR1()) { "R1 firmware update is active" }; clock(); session.connect(role, deviceId) } }
    fun disconnect(role: DeviceRole) { ensureOpen(); dispatch { session.disconnect(role) } }
    fun retry(role: DeviceRole) { ensureOpen(); dispatch { check(role != DeviceRole.R1 || !updatingR1()) { "R1 firmware update is active" }; clock(); session.retry(role) } }
    fun requestUnbond() { ensureOpen(); dispatch { session.requestUnbond() } }
    /** Retries R1 pairing only on the still-open connection generation. */
    fun retryR1Pair(generation: ULong) { ensureOpen(); dispatch { session.retryR1Pair(generation) } }
    fun sendRaw(role: DeviceRole, characteristic: String, data: ByteArray, withResponse: Boolean = false) { ensureOpen(); dispatch {
        val id = session.sendCancellableRaw(role, characteristic, data.copyOf(), withResponse)
        unobservedRaw[id] = role
    } }
    /** Completes only after the selected transport reports the write result. */
    suspend fun sendRawConfirmed(role: DeviceRole, characteristic: String, data: ByteArray, withResponse: Boolean = false): Unit =
        sendRawConfirmedInternal(role, null, characteristic, data, withResponse)
    /** Reject a stale generation before creating any new GATT effect. */
    suspend fun sendRawConfirmed(role: DeviceRole, generation: ULong, characteristic: String, data: ByteArray, withResponse: Boolean = false): Unit =
        sendRawConfirmedInternal(role, generation, characteristic, data, withResponse)
    private suspend fun sendRawConfirmedInternal(role: DeviceRole, generation: ULong?, characteristic: String, data: ByteArray, withResponse: Boolean): Unit = suspendCancellableCoroutine { continuation ->
        if (closed.get()) { continuation.resumeWithException(GattOperationException("transport_disposed", "Session is closed")); return@suspendCancellableCoroutine }
        val copied = data.copyOf()
        try { executor.execute {
            if (!continuation.isActive) return@execute
            if (closed.get()) { continuation.resumeWithException(GattOperationException("transport_disposed", "Session is closed")); return@execute }
            try {
                val admittedLink = session.snapshot().links.firstOrNull { it.role == role }
                if (generation != null && (admittedLink == null || admittedLink.generation != generation || admittedLink.phase != dev.h82.evenrealities.bindings.LinkPhase.READY))
                    throw GattOperationException("stale_connection", "Connection was replaced or closed")
                val canonical = validateCharacteristic(role, characteristic)
                drain()
                if ((queued[role]?.size ?: 0) + (readQueue[role]?.size ?: 0) + (mtuQueue[role]?.size ?: 0) >= queueLimit) throw GattOperationException("queue_overflow", "GATT queue is full")
                val link = session.snapshot().links.firstOrNull { it.role == role }
                if (generation != null && (link == null || link.generation != generation))
                    throw GattOperationException("stale_connection", "Connection was replaced or closed")
                if (link == null || link.phase != dev.h82.evenrealities.bindings.LinkPhase.READY) {
                    val stale = link != null && link.generation > 0uL && link.phase in setOf(dev.h82.evenrealities.bindings.LinkPhase.IDLE, dev.h82.evenrealities.bindings.LinkPhase.FAILED)
                    throw GattOperationException(if (stale) "stale_connection" else "not_connected", if (stale) "Connection is no longer active" else "Device is not connected")
                }
                val mtu = transport.negotiatedMtu(link.deviceId)
                if (mtu != null && !fitsGattWrite(copied.size, mtu)) throw GattOperationException("write_too_large", "Write exceeds negotiated MTU")
                val effectId = session.sendCancellableRaw(role, canonical, copied, withResponse)
                rawWaiters[effectId] = role to continuation
                continuation.invokeOnCancellation {
                    try { executor.execute {
                        if (!closed.get() && session.cancelUnsubmittedRawEffect(effectId, link.generation)) {
                            queued[role]?.removeAll { effect ->
                                if (effect.effectId == effectId) { effectOrder.remove(effect); true } else false
                            }
                            rawWaiters.remove(effectId)
                        }
                    } } catch (_: RejectedExecutionException) { }
                }
                drain()
                emitEvents(); _snapshot.value = session.snapshot(); _deviceSettings.value = session.deviceSettings(); _notificationState.value = session.notificationSnapshotJson()
            } catch (e: Exception) { if (continuation.isActive) continuation.resumeWithException(e) }
        } } catch (e: RejectedExecutionException) { if (continuation.isActive) continuation.resumeWithException(e) }
    }
    /** Reads a source-supported characteristic in the same bounded GATT queue as writes. */
    suspend fun readCharacteristic(role: DeviceRole, characteristic: String): ByteArray = suspendCancellableCoroutine { continuation ->
        if (closed.get()) { continuation.resumeWithException(GattOperationException("transport_disposed", "Session is closed")); return@suspendCancellableCoroutine }
        try { executor.execute {
            if (!continuation.isActive) return@execute
            if (closed.get()) { continuation.resumeWithException(GattOperationException("transport_disposed", "Session is closed")); return@execute }
            val link = session.snapshot().links.firstOrNull { it.role == role && it.phase != dev.h82.evenrealities.bindings.LinkPhase.IDLE && it.phase != dev.h82.evenrealities.bindings.LinkPhase.FAILED }
            if (link == null) { continuation.resumeWithException(GattOperationException("not_connected", "Device is not connected")); return@execute }
            val canonical = try { validateCharacteristic(role, characteristic) } catch (e: GattOperationException) { continuation.resumeWithException(e); return@execute }
            val queue = readQueue.getOrPut(role) { ArrayDeque() }
            if (queue.size + (queued[role]?.size ?: 0) + (mtuQueue[role]?.size ?: 0) >= queueLimit) { continuation.resumeWithException(GattOperationException("queue_overflow", "GATT queue is full")); return@execute }
            val request = PendingRead(link.deviceId, link.generation, canonical, ++nextQueueOrder, continuation)
            queue.addLast(request)
            continuation.invokeOnCancellation { try { executor.execute { readQueue[role]?.remove(request) } } catch (_: RejectedExecutionException) { } }
            runNext(role)
        } } catch (_: RejectedExecutionException) { if (continuation.isActive) continuation.resumeWithException(GattOperationException("transport_disposed", "Session is closed")) }
    }
    /** Negotiates an ATT MTU through the same per-device ordered queue as reads and writes. */
    suspend fun requestMtu(role: DeviceRole, mtu: Int): Int = suspendCancellableCoroutine { continuation ->
        if (closed.get()) { continuation.resumeWithException(GattOperationException("transport_disposed", "Session is closed")); return@suspendCancellableCoroutine }
        if (mtu !in 23..517) { continuation.resumeWithException(GattOperationException("invalid_mtu", "MTU must be between 23 and 517")); return@suspendCancellableCoroutine }
        try { executor.execute {
            if (!continuation.isActive) return@execute
            if (closed.get()) { continuation.resumeWithException(GattOperationException("transport_disposed", "Session is closed")); return@execute }
            val link = session.snapshot().links.firstOrNull { it.role == role && it.phase == dev.h82.evenrealities.bindings.LinkPhase.READY }
            if (link == null) { continuation.resumeWithException(GattOperationException("not_connected", "Device is not connected")); return@execute }
            val queue = mtuQueue.getOrPut(role) { ArrayDeque() }
            if (queue.size + (queued[role]?.size ?: 0) + (readQueue[role]?.size ?: 0) >= queueLimit) { continuation.resumeWithException(GattOperationException("queue_overflow", "GATT queue is full")); return@execute }
            val request = PendingMtu(link.deviceId, link.generation, mtu, ++nextQueueOrder, continuation)
            queue.addLast(request)
            continuation.invokeOnCancellation { try { executor.execute { mtuQueue[role]?.remove(request) } } catch (_: RejectedExecutionException) { } }
            runNext(role)
        } } catch (_: RejectedExecutionException) { if (continuation.isActive) continuation.resumeWithException(GattOperationException("transport_disposed", "Session is closed")) }
    }
    /** Returns the discovered GATT inventory of the current ready generation. */
    suspend fun discoveredGatt(role: DeviceRole): Map<java.util.UUID, Set<java.util.UUID>> = submit {
        val link = session.snapshot().links.firstOrNull { it.role == role && it.phase == dev.h82.evenrealities.bindings.LinkPhase.READY }
            ?: throw GattOperationException("not_connected", "Device is not connected")
        transport.discoveredGatt(link.deviceId)?.mapValues { it.value.toSet() }?.toMap()
            ?: throw GattOperationException("unsupported", "GATT inventory is unavailable")
    }
    fun performAction(actionId: String, payloadJson: String = "{}") { ensureOpen(); dispatch {
        clock(); session.enqueueAction(actionId, payloadJson)
    } }
    /** Returns on acceptance. Settings writes/refreshes are queued; observe deviceSettings for completion or failure. */
    suspend fun submitAction(actionId: String, payloadJson: String = "{}"): Unit = submit { session.enqueueAction(actionId, payloadJson) }
    /** Await this setting's firmware acknowledgement. Cancellation cannot recall an in-flight GATT write. */
    suspend fun applySetting(actionId: String, payloadJson: String = "{}"): SettingAcknowledgement {
        val ticket = submit(onUndelivered = { abandoned: SettingTicket ->
            runCatching { abandoned.cancel() }; runCatching { abandoned.close() }
        }) { session.submitSetting(actionId, payloadJson) }
        return awaitSettingTicket(ticket)
    }
    /** The SDK validates the pinned bundle before any firmware update is started. */
    suspend fun startG2FirmwareUpdate(role: DeviceRole, version: String, bundle: ByteArray) {
        val copy = bundle.copyOf()
        submit { session.startG2FirmwareUpdate(role, version, copy); installationEpoch++; installationPeers = null }
    }
    /** Starts an installation using a dedicated firmware link after the current link is released. */
    suspend fun startG2FirmwareInstall(role: DeviceRole, deviceId: String, version: String, bundle: ByteArray) {
        val copy = bundle.copyOf()
        submit {
            val links = session.snapshot().links
            val peers = G2RecoveryPeers.fromReadyLinks(links)
            session.startG2FirmwareInstall(role, deviceId, version, copy)
            installationEpoch++; installationPeers = peers
        }
    }
    /** Reconnects the original lenses and returns only the SDK's fresh installation readback. */
    suspend fun reconnectG2AndVerifyInstallation(): dev.h82.evenrealities.bindings.G2Installation = installationRecoveryMutex.withLock {
        val plan = submit {
            val result = session.snapshot().g2Installation ?: throw GattOperationException("not_accepted", "No accepted installation is available")
            val peers = installationPeers ?: throw GattOperationException("missing_peer", "The original lens pair is unavailable")
            G2RecoveryPlan(installationEpoch, peers, result.expectedVersion)
        }
        suspend fun ensureCurrent() = submit {
            val installation = session.snapshot().g2Installation
            if (installationEpoch != plan.epoch || installation == null || installation.expectedVersion != plan.expectedVersion)
                throw GattOperationException("stale_installation", "The installation changed during verification")
        }
        suspend fun connectOriginal(role: DeviceRole, id: String, previousGeneration: ULong) {
            val released = submit {
                val state = session.snapshot()
                if (installationEpoch != plan.epoch || state.g2Installation == null)
                    throw GattOperationException("stale_installation", "The installation changed during verification")
                val link = state.links.firstOrNull { it.role == role } ?: throw GattOperationException("not_connected", "Lens state is unavailable")
                if (link.phase == dev.h82.evenrealities.bindings.LinkPhase.READY && link.deviceId == id && link.generation == previousGeneration) {
                    session.disconnect(role); true
                } else false
            }
            if (released) withTimeout(120_000) { snapshot.first { state ->
                state.closed || state.g2Installation == null || state.links.firstOrNull { it.role == role }?.phase == dev.h82.evenrealities.bindings.LinkPhase.IDLE
            } }
            val generation = submit {
                val state = session.snapshot()
                if (installationEpoch != plan.epoch || state.g2Installation == null)
                    throw GattOperationException("stale_installation", "The installation changed during verification")
                val link = state.links.firstOrNull { it.role == role } ?: throw GattOperationException("not_connected", "Lens state is unavailable")
                if (link.phase == dev.h82.evenrealities.bindings.LinkPhase.READY) {
                    if (link.deviceId != id) throw GattOperationException("wrong_device", "A different lens is connected")
                    link.generation
                } else {
                    if (link.phase !in setOf(dev.h82.evenrealities.bindings.LinkPhase.IDLE, dev.h82.evenrealities.bindings.LinkPhase.FAILED)) {
                        if (link.deviceId != id) throw GattOperationException("wrong_device", "A different lens is connecting")
                    } else { clock(); session.connect(role, id) }
                    session.snapshot().links.first { it.role == role }.generation
                }
            }
            val state = withTimeout(120_000) { snapshot.first { value ->
                val link = value.links.firstOrNull { it.role == role }
                value.closed || value.g2Installation == null || link == null || link.generation != generation ||
                    link.phase in setOf(dev.h82.evenrealities.bindings.LinkPhase.READY, dev.h82.evenrealities.bindings.LinkPhase.FAILED)
            } }
            val link = state.links.firstOrNull { it.role == role }
            if (state.closed || state.g2Installation == null || link == null || link.generation != generation ||
                link.deviceId != id || link.phase != dev.h82.evenrealities.bindings.LinkPhase.READY ||
                (role == DeviceRole.G2_RIGHT && !link.authenticated))
                throw GattOperationException("reconnect_failed", "Could not authenticate the original lens")
            ensureCurrent()
        }
        recoverG2Installation(plan, ::connectOriginal, ::ensureCurrent, {
            val reply = withTimeout(60_000) { applySetting("action.settings.g2-refresh-config") }
            if (!reply.ok) throw GattOperationException("readback_failed", "The glasses did not confirm the settings readback")
        }, {
            submit { session.snapshot().g2Installation ?: throw GattOperationException("stale_installation", "The installation was cleared") }
        })
    }
    /** Delivers a native notification lifecycle or capture event to the shared policy. */
    suspend fun notificationHostEvent(operation: String, payloadJson: String): String = submit { session.notificationHostEvent(operation, payloadJson) }
    /** Safe capture metadata; microphone samples are returned only by [takeEvenAiCapture]. */
    suspend fun evenAiSnapshot(): String = submit { session.evenAiSnapshot() }
    /** Consume one completed shared G2 microphone capture. */
    suspend fun takeEvenAiCapture(): ByteArray? = submit { session.takeEvenAiCapture() }
    suspend fun setGoMoreAutoSetupEnabled(enabled: Boolean) = submit { session.setGomoreAutoSetupEnabled(enabled) }
    suspend fun submitGoMoreSetupKey(key: String): ULong = submit { session.submitGomoreSetupKey(key) }
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T> submit(onUndelivered: (T) -> Unit = {}, block: () -> T): T = suspendCancellableCoroutine { continuation ->
        if (closed.get()) { continuation.resumeWithException(GattOperationException("transport_disposed", "Session is closed")); return@suspendCancellableCoroutine }
        try {
            executor.execute {
                if (!continuation.isActive) return@execute
                if (closed.get()) { if (continuation.isActive) continuation.resumeWithException(GattOperationException("transport_disposed", "Session is closed")); return@execute }
                try {
                    clock(); val result = block(); drain(); emitEvents(); _snapshot.value = session.snapshot(); _deviceSettings.value = session.deviceSettings(); _notificationState.value = session.notificationSnapshotJson()
                    if (continuation.isActive) continuation.resume(result) { _, undelivered, _ -> onUndelivered(undelivered) }
                    else onUndelivered(result)
                } catch (e: Exception) {
                    _error.value = e.message ?: "Session failed"; _snapshot.value = session.snapshot(); _deviceSettings.value = session.deviceSettings(); _notificationState.value = session.notificationSnapshotJson()
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
            }
        } catch (e: RejectedExecutionException) { if (continuation.isActive) continuation.resumeWithException(e) }
    }
    fun sendG2(role: DeviceRole, service: UByte, payload: ByteArray, syncBoth: Boolean = true) = dispatch {
        session.sendG2(role, service, payload, syncBoth)
    }
    fun sendR1(module: UByte, command: UByte, subcommand: UByte, payload: ByteArray, status: UByte = 0u) = dispatch {
        session.sendR1(module, command, subcommand, payload, status)
    }
    fun clearError() { _error.value = null }
    private fun isCurrent(role: DeviceRole, generation: ULong) = session.snapshot().links.any { it.role == role && it.generation == generation }
    private val listener = object : GattTransport.Listener {
        override fun modeledRingBindingSupported(supported: Boolean) = dispatch {
            session.setModeledRingBindingSupported(supported)
        }
        override fun discovered(id: String, name: String, rssi: Int) = dispatch {
            val role = classifyDevice(name) ?: return@dispatch
            devices[id] = role
            session.reportDiscovered(role, id, name, rssi)
        }
        override fun discoveredAddress(id: String, address: String) = dispatch {
            devices[id]?.let { session.reportDeviceAddress(it, id, address) }
        }
        override fun connected(id: String, generation: ULong, mtu: Int) = dispatch {
            devices[id]?.let { role ->
                session.reportConnected(role, generation, mtu.toUShort())
                if (role != DeviceRole.R1) {
                    val capability = transport.g2OtaCapabilities(id)
                    session.reportG2OtaCapability(role, generation, capability.supported, capability.batch)
                }
            }
        }
        override fun disconnected(id: String, generation: ULong, error: String?) = dispatch {
            devices[id]?.let { role ->
                val failure = forcedFailures.remove(id to generation)
                if (!isCurrent(role, generation)) return@let
                clearQueued(role); inFlight.remove(role); failRaw(role, error ?: failure ?: "Disconnected"); session.reportDisconnected(role, generation, error ?: failure)
            }
        }
        override fun transportLost(id: String, generation: ULong, detail: String, retryable: Boolean) = dispatch {
            devices[id]?.let { role ->
                if (!isCurrent(role, generation)) return@let
                clearQueued(role); inFlight.remove(role); failRaw(role, detail); session.reportTransportLost(role, generation, detail, retryable)
            }
        }
        override fun subscribed(id: String, generation: ULong, error: String?) = dispatch {
            devices[id]?.let { role ->
                val effect = inFlight[role] ?: return@let
                if (effect.kind != EffectKind.SUBSCRIBE || effect.generation != generation || effect.deviceId != id) return@let
                session.reportSubscribed(role, generation, error)
                inFlight.remove(role)
                if (error != null) {
                    clearQueued(role)
                    disconnectFailedLink(role, id, generation, error)
                } else runNext(role)
            }
        }
        override fun wrote(id: String, generation: ULong, error: String?) = dispatch {
            devices[id]?.let { role ->
                val effect = inFlight[role] ?: return@let
                if (effect.kind != EffectKind.WRITE || effect.generation != generation || effect.deviceId != id) return@let
                val waiter = rawWaiters.remove(effect.effectId)?.second
                val isRaw = waiter != null || unobservedRaw.remove(effect.effectId) != null
                session.reportEffectResult(effect.effectId, generation, error)
                waiter?.let { waiter ->
                    if (waiter is kotlinx.coroutines.CancellableContinuation<*> && !waiter.isActive) return@let
                    if (error == null) waiter.resume(Unit) else waiter.resumeWithException(GattOperationException(if (isWriteTimeout(error)) "write_timeout" else "write_failed", error))
                }
                inFlight.remove(role)
                if (error != null) {
                    val ready = session.snapshot().links.any { it.role == role && it.generation == generation && it.phase == dev.h82.evenrealities.bindings.LinkPhase.READY }
                    if (isRaw && !isWriteTimeout(error) && ready) {
                        if (waiter == null) _error.value = "GATT write failed"
                        runNext(role)
                    } else {
                        clearQueued(role)
                        if (isRaw && isWriteTimeout(error) && ready) {
                            session.reportDisconnected(role, generation, error)
                            failRaw(role, error)
                            transport.disconnect(id)
                        } else disconnectFailedLink(role, id, generation, error)
                    }
                } else runNext(role)
            }
        }
        override fun notification(id: String, generation: ULong, characteristic: String, data: ByteArray) = notification(id, generation, characteristic, data, null)
        override fun notification(id: String, generation: ULong, characteristic: String, data: ByteArray, sequence: ULong?) = dispatch {
            devices[id]?.let {
                if (!isCurrent(it, generation)) return@let
                val time = transport.nowMillis()
                session.receiveNotification(it, generation, characteristic, data, time)
                _notifications.tryEmit(DeviceNotification(it, characteristic, data.copyOf(), time, sequence))
                _traffic.tryEmit(GattTraffic("rx", it, id, characteristic, data.copyOf(), time, sequence))
            }
        }
        override fun failure(message: String) = dispatch { session.stopScan(); _error.value = message }
        override fun diagnostic(message: String) = dispatch { _error.value = message }
    }
    private fun disconnectFailedLink(role: DeviceRole, id: String, generation: ULong, error: String) {
        val failed = session.snapshot().links.any { it.role == role && it.generation == generation && it.phase == dev.h82.evenrealities.bindings.LinkPhase.FAILED }
        if (failed) {
            forcedFailures[id to generation] = error
            transport.disconnect(id)
        }
    }
    private fun failRaw(role: DeviceRole, error: String) {
        val code = if (closed.get()) "transport_disposed" else if (isWriteTimeout(error)) "write_timeout" else "disconnected"
        val reads = readQueue.remove(role)?.toList().orEmpty() + listOfNotNull(activeReads.remove(role))
        reads.forEach { request -> if (request.continuation.isActive) request.continuation.resumeWithException(GattOperationException(code, error)) }
        val mtus = mtuQueue.remove(role)?.toList().orEmpty() + listOfNotNull(activeMtus.remove(role))
        mtus.forEach { request -> if (request.continuation.isActive) request.continuation.resumeWithException(GattOperationException(code, error)) }
        val ids = rawWaiters.filterValues { it.first == role }.keys.toList()
        ids.forEach { id -> rawWaiters.remove(id)?.second?.let { waiter ->
            if (waiter !is kotlinx.coroutines.CancellableContinuation<*> || waiter.isActive) waiter.resumeWithException(GattOperationException(code, error))
        } }
        unobservedRaw.entries.removeAll { it.value == role }
    }
    private fun drain() {
        if (draining) return
        draining = true
        try {
            while (true) {
                val effects = session.drainEffects()
                if (effects.isEmpty()) break
                val batchCounts = effects.filter { it.kind == EffectKind.SUBSCRIBE || it.kind == EffectKind.WRITE }
                    .mapNotNull { it.role }.groupingBy { it }.eachCount()
                val rejected = batchCounts.filter { (role, count) ->
                    val pending = (queued[role]?.size ?: 0) + (readQueue[role]?.size ?: 0) + (mtuQueue[role]?.size ?: 0)
                    val immediate = if (role !in inFlight && role !in activeReads && role !in activeMtus) 1 else 0
                    pending + count > queueLimit + immediate
                }.keys
                effects.forEach { effect ->
                    when (effect.kind) {
                        EffectKind.START_SCAN -> transport.startScan(listener)
                        EffectKind.STOP_SCAN -> transport.stopScan()
                        EffectKind.CONNECT -> {
                            effect.role?.let { devices[effect.deviceId] = it }
                            if (effect.firmwareProfile) transport.connectFirmware(effect.deviceId, effect.generation, listener)
                            else transport.connect(effect.deviceId, effect.generation, listener)
                        }
                        EffectKind.DISCONNECT -> {
                            if (effect.firmwareProfile) {
                                var releaseError: String? = null
                                try {
                                    effect.role?.let { clearQueued(it); inFlight.remove(it); failRaw(it, "Disconnected") }
                                    transport.disconnect(effect.deviceId)
                                } catch (_: Exception) { releaseError = "Transport cleanup failed" }
                                finally { session.reportG2FirmwareRelease(effect.effectId, releaseError) }
                            } else {
                                effect.role?.let { clearQueued(it); inFlight.remove(it); failRaw(it, "Disconnected") }
                                transport.disconnect(effect.deviceId)
                            }
                        }
                        EffectKind.BOND -> effect.role?.let { role ->
                            transport.bond(effect.deviceId) { error -> dispatch { session.reportBonded(role, effect.generation, error) } }
                        }
                        EffectKind.UNBOND -> effect.role?.let { role ->
                            transport.unbond(effect.deviceId) { error -> dispatch { session.reportUnbonded(role, effect.generation, error) } }
                        }
                        EffectKind.SUBSCRIBE, EffectKind.WRITE -> effect.role?.let {
                            val queue = queued.getOrPut(it) { ArrayDeque() }
                            if (it in rejected) {
                                val error = "GATT queue is full"
                                if (effect.kind == EffectKind.WRITE) session.reportEffectResult(effect.effectId, effect.generation, error)
                                else session.reportSubscribed(it, effect.generation, error)
                                rawWaiters.remove(effect.effectId)?.second?.let { waiter ->
                                    if (waiter !is kotlinx.coroutines.CancellableContinuation<*> || waiter.isActive) waiter.resumeWithException(GattOperationException("queue_overflow", error))
                                }
                                unobservedRaw.remove(effect.effectId)
                            } else { effectOrder[effect] = ++nextQueueOrder; queue.addLast(effect); runNext(it) }
                        }
                    }
                }
            }
        } finally { draining = false }
    }
    private fun runNext(role: DeviceRole) {
        if (role in inFlight || role in activeReads || role in activeMtus) return
        val nextRead = readQueue[role]?.firstOrNull()
        val nextEffect = queued[role]?.firstOrNull()
        val nextMtu = mtuQueue[role]?.firstOrNull()
        val effectSequence = nextEffect?.let { effectOrder[it] } ?: Long.MAX_VALUE
        val readSequence = nextRead?.order ?: Long.MAX_VALUE
        val mtuSequence = nextMtu?.order ?: Long.MAX_VALUE
        if (nextMtu != null && mtuSequence < minOf(readSequence, effectSequence)) {
            val request = requireNotNull(mtuQueue[role]?.removeFirstOrNull())
            if (!request.continuation.isActive) { runNext(role); return }
            activeMtus[role] = request
            transport.requestMtu(request.id, request.mtu) { negotiated, error -> dispatch {
                if (activeMtus[role] !== request) return@dispatch
                activeMtus.remove(role)
                val valid = error == null && negotiated != null && negotiated in 23..517 && isCurrent(role, request.generation) &&
                    runCatching { session.setMtu(role, request.generation, negotiated.toUShort()) }.isSuccess
                if (request.continuation.isActive) {
                    if (error != null) request.continuation.resumeWithException(error)
                    else if (valid) request.continuation.resume(requireNotNull(negotiated))
                    else request.continuation.resumeWithException(GattOperationException("mtu_failed", "Invalid negotiated MTU"))
                }
                runNext(role)
            } }
            return
        }
        val read = if (nextRead != null && readSequence < effectSequence) readQueue[role]?.removeFirstOrNull() else null
        if (read != null) {
            if (!read.continuation.isActive) { runNext(role); return }
            activeReads[role] = read
            transport.read(read.id, read.characteristic) { data, error -> dispatch {
                if (activeReads[role] !== read) return@dispatch
                activeReads.remove(role)
                if (read.continuation.isActive) {
                    if (error != null) read.continuation.resumeWithException(error)
                    else if (data != null) read.continuation.resume(data.copyOf())
                    else read.continuation.resumeWithException(GattOperationException("read_failed", "Read returned no data"))
                }
                runNext(role)
            } }
            return
        }
        val effect = queued[role]?.removeFirstOrNull() ?: return
        effectOrder.remove(effect)
        val raw = rawWaiters[effect.effectId]?.second as? kotlinx.coroutines.CancellableContinuation<*>
        if (raw != null || unobservedRaw.containsKey(effect.effectId)) {
            if (raw != null && !raw.isActive) {
                session.cancelUnsubmittedRawEffect(effect.effectId, effect.generation)
                rawWaiters.remove(effect.effectId)
                runNext(role)
                return
            }
            if (!session.markRawEffectSubmitted(effect.effectId, effect.generation)) {
                rawWaiters.remove(effect.effectId)
                unobservedRaw.remove(effect.effectId)
                if (raw?.isActive == true) raw.resumeWithException(GattOperationException("stale_connection", "Connection is no longer active"))
                runNext(role)
                return
            }
        }
        inFlight[role] = effect
        when (effect.kind) {
            EffectKind.SUBSCRIBE -> transport.subscribe(effect.deviceId, effect.characteristic)
            EffectKind.WRITE -> {
                _traffic.tryEmit(GattTraffic("tx", role, effect.deviceId, effect.characteristic, effect.data.copyOf(), transport.nowMillis()))
                if (effect.otaBlock) transport.writeOtaBlock(effect.deviceId, effect.characteristic, effect.data)
                else transport.write(effect.deviceId, effect.characteristic, effect.data, effect.withResponse)
            }
            else -> error("Unexpected queued operation")
        }
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        r1Updater.close()
        val completed = CountDownLatch(1)
        val cleanup = Runnable {
            try {
                session.shutdown()
                _snapshot.value = session.snapshot(); _deviceSettings.value = session.deviceSettings(); _notificationState.value = session.notificationSnapshotJson()
                drain(); DeviceRole.entries.forEach { failRaw(it, "Session closed") }
            } finally {
                try { transport.close() } finally {
                    session.close()
                    executor.shutdown()
                    completed.countDown()
                }
            }
        }
        if (Thread.currentThread() === sessionThread) cleanup.run()
        else {
            executor.execute(cleanup)
            try { check(completed.await(10, TimeUnit.SECONDS)) { "Session did not close within 10 seconds" } }
            catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw e }
        }
    }
}

private fun isWriteTimeout(error: String): Boolean = error == "Write timed out" || error == "Bridge write timed out"

/** Offsets at the actual instants preserve transitions across the sleep interval. */
internal fun clockOffsets(now: Instant, zone: ZoneId): Pair<Int, Int> =
    zone.rules.getOffset(now).totalSeconds / 60 to zone.rules.getOffset(now.minusSeconds(8 * 60 * 60L)).totalSeconds / 60

internal suspend fun awaitSettingTicket(ticket: SettingTicket): SettingAcknowledgement = try {
    ticket.awaitResult()
} catch (e: CancellationException) {
    runCatching { ticket.cancel() }
    throw e
} finally {
    runCatching { ticket.close() }
}
