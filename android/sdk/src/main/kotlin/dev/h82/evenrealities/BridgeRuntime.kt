package dev.h82.evenrealities

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/** Clock, scheduling and sockets are injected so transport behavior is testable without Android. */
internal interface BridgeRuntime {
    fun open(request: Request, listener: WebSocketListener): WebSocket
    fun schedule(task: Runnable, delayMs: Long)
    fun cancel(task: Runnable)
    fun now(): Long
    fun close()
}
internal class AndroidBridgeRuntime : BridgeRuntime {
    private val handler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder().pingInterval(15, TimeUnit.SECONDS).build()
    override fun open(request: Request, listener: WebSocketListener) = client.newWebSocket(request, listener)
    override fun schedule(task: Runnable, delayMs: Long) { handler.postDelayed(task, delayMs) }
    override fun cancel(task: Runnable) { handler.removeCallbacks(task) }
    override fun now() = System.currentTimeMillis()
    override fun close() { client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }
}
