package dev.h82.evenrealities.example

import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong

data class HealthCaptureState(val count: UInt = 0u, val summary: String = "No observed ring health data.", val error: String? = null, val history: HealthHistory? = null, val exportReady: Boolean = false,
    /** Oldest first. */
    val sports: List<String> = emptyList())

/** Shares the app's Rust storage; Android chooses the directory and export destination. */
internal class GoMoreController(private val storage: AppStorage, directory: File, private val session: EvenRealities?, private val emulator: Boolean) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val source = if (emulator) HealthSource.RENODE else HealthSource.HARDWARE
    private val ready = CompletableDeferred<Unit>()
    private val clearFence = HealthClearFence()
    private val _state = MutableStateFlow(HealthCaptureState())
    val state = _state.asStateFlow()
    private val _outcome = MutableStateFlow("")
    /** What the last [start]ed task reported. */
    val outcome = _outcome.asStateFlow()
    private var exportReady = File(directory, if (emulator) "go_more_raw_export.renode.tsv" else "go_more_raw_export.hardware.tsv").exists()
    private var cleared = false
    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            session?.events?.collect { event ->
                if (event.role != DeviceRole.R1) return@collect
                val capture = clearFence.capture()
                try {
                    val frame = goMoreFrameFromWire(event.payload, event.receivedAtMs, offset(event.receivedAtMs))
                    if (frame.moduleWire !in 2..3) return@collect
                    ready.await()
                    lock.withLock {
                        if (!clearFence.accepts(capture)) return@withLock
                        try { storage.appendHealth(source, frame); cleared = false; update(null) }
                        catch (e: Exception) { cleared = false; update(e.message ?: "Could not save R1 health data") }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { _state.value = _state.value.copy(error = e.message ?: "Could not save R1 health data") }
            }
        }
        scope.launch {
            session?.snapshot?.map { snapshot -> snapshot.links.firstOrNull { it.role == DeviceRole.R1 } }
                ?.distinctUntilChanged()?.collect {
                    try { ready.await(); lock.withLock { update(_state.value.error) } }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { _state.value = _state.value.copy(error = e.message ?: "Could not refresh ring status") }
                }
        }
        scope.launch {
            val error = try { storage.initializeHealth(source); null } catch (e: Exception) { e.message ?: "Could not open local health data" }
            ready.complete(Unit)
            try { lock.withLock { update(error) } } catch (e: Exception) { _state.value = _state.value.copy(error = error ?: e.message ?: "Could not read local health data") }
        }
    }
    private fun offset(ms: Long): Int = ZoneId.systemDefault().rules.getOffset(Instant.ofEpochMilli(ms)).totalSeconds / 60
    private fun observed(frames: List<GoMoreFrame>, now: Long) = goMoreObservedHealth(now / 1000, frames, offset(now), if (emulator) "R1 frames from Renode emulator" else "R1 observed frames")
    private fun update(error: String?) {
        val now = System.currentTimeMillis(); val frames = storage.healthFrames(source, 200u); val count = storage.healthCount(source)
        val result = observed(frames, now)
        val ring = session?.snapshot?.value?.links?.firstOrNull { it.role == DeviceRole.R1 }
        _state.value = HealthCaptureState(count, if (cleared) "RAW cleared" else result.summary, error, presentR1Health(result, count, frames, ring), exportReady, result.sportSessions.map(::goMoreSportLine))
    }
    suspend fun analyze(): String = withContext(Dispatchers.IO) { lock.withLock {
        ready.await(); storage.initializeHealth(source); update(null); _state.value.summary
    } }
    suspend fun exportRaw(): String = withContext(Dispatchers.IO) { lock.withLock {
        ready.await(); val export = storage.exportHealth(source) ?: error("No saved RAW frames to export")
        exportReady = true; update(null); export.text
    } }
    suspend fun exportReady(): String = withContext(Dispatchers.IO) { lock.withLock {
        ready.await(); val now = System.currentTimeMillis(); val health = observed(storage.healthFrames(source, 200u), now)
        goMoreObservedReadyJson(health, now).also { storage.writeDocument(AppDocument.HEALTH_READY, it) }
    } }
    suspend fun exportSyntheticDemo(seed: String): String = withContext(Dispatchers.IO) { lock.withLock {
        ready.await(); val now = System.currentTimeMillis()
        goMoreSyntheticDemoJson(now / 1000, seed, storage.healthFrames(source, 200u), offset(now), now)
    } }
    /** Example nights. They are never mixed with what the ring reported. */
    suspend fun syntheticNights(seed: String): List<String> = withContext(Dispatchers.IO) { lock.withLock {
        ready.await(); val now = System.currentTimeMillis()
        goMoreSyntheticDemo(now / 1000, seed, storage.healthFrames(source, 200u), offset(now)).sleepNights.map(::goMoreSleepLine)
    } }
    suspend fun clear() {
        clearFence.clear()
        withContext(Dispatchers.IO) { lock.withLock {
            ready.await(); storage.clearHealth(source); exportReady = false; cleared = true; update(null)
        } }
    }
    /** Finishes [task] and keeps its outcome while the screen that asked for it is scrolled away. */
    fun start(failure: String, task: suspend GoMoreController.() -> String) {
        scope.launch {
            _outcome.value = try { task() } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: failure }
        }
    }
    override fun close() { scope.cancel() }
}

/** Fences events queued while asynchronous initial storage loading is in flight. */
internal class HealthClearFence {
    private val generation = AtomicLong()
    fun capture(): Long = generation.get()
    fun clear() { generation.incrementAndGet() }
    fun accepts(capture: Long): Boolean = generation.get() == capture
}
