package dev.h82.evenrealities.example

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class HostInferenceTest {
    @Test fun hostRequestAndTranscriptMatchOriginal() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{\"text\":\"  hello  \"}"))
            server.start()
            val host = HostInference(server.url("/").toString())
            assertEquals("hello", host.transcribe(byteArrayOf(0, -1, -128, 127), "en"))
            val req = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/transcribe", req.path)
            val body = JSONObject(req.body.readUtf8())
            assertEquals("AP+Afw==", body.getString("pcm")); assertEquals("en", body.getString("language"))
        }
    }
    @Test fun conversationSummaryUsesHostProviderAndRealTranscript() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{\"text\":\" Real summary \"}")); server.start()
            val host = HostInference(server.url("/").toString())
            assertEquals("Real summary", host.summarize("Recognized speech"))
            val request = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/generate", request.path)
            val body = JSONObject(request.body.readUtf8())
            assertEquals("Recognized speech", body.getString("text"))
            assertTrue(body.getString("instruction").contains("Summarize"))
        }
    }
    @Test fun errorsDoNotBecomeMockAnswers() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setBody("{\"text\":\"  \"}"))
            server.enqueue(MockResponse().setResponseCode(503).setBody("{\"code\":\"ERR_MODEL_UNAVAILABLE\"}"))
            server.start(); val host = HostInference(server.url("/").toString())
            assertTrue(runCatching { host.answer("hello") }.exceptionOrNull() is IOException)
            assertTrue(runCatching { host.answer("hello") }.exceptionOrNull()?.message?.contains("no text") == true)
            assertTrue(runCatching { host.answer("hello") }.exceptionOrNull() is ModelUnavailable)
        }
    }
    @Test fun cancellingRequestStopsPendingCall() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)); server.start()
            val pending = async { HostInference(server.url("/").toString()).answer("hello") }
            yield()
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            pending.cancelAndJoin(); assertTrue(pending.isCancelled)
        }
    }
    @Test fun blocksUnencryptedRemoteHostAndCredentials() {
        assertThrows(IllegalArgumentException::class.java) { HostInference("http://example.com") }
        assertThrows(IllegalArgumentException::class.java) { HostInference("https://user:password@example.com") }
    }
    @Test fun onlyUnavailableModelUsesLabeledMockAndNextTurnRetries() = runBlocking {
        var calls = 0
        val first = answerWithFallback("hello", mock = { "local mock AI" }) { calls++; throw ModelUnavailable() }
        assertTrue(first.text.contains("local mock AI")); assertEquals("The host Apple Intelligence model is unavailable.", first.fallback)
        val second = answerWithFallback("hello") { calls++; "Apple answer" }
        assertEquals("Apple answer", second.text); assertNull(second.fallback); assertEquals(2, calls)
        val failure = runCatching { answerWithFallback("hello") { throw IOException("503") } }.exceptionOrNull()
        assertTrue(failure is IOException && failure !is ModelUnavailable)
    }

    @Test fun cancelledUnavailableRequestDoesNotReturnFallback() = runBlocking {
        val pending = async {
            answerWithFallback("hello") {
                currentCoroutineContext().cancel()
                throw ModelUnavailable()
            }
        }
        pending.join()
        assertTrue(pending.isCancelled)
    }

    @Test fun cancelledProviderCannotReturnLateSuccess() = runBlocking {
        val pending = async {
            answerWithFallback("hello") {
                currentCoroutineContext().cancel()
                "late answer"
            }
        }
        pending.join()
        assertTrue(pending.isCancelled)
    }

}
