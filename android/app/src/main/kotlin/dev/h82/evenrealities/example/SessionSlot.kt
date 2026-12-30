package dev.h82.evenrealities.example

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Longer than the SDK's own ten-second limit, so a slow close can still finish. */
internal const val SESSION_CLOSE_LIMIT_MS = 11_000L

/** The next session opens after the previous one closes. A close that fails or hangs cannot block it forever. */
internal class SessionSlot(
    private val limitMs: Long = SESSION_CLOSE_LIMIT_MS,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val lock = Mutex()
    private val closers = CoroutineScope(SupervisorJob() + dispatcher)

    /** [release] detaches the current session, so nobody uses it while it closes. */
    suspend fun replace(release: () -> AutoCloseable?, open: () -> Unit) = lock.withLock {
        val previous = release()
        if (previous != null) withContext(NonCancellable) {
            val closing = closers.launch { closeQuietly(previous) }
            withTimeoutOrNull(limitMs) { closing.join() }
        }
        currentCoroutineContext().ensureActive()
        open()
    }
}

/** The session is already detached, so a failure to close has no one left to act on it. */
internal fun closeQuietly(session: AutoCloseable?) {
    try { session?.close() } catch (_: Exception) { }
}
