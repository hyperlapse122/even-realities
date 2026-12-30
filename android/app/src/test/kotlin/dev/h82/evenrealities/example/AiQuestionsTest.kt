package dev.h82.evenrealities.example

import android.content.Context
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiQuestionsTest {
    private class Port(var capture: ByteArray? = null) : AiPort {
        val sent = mutableListOf<Pair<String, JSONObject>>()
        var refusal: String? = null
        var takes = 0
        override val emulator = true
        override suspend fun submit(action: String, payload: String) {
            sent += action.substringAfterLast("g2-even-ai-") to JSONObject(payload)
            refusal?.let { throw IllegalArgumentException(it) }
        }
        override suspend fun takeCapture(): ByteArray? { takes++; return capture.also { capture = null } }
    }
    private val preferences = InferencePreferences(RuntimeEnvironment.getApplication().getSharedPreferences("test", Context.MODE_PRIVATE))
    private val monitor = AiMonitor(ConversationHistory({}))
    private fun ready(source: String) = """{"mic":{"captureReady":true,"captureSource":"$source"}}"""
    private fun wake() {
        monitor.linkChanged(4u, ready = true, error = null)
        monitor.received(4u, """{"commandId":1,"sessionId":77,"ctrl":{"status":1}}""")
    }
    private suspend fun AiQuestions.settled() = withTimeout(5_000) { while (running) delay(5) }
    private fun host(vararg texts: String, test: suspend CoroutineScope.(MockWebServer) -> Unit) = MockWebServer().use { server ->
        texts.forEach { server.enqueue(MockResponse().setBody(JSONObject().put("text", it).toString())) }
        server.start(); preferences.hostEnabled = true; preferences.endpoint = server.url("/").toString()
        runBlocking { test(server) }
    }
    private fun MockWebServer.next() = requireNotNull(takeRequest(5, TimeUnit.SECONDS)).let { it.path to JSONObject(it.body.readUtf8()) }

    @Test fun theHostIsOffUntilTheUserEnablesIt() = MockWebServer().use { server -> runBlocking {
        server.start(); preferences.endpoint = server.url("/").toString()
        val port = Port(byteArrayOf(1, 0)); val questions = AiQuestions(monitor, this, port, preferences)
        assertFalse(questions.hostEnabled); assertNull(preferences.host())
        wake(); questions.linkChanged(4u, ready = true)
        assertFalse(port.sent.last().second.getBoolean("enable"))
        questions.askGlasses(); assertEquals(AiQuestions.HOST_REQUIRED, monitor.status); assertEquals(0, port.takes)
        questions.ask("hello"); questions.settled()
        assertTrue(questions.answer, questions.answer.contains("local mock AI")); assertEquals(0, server.requestCount)
    } }

    @Test fun listensForQuestionsOncePerConnectionAndFollowsTheSwitch() = runBlocking {
        val port = Port(); val questions = AiQuestions(monitor, this, port, preferences)
        questions.enableHost(true); assertTrue(port.sent.isEmpty())
        repeat(2) { questions.linkChanged(4u, ready = true) }
        questions.enableHost(false); questions.linkChanged(4u, ready = false); questions.linkChanged(5u, ready = true)
        assertEquals(listOf("set-auto-capture" to true, "set-auto-capture" to false, "set-auto-capture" to false), port.sent.filter { it.first != "initialize" }.map { it.first to it.second.getBoolean("enable") })
    }

    @Test fun voiceWakeIsPreparedBeforeListeningOncePerConnectionAndRetriedAfterARefusal() = runBlocking {
        val port = Port(); val questions = AiQuestions(monitor, this, port, preferences)
        repeat(2) { questions.linkChanged(4u, ready = true) }
        assertEquals(listOf("initialize", "set-auto-capture"), port.sent.map { it.first })
        assertTrue("the emulator keeps a session from before an app restart", port.sent.first().second.getBoolean("renode"))
        port.sent.clear(); port.refusal = "busy"; questions.linkChanged(5u, ready = true)
        port.refusal = null; port.sent.clear(); questions.linkChanged(5u, ready = true)
        assertEquals("initialize", port.sent.first().first)
    }

    @Test fun aSpokenQuestionIsTranscribedAnsweredAndSentOnce() = host("Fresh question", "Local answer") { server ->
        val port = Port(byteArrayOf(0, -1, -128, 127)); val questions = AiQuestions(monitor, this, port, preferences)
        wake(); questions.linkChanged(4u, ready = true); port.sent.clear()
        questions.observe(ready("voice")); questions.settled(); questions.observe(ready("voice"))
        val (path, body) = server.next(); assertEquals("/transcribe", path); assertEquals("AP+Afw==", body.getString("pcm"))
        assertEquals("/generate" to "Fresh question", server.next().let { it.first to it.second.getString("text") })
        assertEquals(2, server.requestCount)
        assertEquals("Fresh question", questions.question); assertEquals("Local answer", questions.answer)
        val (action, sent) = port.sent.single()
        assertEquals("ask-mock", action); assertEquals(77, sent.getLong("sessionId"))
        assertEquals("Fresh question", sent.getString("question")); assertEquals("Local answer", sent.getString("answer"))
    }

    @Test fun audioThatAnotherFeatureRequestedIsLeftAlone() = host { server ->
        val port = Port(byteArrayOf(1, 0)); val questions = AiQuestions(monitor, this, port, preferences); wake()
        questions.observe(ready("timed")); questions.observe(ready("recent")); questions.observe("""{"mic":{"captureReady":false,"captureSource":null}}""")
        assertEquals(0, port.takes); assertFalse(questions.running); assertEquals(0, server.requestCount)
    }

    @Test fun glassesQuestionUsesTheAudioSinceTheWakeAndExplainsWhyItCannot() = host("지금 몇 시야?", "Local answer") { server ->
        val port = Port(byteArrayOf(9, 0)); val questions = AiQuestions(monitor, this, port, preferences)
        wake(); questions.linkChanged(4u, ready = true); port.sent.clear()
        port.refusal = "detail=no_recent_audio"; questions.askGlasses(); assertTrue(monitor.status, monitor.status.startsWith("No recent glasses audio"))
        port.refusal = "detail=recent_audio_too_quiet"; questions.askGlasses(); assertTrue(monitor.status, "too quiet" in monitor.status)
        assertEquals(0, port.takes); assertEquals(0, server.requestCount)
        port.refusal = null; questions.askGlasses(); questions.settled()
        assertEquals("CQA=", server.next().second.getString("pcm"))
        assertEquals("지금 몇 시야?", questions.question); assertEquals("Local answer", questions.answer)
        assertEquals(listOf("capture-recent", "capture-recent", "capture-recent", "ask-mock"), port.sent.map { it.first })
    }

    @Test fun cancellingStopsTheProviderAndSendsNothing() = MockWebServer().use { server -> runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)); server.start()
        preferences.hostEnabled = true; preferences.endpoint = server.url("/").toString()
        val port = Port(byteArrayOf(1, 0)); val questions = AiQuestions(monitor, this, port, preferences)
        wake(); questions.linkChanged(4u, ready = true); port.sent.clear()
        questions.observe(ready("voice"))
        withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
        questions.cancel(); questions.settled()
        assertEquals("Cancelled.", monitor.status); assertTrue(port.sent.isEmpty()); assertTrue(questions.turns.isEmpty())
    } }

    @Test fun stoppedPhoneAudioBecomesAQuestion() = host("Phone question", "Answer to Phone question") { server ->
        val data = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val input = object : PhonePcmInput {
            override fun start(silenced: () -> Unit) {}
            override fun read(buffer: ByteArray): Int { val next = data.take(); next.copyInto(buffer); return next.size }
            override fun stop() { data.offer(byteArrayOf()) }
            override fun release() {}
        }
        val mic = PhoneMicrophone(this, { input }, permission = object : MicPermissionGate {
            override suspend fun current() = MicPermission.GRANTED
            override suspend fun request() = MicPermission.GRANTED
        })
        val questions = AiQuestions(monitor, this, null, preferences)
        try {
            mic.start(); data.put(byteArrayOf(1, 0, 2, 0))
            withTimeout(5_000) { while (mic.state.value.retainedBytes != 4) delay(5) }
            questions.askPhone(mic); assertFalse(questions.running); assertEquals(0, server.requestCount)
            mic.stop(); withTimeout(5_000) { while (mic.state.value.running) delay(5) }
            questions.askPhone(mic); questions.settled()
            assertEquals("AQACAA==", server.next().second.getString("pcm"))
            assertEquals("Answer to Phone question", questions.answer)
        } finally { mic.close() }
    }
}
