package dev.h82.evenrealities.example

import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.GattTraffic
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val MAX_CLIENTS = 4
private const val MAX_FRAME_BYTES = 65_536
private const val MAX_PENDING_LINES = 512
internal const val MAX_BRIDGE_LOGS = 300

internal data class LocalBridgeState(val running: Boolean = false, val port: Int = 8765, val clients: Int = 0, val error: String? = null)

private const val MAX_ACTIVITY = 20

internal data class BridgeActivity(val label: String, val summary: String)

/** Explicitly started localhost-only debug server sharing the already selected app session. */
internal class LocalBleBridge(
    private val host: LocalBridgeHost,
    private val openServer: (Int) -> ServerSocket = { port ->
        ServerSocket(port, MAX_CLIENTS, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    },
) : AutoCloseable {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workers = Executors.newCachedThreadPool { Thread(it, "even-local-bridge").apply { isDaemon = true } }
    private val clients = mutableSetOf<Client>()
    private var server: ServerSocket? = null
    private var closed = false
    private var observedSession: EvenRealities? = null
    private var observer: Job? = null
    private val _state = MutableStateFlow(LocalBridgeState())
    val state = _state.asStateFlow()
    private val _activity = MutableStateFlow<List<BridgeActivity>>(emptyList())
    /** Newest first. Holds sizes and outcomes only, never the bytes a client sent. */
    val activity = _activity.asStateFlow()
    private val history = ArrayDeque<JSONObject>()
    private var nextLogId = 1L

    private inner class Client(val socket: Socket) {
        val requests = Job()
        val closed = AtomicBoolean(false)
        val output = BridgeOutput()

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            requests.cancel()
            output.finish()
            // Free the slot first: a peer that sees the end of the connection can reconnect at once,
            // and a bridge that stops meanwhile must not count this client.
            synchronized(lock) {
                if (clients.remove(this)) {
                    updateObserver()
                    publish()
                }
            }
            closeSocket(socket)
        }
    }

    private fun publish(error: String? = null, port: Int = server?.localPort ?: _state.value.port) {
        _state.value = LocalBridgeState(server != null, port, clients.size, error)
    }

    private fun record(label: String, summary: String) {
        _activity.update { (listOf(BridgeActivity(label, summary)) + it).take(MAX_ACTIVITY) }
    }

    private val recorded = object : LocalBridgeHost by host {
        override suspend fun send(role: String, bytes: ByteArray): JSONObject = try {
            host.send(role, bytes).also { record("BRIDGE_RAW_TX", "${it.optString("role", role)} raw write ${bytes.size}B") }
        } catch (e: BridgeFailure) {
            if (e.code == "write_failed") record("BRIDGE_RAW_TX_FAILED", e.message ?: "Raw write failed")
            throw e
        }
    }

    private fun failedToBind(port: Int, reason: String) {
        val message = "Failed to bind localhost:$port: $reason"
        publish(message, port)
        record("BRIDGE_ERROR", message)
    }

    fun start(port: Int = 8765) {
        require(port in 0..65535) { "Invalid port" }
        synchronized(lock) {
            if (closed || server != null) return
            val opened = try {
                openServer(port)
            } catch (e: IOException) {
                failedToBind(port, e.message ?: "Could not start bridge")
                return
            } catch (e: SecurityException) {
                failedToBind(port, e.message ?: "Permission denied")
                return
            }
            server = opened
            publish()
            record("BRIDGE_STARTED", "Sharing this session on 127.0.0.1:${opened.localPort}")
            workers.execute { acceptClients(opened) }
        }
    }

    private fun acceptClients(opened: ServerSocket) {
        while (true) {
            val socket = try {
                opened.accept()
            } catch (e: IOException) {
                synchronized(lock) {
                    if (server === opened) stopLocked(e.message ?: "Could not accept bridge client")
                }
                return
            }
            val accepted = synchronized(lock) {
                when {
                    server !== opened -> null
                    clients.size >= MAX_CLIENTS -> false
                    else -> {
                        val client = Client(socket)
                        clients.add(client)
                        updateObserver()
                        publish()
                        workers.execute { writeClient(client) }
                        workers.execute { readClient(client) }
                        true
                    }
                }
            }
            if (accepted == true) continue
            try {
                if (accepted == false) {
                    val reply = bridgeError(JSONObject.NULL, "too_many_clients", "Too many clients")
                    socket.getOutputStream().write((reply + "\n").toByteArray(Charsets.UTF_8))
                }
            } catch (_: IOException) {
                // The rejected client might already have disconnected.
            } finally {
                closeSocket(socket)
            }
        }
    }

    private fun writeClient(client: Client) {
        try {
            val out = client.socket.getOutputStream().bufferedWriter(Charsets.UTF_8)
            while (!client.closed.get()) {
                val line = client.output.take() ?: break
                out.write(line)
                out.write("\n")
                out.flush()
            }
        } catch (_: IOException) {
            // The peer disconnected or the bridge stopped.
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            client.close()
        }
    }

    private fun readClient(client: Client) {
        try {
            val input = client.socket.getInputStream().buffered()
            val frame = ByteArrayOutputStream()
            while (!client.closed.get()) {
                val byte = input.read()
                if (byte < 0) break
                if (byte == '\n'.code) {
                    val line = try {
                        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(frame.toByteArray())).toString()
                    } catch (_: CharacterCodingException) {
                        null
                    }
                    frame.reset()
                    val reply = when {
                        line == null -> bridgeError(JSONObject.NULL, "parse_error", "Invalid UTF-8")
                        line.isBlank() -> continue
                        else -> runBlocking(client.requests) { handle(line) }
                    }
                    if (!client.output.reply(reply)) {
                        client.close()
                        return
                    }
                } else {
                    if (frame.size() >= MAX_FRAME_BYTES) {
                        client.output.finish(bridgeError(JSONObject.NULL, "line_too_long", "Request line is too long"))
                        return
                    }
                    frame.write(byte)
                }
            }
        } catch (_: IOException) {
            client.close()
        } catch (_: CancellationException) {
            client.close()
        } catch (_: InterruptedException) {
            client.close()
            Thread.currentThread().interrupt()
        } finally {
            client.output.finish()
        }
    }

    internal suspend fun handle(line: String): String = handleBridgeRequest(line, state.value, recorded) { limit ->
        val recent = synchronized(lock) { history.takeLast(limit).asReversed() }
        if (recent.isNotEmpty()) JSONArray(recent) else host.logs(limit)
    }

    fun observe(session: EvenRealities) {
        synchronized(lock) {
            if (closed || observedSession != null) return
            observedSession = session
            updateObserver()
        }
    }

    private fun updateObserver() {
        val session = observedSession ?: return
        if (server == null || clients.isEmpty()) {
            observer?.cancel()
            observer = null
        } else if (observer == null) {
            observer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                session.traffic.collect { publishTraffic(it, coroutineContext.job) }
            }
        }
    }

    internal fun publishTraffic(traffic: GattTraffic) = publishTraffic(traffic, null)

    private fun publishTraffic(traffic: GattTraffic, subscription: Job?) {
        val (opened, recipients) = synchronized(lock) {
            val opened = server ?: return
            if (subscription != null && observer !== subscription) return
            opened to clients.toList()
        }
        val event = bridgeTrafficEvent(traffic) ?: return
        val line = event.toString()
        synchronized(lock) {
            if (server !== opened || subscription != null && observer !== subscription) return
            history.addLast(bridgeLog(nextLogId++, traffic.timeMs, traffic.direction.uppercase(), "GATT",
                event.getString("summary"), event.getString("data")))
            if (history.size > MAX_BRIDGE_LOGS) history.removeFirst()
            recipients.forEach { it.output.event(line) }
        }
    }

    fun stop() = synchronized(lock) { stopLocked() }

    private fun stopLocked(error: String? = null) {
        val opened = server
        server = null
        updateObserver()
        if (opened != null) closeSocket(opened)
        clients.toList().forEach { it.close() }
        history.clear()
        publish(error)
        if (opened != null) {
            if (error == null) record("BRIDGE_STOPPED", "Bridge stopped") else record("BRIDGE_ERROR", error)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            stopLocked()
            observedSession = null
            scope.cancel()
            workers.shutdownNow()
        }
    }
}

private fun closeSocket(socket: AutoCloseable) {
    try {
        socket.close()
    } catch (_: IOException) {
        // The connection is already unusable.
    }
}

/** One writer drains complete lines, with replies taking priority over best-effort events. */
private class BridgeOutput {
    private val lock = ReentrantLock()
    private val ready = lock.newCondition()
    private val replies = ArrayDeque<String>()
    private val events = ArrayDeque<String>()
    private var finished = false

    fun reply(line: String): Boolean = lock.withLock {
        if (finished || replies.size >= MAX_PENDING_LINES) return false
        replies.addLast(line)
        ready.signal()
        true
    }

    fun event(line: String) = lock.withLock {
        if (finished) return
        if (events.size >= MAX_PENDING_LINES) events.removeFirst()
        events.addLast(line)
        ready.signal()
    }

    fun finish(terminalReply: String? = null) = lock.withLock {
        if (finished) return
        finished = true
        if (terminalReply != null) replies.addLast(terminalReply)
        events.clear()
        ready.signal()
    }

    fun take(): String? = lock.withLock {
        while (!finished && replies.isEmpty() && events.isEmpty()) ready.await()
        replies.removeFirstOrNull() ?: events.removeFirstOrNull()
    }
}
