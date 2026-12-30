package dev.h82.evenrealities.example

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class GlassesSpeechWorkflowTest {
    @Test fun failureThenExplicitDemoThenRetryUsesProviderOnlyForRealRequests() = runBlocking {
        for (mode in SpeechMode.entries) {
            var calls = 0; var failed = true; val sent = mutableListOf<SpeechResult>()
            suspend fun run(demo: Boolean) = runGlassesSpeech(mode, demo, { byteArrayOf(1, 0) }, {
                calls++; if (failed) throw IOException("Recognizer unavailable") else "Recognized speech"
            }, { "Real summary" }, { sent += it })
            assertTrue(runCatching { run(false) }.exceptionOrNull() is IOException)
            assertTrue(sent.isEmpty())
            val demo = run(true); assertTrue(demo.demo); assertEquals(1, calls)
            failed = false
            val actual = run(false); assertEquals("Recognized speech", actual.transcript); assertFalse(actual.demo)
            if (mode == SpeechMode.CONVERSATE) assertEquals("Real summary", actual.summary)
            assertEquals(2, calls); assertEquals(listOf(demo, actual), sent)
        }
    }
    @Test fun anUnavailableModelKeepsTheTranscriptWithALabelledMockSummary() = runBlocking {
        val sent = mutableListOf<SpeechResult>()
        startSpeech(SpeechMode.CONVERSATE, "Meet at the station", { throw ModelUnavailable() }, { sent += it })
        val result = sent.single()
        assertEquals("Meet at the station", result.transcript); assertFalse(result.demo)
        assertEquals(dev.h82.evenrealities.bindings.mockConversateSummary(listOf("Meet at the station")), result.summary)
        assertEquals(ModelUnavailable().message, result.fallback)
    }
    @Test fun failedSummaryIsNotSentAsASuccessfulConversation() = runBlocking {
        var sent = false
        val error = runCatching {
            runGlassesSpeech(SpeechMode.CONVERSATE, false, { byteArrayOf(1, 0) }, { "Recognized speech" },
                { throw IOException("summary unavailable") }, { sent = true })
        }.exceptionOrNull()
        assertTrue(error is IOException); assertFalse(sent)
    }
    @Test fun captureWaitsForReadyConsumesOnceAndReleasesOnCancellation() = runBlocking {
        class Capture : GlassesCaptureApi {
            var starts = 0; var cancels = 0; var takes = 0; var ready = false
            override suspend fun start() { starts++ }
            override suspend fun snapshot() = if (ready) """{"mic":{"captureReady":true}}""" else """{"mic":{"capturing":true}}"""
            override suspend fun take(): ByteArray { takes++; return byteArrayOf(3, 4) }
            override suspend fun cancel() { cancels++ }
        }
        val success = Capture()
        assertArrayEquals(byteArrayOf(3, 4), captureGlassesSpeech(success) { success.ready = true })
        assertEquals(1, success.starts); assertEquals(1, success.takes); assertEquals(0, success.cancels)
        val cancelled = Capture()
        val waiting = kotlinx.coroutines.CompletableDeferred<Unit>()
        val operation = async { captureGlassesSpeech(cancelled) { waiting.complete(Unit); kotlinx.coroutines.awaitCancellation() } }
        waiting.await(); operation.cancel(); operation.join()
        assertEquals(1, cancelled.starts); assertEquals(0, cancelled.takes); assertEquals(1, cancelled.cancels)
    }
    @Test fun cancellationDuringStartStillReleasesAcceptedCapture() = runBlocking {
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        var cancelled = 0
        val api = object : GlassesCaptureApi {
            override suspend fun start() { entered.complete(Unit); release.await() }
            override suspend fun snapshot() = """{"mic":{"capturing":true}}"""
            override suspend fun take(): ByteArray? = null
            override suspend fun cancel() { cancelled++ }
        }
        val operation = async { captureGlassesSpeech(api) }
        entered.await(); operation.cancel(); release.complete(Unit); operation.join()
        assertEquals(1, cancelled)
    }
    @Test fun rejectedCaptureDoesNotCancelAnotherOwner() = runBlocking {
        var cancelled = false
        val busy = object : GlassesCaptureApi {
            override suspend fun start() { throw IllegalStateException("busy") }
            override suspend fun snapshot() = error("unexpected")
            override suspend fun take(): ByteArray? = error("unexpected")
            override suspend fun cancel() { cancelled = true }
        }
        assertTrue(runCatching { captureGlassesSpeech(busy) }.isFailure)
        assertFalse(cancelled)
    }
    @Test fun cancellationBeforeProviderResultNeverSends() = runBlocking {
        var sent = false
        val child = async {
            runGlassesSpeech(SpeechMode.TRANSCRIBE, false, { byteArrayOf(1, 0) }, {
                currentCoroutineContext().cancel(); "late result"
            }, { "summary" }, { sent = true })
        }
        try { child.await() } catch (_: CancellationException) { }
        assertFalse(sent)
    }
}
