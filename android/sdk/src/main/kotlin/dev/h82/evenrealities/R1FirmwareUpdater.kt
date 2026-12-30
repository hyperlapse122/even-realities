package dev.h82.evenrealities

import dev.h82.evenrealities.bindings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.coroutines.coroutineContext

/** The progress reflects acknowledged firmware bytes, not bytes merely queued to Bluetooth. */
data class R1UpdateStatus(val stage: String = "Idle", val progress: R1DfuProgress? = null, val error: String? = null, val retries: List<R1DfuEvent> = emptyList(), val notices: List<R1DfuNotice> = emptyList())

/** Drives the shared Rust DFU state machines using the selected transport. */
internal class R1FirmwareUpdater(private val transport: GattTransport, private val disconnectSession: suspend () -> Unit, private val createTransfer: (String, ByteArray, ByteArray) -> R1FirmwareTransfer = ::R1FirmwareTransfer) : AutoCloseable {
    private sealed interface Event {
        data class Connected(val id: String, val generation: ULong, val mtu: Int) : Event
        data class Disconnected(val id: String, val generation: ULong, val error: String?) : Event
        data class Subscribed(val id: String, val generation: ULong, val error: String?) : Event
        data class Wrote(val id: String, val generation: ULong, val error: String?) : Event
        data class Notification(val id: String, val generation: ULong, val characteristic: String, val data: ByteArray) : Event
        data class Failure(val message: String) : Event
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _status = MutableStateFlow(R1UpdateStatus())
    val status: StateFlow<R1UpdateStatus> = _status.asStateFlow()
    private var job: Job? = null
    private var closed = false
    private val retiring = mutableSetOf<Job>()

