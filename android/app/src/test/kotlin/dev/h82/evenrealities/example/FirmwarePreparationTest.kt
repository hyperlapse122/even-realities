package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.FirmwareRequest
import dev.h82.evenrealities.bindings.FirmwareRequestException
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class FirmwarePreparationTest {
    @Test fun cancellingOneWaiterDoesNotCancelTheSharedDownload() = runBlocking {
        val root = Files.createTempDirectory("firmware-shared-test").toFile()
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val calls = AtomicInteger(); val cancelled = AtomicBoolean(true)
        val client = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            calls.incrementAndGet(); entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
            cancelled.set(chain.call().isCanceled())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("test")
                .body(ByteArray(4_627_169).toResponseBody()).build()
        }.build()
        val download = FirmwareDownload(client)
        val firstRequest = FirmwareRequest(root.absolutePath, DeviceRole.G2_RIGHT, "2.5.1.12")
        val secondRequest = FirmwareRequest(root.absolutePath, DeviceRole.G2_LEFT, "2.5.1.12")
        try {
            val first = async(start = CoroutineStart.UNDISPATCHED) { prepareOfficialFirmware(firstRequest, download) }
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            val second = async(start = CoroutineStart.UNDISPATCHED) { runCatching { prepareOfficialFirmware(secondRequest, download) } }
            first.cancelAndJoin(); release.countDown()
            val outcome = withTimeout(15_000) { second.await() }
            assertTrue(outcome.isFailure) // bytes have correct size but intentionally fail the pinned hash
            assertEquals(1, calls.get()); assertFalse(cancelled.get())
            assertNull(secondRequest.readCache())
        } finally { release.countDown(); firstRequest.close(); secondRequest.close(); root.deleteRecursively() }
        Unit
    }
    @Test fun lastWaiterCancellationStopsTheNativeCall() = runBlocking {
        for ((role, version) in listOf(DeviceRole.G2_RIGHT to "2.5.1.12", DeviceRole.R1 to "2.5.1.0007")) {
            val root = Files.createTempDirectory("firmware-last-test").toFile()
            val entered = CountDownLatch(1); val release = CountDownLatch(1); val finished = CountDownLatch(1); val cancelled = AtomicBoolean(false)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                entered.countDown()
                try {
                    check(release.await(10, TimeUnit.SECONDS)); cancelled.set(chain.call().isCanceled())
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("test").body(ByteArray(4_627_169).toResponseBody()).build()
                } finally { finished.countDown() }
            }.build()
            val request = FirmwareRequest(root.absolutePath, role, version)
            try {
                val waiter = async(start = CoroutineStart.UNDISPATCHED) { prepareOfficialFirmware(request, FirmwareDownload(client)) }
                assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
                waiter.cancelAndJoin()
                // awaitStop is asynchronous; synchronize on OkHttp call cancellation rather than elapsed time.
                withTimeout(5_000) { while (!client.dispatcher.runningCalls().any { it.isCanceled() }) yield() }
                release.countDown()
                assertTrue(withContext(Dispatchers.IO) { finished.await(5, TimeUnit.SECONDS) })
                assertTrue(cancelled.get())
            } finally { release.countDown(); request.close(); root.deleteRecursively() }
        }
    }
    @Test fun nativeTimeoutReachesAllWaitersAsTimeout() = runBlocking {
        val root = Files.createTempDirectory("firmware-timeout-test").toFile()
        val client = OkHttpClient.Builder().addInterceptor { throw java.net.SocketTimeoutException("private") }.build()
        val request = FirmwareRequest(root.absolutePath, DeviceRole.G2_RIGHT, "2.5.1.12")
        try {
            val failure = runCatching { withTimeout(10_000) { prepareOfficialFirmware(request, FirmwareDownload(client)) } }.exceptionOrNull()
            assertTrue(failure is FirmwareRequestException.Timeout)
            assertEquals("Firmware download timed out. Try again.", firmwarePreparationError(failure as Exception))
        } finally { request.close(); root.deleteRecursively() }
    }
    @Test fun httpStatusPreservesRetryabilityAndDoesNotFollowRedirects() = runBlocking {
        for ((status, retryable) in listOf(404 to false, 429 to true, 302 to false)) {
            val root = Files.createTempDirectory("firmware-http-test").toFile()
            val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("test").body(byteArrayOf().toResponseBody()).build()
            }.build()
            try {
                FirmwareRequest(root.absolutePath, DeviceRole.G2_RIGHT, "2.5.1.12").use { request ->
                    val failure = runCatching { withTimeout(10_000) { prepareOfficialFirmware(request, FirmwareDownload(client)) } }.exceptionOrNull()
                    assertTrue(failure is FirmwareRequestException.HttpStatus)
                    val http = failure as FirmwareRequestException.HttpStatus
                    assertEquals(status.toUShort(), http.status); assertEquals(retryable, http.retryable)
                }
            } finally { root.deleteRecursively() }
        }
    }
    @Test fun truncatedAndOversizedSourcesRemainDistinct() = runBlocking {
        for ((size, larger) in listOf(1 to false, 4_627_170 to true)) {
            val root = Files.createTempDirectory("firmware-size-test").toFile()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("test").body(ByteArray(size).toResponseBody()).build()
            }.build()
            try {
                FirmwareRequest(root.absolutePath, DeviceRole.G2_RIGHT, "2.5.1.12").use { request ->
                    val failure = runCatching { withTimeout(10_000) { prepareOfficialFirmware(request, FirmwareDownload(client)) } }.exceptionOrNull()
                    assertTrue(failure is FirmwareRequestException.SourceSizeMismatch)
                    assertEquals(larger, (failure as FirmwareRequestException.SourceSizeMismatch).larger)
                    assertNull(request.readCache())
                }
            } finally { root.deleteRecursively() }
        }
    }
    @Test fun offlineMissDoesNotStartAnyDownload() = runBlocking {
        val root = Files.createTempDirectory("firmware-offline-test").toFile()
        try {
            FirmwareRequest(root.absolutePath, DeviceRole.G2_RIGHT, "2.5.1.12").use { request ->
                val failure = runCatching { prepareOfflineFirmware(request) }.exceptionOrNull()
                assertTrue(failure is FirmwareRequestException.OfflineMiss)
                assertEquals("No cached firmware is available offline.", firmwarePreparationError(failure as Exception))
            }
        } finally { root.deleteRecursively() }
    }
}
