package dev.h82.evenrealities.example

import kotlinx.coroutines.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class FirmwareDownloadTest {
    private fun downloader(code: Int, body: String): FirmwareDownload {
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("test").body(body.toResponseBody()).build()
        }.build()
        return FirmwareDownload(client)
    }
    @Test fun httpsExactLengthSucceedsAndHttpIsRejected() = runBlocking {
        assertArrayEquals("abc".toByteArray(), downloader(200, "abc").fetch("https://cdn.example.test/file", 3))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { downloader(200, "abc").fetch("http://cdn.example.test/file", 3) } }
        Unit
    }
    @Test fun redirectsAndWrongSizedResponsesAreNotAccepted() = runBlocking {
        assertThrows(java.io.IOException::class.java) { runBlocking { downloader(302, "").fetch("https://cdn.example.test/file", 3) } }
        assertThrows(java.io.IOException::class.java) { runBlocking { downloader(200, "abcd").fetch("https://cdn.example.test/file", 3) } }
        assertThrows(java.io.IOException::class.java) { runBlocking { downloader(200, "a").fetch("https://cdn.example.test/file", 3) } }
        Unit
    }
    @Test fun cancellationCancelsTheUnderlyingHttpCall() = runBlocking {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val finished = CountDownLatch(1)
        val cancelled = AtomicBoolean(false)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            entered.countDown()
            try {
                check(release.await(5, TimeUnit.SECONDS))
                cancelled.set(chain.call().isCanceled())
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("test").body("abc".toResponseBody()).build()
            } finally { finished.countDown() }
        }.build()
        val job = launch { FirmwareDownload(client).fetch("https://cdn.example.test/file", 3) }
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            job.cancelAndJoin()
        } finally { release.countDown() }
        assertTrue(withContext(Dispatchers.IO) { finished.await(5, TimeUnit.SECONDS) })
        assertTrue(cancelled.get())
    }
    @Test fun socketTimeoutIsReportedWithoutUrlOrCredentials() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { throw java.net.SocketTimeoutException("private-detail") }.build()
        val error = assertThrows(FirmwareDownloadTimeoutException::class.java) {
            runBlocking { FirmwareDownload(client).fetch("https://cdn.example.test/file", 3) }
        }
        assertEquals("Firmware download timed out.", error.message)
        Unit
    }
    @Test fun networkFailureDoesNotExposeUrlOrCredentials() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { throw java.io.IOException("private-token https://private.example/") }.build()
        val error = assertThrows(java.io.IOException::class.java) {
            runBlocking { FirmwareDownload(client).fetch("https://cdn.example.test/file", 3) }
        }
        assertEquals("Firmware download failed.", error.message)
        Unit
    }
}