    @Synchronized fun start(peer: String, version: String, init: ByteArray, app: ByteArray, bridge: Boolean) {
        check(!closed) { "R1 updater is closed" }
        check(job == null) { "R1 update already running" }
        require(peer.isNotBlank())
        val initCopy = init.copyOf(); val appCopy = app.copyOf()
        val predecessors = retiring.toList()
        _status.value = R1UpdateStatus(stage = "Validating")
        val running = scope.launch(start = CoroutineStart.LAZY) {
            predecessors.joinAll()
            coroutineContext.ensureActive()
            runUpdate(peer, version, initCopy, appCopy, bridge)
        }
        job = running
        running.invokeOnCompletion {
            synchronized(this) {
                // A cancelled job may never enter runUpdate.
                if (job === running) {
                    job = null
                    _status.value = _status.value.copy(stage = "Cancelled")
                }
            }
        }
        running.start()
    }
    @Synchronized fun cancel() { job?.cancel() }
    /** Reset only the operation observed at entry; later operations remain independent. */
    fun beginReset(): Job? = synchronized(this) {
            val current = job
            job = null
            if (current != null) {
                retiring.add(current)
                current.invokeOnCompletion { synchronized(this) { retiring.remove(current) } }
            }
            _status.value = R1UpdateStatus()
            current?.cancel()
            current
    }
    private fun now(): ULong = (System.nanoTime() / 1_000_000L).coerceAtLeast(0).toULong()
    private suspend fun runUpdate(peer: String, version: String, init: ByteArray, app: ByteArray, bridge: Boolean) {
        val owner = requireNotNull(coroutineContext[Job])
        fun publish(value: R1UpdateStatus) { synchronized(this) { if (job === owner) _status.value = value } }
        val events = Channel<Event>(Channel.UNLIMITED)
        var currentPeer: String? = null
        var entry: R1DfuEntry? = null
        var transfer: R1FirmwareTransfer? = null
        var terminal: R1UpdateStatus? = null
        val listener = object : GattTransport.Listener {
            override fun discovered(id: String, name: String, rssi: Int) = Unit
            override fun connected(id: String, generation: ULong, mtu: Int) { events.trySend(Event.Connected(id, generation, mtu)) }
            override fun disconnected(id: String, generation: ULong, error: String?) { events.trySend(Event.Disconnected(id, generation, error)) }
            override fun subscribed(id: String, generation: ULong, error: String?) { events.trySend(Event.Subscribed(id, generation, error)) }
            override fun wrote(id: String, generation: ULong, error: String?) { events.trySend(Event.Wrote(id, generation, error)) }
            override fun notification(id: String, generation: ULong, characteristic: String, data: ByteArray) { events.trySend(Event.Notification(id, generation, characteristic, data.copyOf())) }
            override fun failure(message: String) { events.trySend(Event.Failure(message)) }
        }
        try {
            // Validate both pinned artifacts before disconnecting an existing session.
            transfer = createTransfer(version, init, app)
            entry = if (bridge) R1DfuEntry.withTiming(peer, now(), 300u, 0u, 0u) else R1DfuEntry(peer, now())
            var started: ULong? = null
            var connectedMtu = 0
            var connected = false
            while (true) {
                coroutineContext.ensureActive()
                val effect = entry.effect(now())
                val state = entry.progress()
                if (state.phase == R1DfuEntryPhase.READY) break
                check(state.phase == R1DfuEntryPhase.RUNNING) { state.error ?: "R1 bootloader entry failed" }
                if (effect == null) continue
                publish(R1UpdateStatus(stage = effect.kind.name))
                if (now() >= effect.readyAtMs && started != effect.ticket) {
                    started = effect.ticket
                    when (effect.kind) {
                        R1DfuEntryEffectKind.DISCONNECT_SESSION -> { disconnectSession(); entry.complete(effect.ticket, effect.generation, R1DfuEntryOutcome.SUCCEEDED, null, null, now()) }
                        R1DfuEntryEffectKind.CONNECT_BUTTONLESS, R1DfuEntryEffectKind.CONNECT_BOOTLOADER -> { currentPeer = effect.peer; connected = false; transport.connectFirmware(effect.peer, effect.generation, listener) }
                        R1DfuEntryEffectKind.SUBSCRIBE_BUTTONLESS, R1DfuEntryEffectKind.SUBSCRIBE_BOOTLOADER -> transport.subscribe(effect.peer, requireNotNull(effect.characteristic))
                        R1DfuEntryEffectKind.ENTER_BUTTONLESS -> transport.write(effect.peer, requireNotNull(effect.characteristic), effect.data, effect.withResponse)
                        R1DfuEntryEffectKind.AWAIT_DISCONNECT -> Unit
                        R1DfuEntryEffectKind.DISCONNECT_BUTTONLESS -> { if (connected) transport.disconnect(effect.peer); connected = false; entry.complete(effect.ticket, effect.generation, R1DfuEntryOutcome.SUCCEEDED, null, null, now()) }
                        R1DfuEntryEffectKind.VERIFY_MTU -> entry.complete(effect.ticket, effect.generation, if (connectedMtu >= effect.minimumMtu.toInt()) R1DfuEntryOutcome.SUCCEEDED else R1DfuEntryOutcome.FAILED, null, if (connectedMtu >= effect.minimumMtu.toInt()) null else "Bootloader MTU is below ${effect.minimumMtu}", now())
                    }
                }
                val event = withTimeoutOrNull(100) { events.receive() } ?: continue
                val current = entry.effect(now()) ?: continue
                fun complete(outcome: R1DfuEntryOutcome, error: String? = null) { entry.complete(current.ticket, current.generation, outcome, null, error, now()) }
                when (event) {
                    is Event.Connected -> if (event.id == current.peer && event.generation == current.generation && current.kind in setOf(R1DfuEntryEffectKind.CONNECT_BUTTONLESS, R1DfuEntryEffectKind.CONNECT_BOOTLOADER)) {
                        connected = true; connectedMtu = event.mtu
                        val required = requireNotNull(current.characteristic)
                        val presence = transport.characteristicPresence(event.id, required)
                        val packet = if (current.kind == R1DfuEntryEffectKind.CONNECT_BOOTLOADER) transport.characteristicPresence(event.id, "8ec90002-f315-4f60-9fb8-838830daea50") else CharacteristicPresence.PRESENT
                        when {
                            presence == CharacteristicPresence.ABSENT && current.kind == R1DfuEntryEffectKind.CONNECT_BUTTONLESS -> complete(R1DfuEntryOutcome.CHARACTERISTIC_MISSING)
                            presence != CharacteristicPresence.PRESENT || packet != CharacteristicPresence.PRESENT -> complete(R1DfuEntryOutcome.FAILED, "Required firmware characteristic is unavailable or unknown")
                            else -> complete(R1DfuEntryOutcome.SUCCEEDED)
                        }
                    }
                    is Event.Disconnected -> if (event.id == current.peer && event.generation == current.generation) { connected = false; if (!entry.disconnected(event.generation, now())) complete(R1DfuEntryOutcome.FAILED, event.error ?: "Firmware link disconnected") }
                    is Event.Subscribed -> if (event.id == current.peer && event.generation == current.generation && current.kind in setOf(R1DfuEntryEffectKind.SUBSCRIBE_BUTTONLESS, R1DfuEntryEffectKind.SUBSCRIBE_BOOTLOADER)) complete(if (event.error == null) R1DfuEntryOutcome.SUCCEEDED else R1DfuEntryOutcome.FAILED, event.error)
                    is Event.Wrote -> if (event.id == current.peer && event.generation == current.generation && current.kind == R1DfuEntryEffectKind.ENTER_BUTTONLESS) complete(if (event.error == null) R1DfuEntryOutcome.SUCCEEDED else R1DfuEntryOutcome.FAILED, event.error)
                    is Event.Failure -> complete(R1DfuEntryOutcome.FAILED, event.message)
                    is Event.Notification -> Unit
                }
            }
            val ready = entry.progress(); currentPeer = ready.peer
            var pending: R1DfuWrite? = null
            val retries = mutableListOf<R1DfuEvent>()
            val notices = mutableListOf<R1DfuNotice>()
            while (true) {
                coroutineContext.ensureActive()
                val write = transfer.nextWrite(now())
                retries.addAll(transfer.drainEvents()); if (retries.size > 100) retries.subList(0, retries.size - 100).clear()
                notices.addAll(transfer.drainNotices()); if (notices.size > 100) notices.subList(0, notices.size - 100).clear()
                val progress = transfer.progress(); publish(R1UpdateStatus("Transfer", progress, progress.error, retries.toList(), notices.toList()))
                when (progress.phase) {
                    R1DfuPhase.COMPLETE -> { terminal = R1UpdateStatus("Complete", progress, retries = retries.toList(), notices = notices.toList()); break }
                    R1DfuPhase.FAILED, R1DfuPhase.CANCELLED -> error(progress.error ?: "R1 transfer ${progress.phase}")
                    else -> Unit
                }
                if (write != null) { check(pending == null); pending = write; transport.write(ready.peer, write.characteristic, write.data, write.withResponse) }
                when (val e = withTimeoutOrNull(100) { events.receive() }) {
                    is Event.Wrote -> if (e.id == ready.peer && e.generation == ready.generation && pending != null) { transfer.writeCompleted(pending.ticket, e.error, now()); pending = null }
                    is Event.Notification -> if (e.id == ready.peer && e.generation == ready.generation && e.characteristic.equals("8ec90001-f315-4f60-9fb8-838830daea50", true)) transfer.notification(e.data, now())
                    is Event.Disconnected -> if (e.id == ready.peer && e.generation == ready.generation) error(e.error ?: "Firmware link disconnected")
                    is Event.Failure -> error(e.message)
                    else -> Unit
                }
            }
        } catch (e: CancellationException) {
            runCatching { entry?.cancel() }; runCatching { transfer?.cancel() }
            terminal = synchronized(this) { if (job === owner) _status.value else R1UpdateStatus() }.copy(stage = "Cancelled", progress = transfer?.progress(), error = null)
        } catch (e: Exception) {
            terminal = synchronized(this) { if (job === owner) _status.value else R1UpdateStatus() }.copy(stage = "Failed", progress = transfer?.progress(), error = e.message ?: "Firmware update failed")
        }
        finally {
            runCatching { currentPeer?.let(transport::disconnect) }; runCatching { entry?.close() }; runCatching { transfer?.close() }; events.close()
            synchronized(this) { if (job === owner) { job = null; terminal?.let { _status.value = it } } }
        }
    }
    override fun close() {
        val running = synchronized(this) {
            closed = true
            (retiring + listOfNotNull(job)).toList()
        }
        running.forEach { it.cancel() }
        if (running.isNotEmpty()) runBlocking { running.joinAll() }
        scope.cancel()
    }
}
