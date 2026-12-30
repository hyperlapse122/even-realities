package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.BridgeProbeEffect
import dev.h82.evenrealities.bindings.BridgeProbeEvent
import dev.h82.evenrealities.bindings.BridgeProbeResult
import dev.h82.evenrealities.bindings.EmulatorBridgeProbe
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlin.coroutines.resume
import java.util.concurrent.atomic.AtomicBoolean

internal interface ProbeSocket {
    fun send(text: String): Boolean
    fun close()
}
internal interface ProbeSocketEvents {
    fun opened()
    fun message(text: String)
    fun failed(httpStatus: Int?)
}
internal fun interface ProbeSocketFactory {
    fun open(url: String, authorization: String, events: ProbeSocketEvents): ProbeSocket
}
internal class OkHttpProbeSocketFactory(private val client: OkHttpClient = OkHttpClient()) : ProbeSocketFactory {
    override fun open(url: String, authorization: String, events: ProbeSocketEvents): ProbeSocket {
        val request = Request.Builder().url(url).header("Authorization", authorization).build()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = events.opened()
            override fun onMessage(webSocket: WebSocket, text: String) = events.message(text)
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = events.failed(response?.code)
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = events.failed(null)
        })
        return object : ProbeSocket { override fun send(text: String) = socket.send(text); override fun close() = socket.cancel() }
    }
}

/** Executes Rust's probe effects, with a disposable socket and no credential logging. */
internal suspend fun probeEmulatorBridge(url: String, token: String, factory: ProbeSocketFactory = OkHttpProbeSocketFactory()): BridgeProbeResult {
    val engine = EmulatorBridgeProbe()
    val lock = Any()
    val finished = AtomicBoolean(false)
    var socket: ProbeSocket? = null
    val queued = mutableListOf<String>()
    try {
        return withTimeoutOrNull(10_000) {
            suspendCancellableCoroutine { continuation ->
                fun finish(result: BridgeProbeResult) {
                    if (!finished.compareAndSet(false, true)) return
                    val old = synchronized(lock) { socket.also { socket = null; queued.clear() } }
                    old?.close()
                    if (continuation.isActive) continuation.resume(result)
                }
                lateinit var applyEffect: (BridgeProbeEffect?) -> Unit
                val events = object : ProbeSocketEvents {
                    private fun report(event: BridgeProbeEvent) { if (!finished.get()) runCatching { engine.report(event) }.getOrNull()?.let(applyEffect) }
                    override fun opened() = report(BridgeProbeEvent.Opened)
                    override fun message(text: String) = report(BridgeProbeEvent.Message(text))
                    override fun failed(httpStatus: Int?) = report(if (httpStatus != null) BridgeProbeEvent.HandshakeRejected(httpStatus.toUShort()) else BridgeProbeEvent.SocketFailed)
                }
                applyEffect = { effect ->
                    when (effect) {
                        is BridgeProbeEffect.Open -> {
                            try {
                                val opened = factory.open(effect.url, effect.authorization, events)
                                val messages = synchronized(lock) { socket = opened; queued.toList().also { queued.clear() } }
                                if (!continuation.isActive) opened.close()
                                else messages.forEach { if (!opened.send(it)) events.failed(null) }
                            } catch (_: Exception) { events.failed(null) }
                        }
                        is BridgeProbeEffect.Send -> {
                            val active = synchronized(lock) { socket.also { if (it == null) queued.add(effect.text) } }
                            if (active != null && !active.send(effect.text)) events.failed(null)
                        }
                        is BridgeProbeEffect.Close -> finish(effect.result)
                        is BridgeProbeEffect.Complete -> finish(effect.result)
                        null -> Unit
                    }
                }
                continuation.invokeOnCancellation { finished.set(true); synchronized(lock) { socket.also { socket = null; queued.clear() } }?.close() }
                applyEffect(engine.start(url, token))
            }
        } ?: BridgeProbeResult.Rejected("Could not reach the bridge.")
    } finally { finished.set(true); synchronized(lock) { socket.also { socket = null } }?.close(); engine.close() }
}
