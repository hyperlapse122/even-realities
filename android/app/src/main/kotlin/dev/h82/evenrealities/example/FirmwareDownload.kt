package dev.h82.evenrealities.example

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class FirmwareHttpStatusException(val status: Int) : IOException("Firmware server returned HTTP $status.")
internal class FirmwareSourceSizeException(val larger: Boolean) : IOException("Firmware source size mismatch.")
internal class FirmwareDownloadTimeoutException : IOException("Firmware download timed out.")
private fun safeDownloadFailure(error: Exception): IOException = when (error) {
    is java.net.SocketTimeoutException -> FirmwareDownloadTimeoutException()
    is java.io.InterruptedIOException -> if (error.message?.contains("timeout", ignoreCase = true) == true) FirmwareDownloadTimeoutException() else IOException("Firmware download failed.")
    is FirmwareHttpStatusException -> error
    is FirmwareSourceSizeException -> error
    else -> IOException("Firmware download failed.")
}

/** Downloads only an explicitly requested pinned source; integrity is checked by the Rust cache. */
internal class FirmwareDownload(private val client: OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false).followSslRedirects(false).callTimeout(2, TimeUnit.MINUTES).build()) {
    suspend fun fetch(url: String, expectedSize: Long): ByteArray {
        require(expectedSize in 1..8_000_000) { "Invalid firmware source size." }
        val request = try { Request.Builder().url(url).header("Accept-Encoding", "identity").build() } catch (_: IllegalArgumentException) { throw IOException("Invalid firmware source.") }
        require(request.url.isHttps && request.url.username.isEmpty() && request.url.password.isEmpty()) { "Firmware source must use HTTPS." }
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(safeDownloadFailure(e))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val bytes = response.use {
                            if (it.code != 200) throw FirmwareHttpStatusException(it.code)
                            val body = it.body ?: throw IOException("Firmware response is empty.")
                            if (body.contentLength() >= 0 && body.contentLength() != expectedSize) throw FirmwareSourceSizeException(body.contentLength() > expectedSize)
                            val out = ByteArrayOutputStream(expectedSize.toInt())
                            val input = body.byteStream(); val buffer = ByteArray(8192)
                            while (true) {
                                if (!continuation.isActive) throw IOException("Firmware download cancelled.")
                                val n = input.read(buffer); if (n < 0) break
                                if (out.size().toLong() + n > expectedSize) throw FirmwareSourceSizeException(true)
                                out.write(buffer, 0, n)
                            }
                            if (out.size().toLong() != expectedSize) throw FirmwareSourceSizeException(false)
                            out.toByteArray()
                        }
                        if (continuation.isActive) continuation.resume(bytes)
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(safeDownloadFailure(e))
                    }
                }
            })
        }
    }
}

/** A shared loader survives cancellation of the caller that happened to claim it. */
private object FirmwareAcquisitionWorker {
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    val downloader = FirmwareDownload()

    fun start(loader: dev.h82.evenrealities.bindings.FirmwareLoader, url: String, size: Long, network: FirmwareDownload) {
        scope.launch {
            kotlinx.coroutines.coroutineScope {
                val work = async {
                    try {
                        if (!loader.checkCache()) {
                            val source = network.fetch(url, size)
                            loader.provide(source)
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: FirmwareHttpStatusException) { loader.reportHttpStatus(e.status.toUShort()) }
                    catch (e: FirmwareSourceSizeException) { loader.reportSizeMismatch(e.larger) }
                    catch (e: Exception) { loader.fail(e is FirmwareDownloadTimeoutException) }
                }
                val stop = launch { if (loader.awaitStop()) work.cancel() }
                try { work.await() }
                catch (_: kotlinx.coroutines.CancellationException) { }
                finally { stop.cancelAndJoin(); loader.close() }
            }
        }
    }
}

internal val officialDownloads: FirmwareDownload get() = FirmwareAcquisitionWorker.downloader

/** Join the shared cache/download; cancelling one caller leaves other waiters intact. */
internal suspend fun prepareOfficialFirmware(
    request: dev.h82.evenrealities.bindings.FirmwareRequest,
    downloader: FirmwareDownload = officialDownloads,
): dev.h82.evenrealities.bindings.AcquiredFirmware {
    val size = request.sourceSize()
    require(size in 1uL..8_000_000uL) { "Firmware source size exceeds the limit." }
    val url = request.sourceUrl()
    val acquisition = request.beginAcquisition()
    try {
        acquisition.takeLoader()?.let { FirmwareAcquisitionWorker.start(it, url, size.toLong(), downloader) }
        return acquisition.awaitResult()
    } finally {
        acquisition.cancel()
        acquisition.close()
    }
}

/** Offline lookup never starts a download and distinguishes a miss from a damaged cache. */
internal suspend fun prepareOfflineFirmware(request: dev.h82.evenrealities.bindings.FirmwareRequest): dev.h82.evenrealities.bindings.FirmwareFiles =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { request.readOffline() }
