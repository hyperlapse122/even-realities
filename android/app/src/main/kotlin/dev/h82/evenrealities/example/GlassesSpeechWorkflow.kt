package dev.h82.evenrealities.example

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class SpeechMode { TRANSCRIBE, CONVERSATE }
/** [fallback] says why a mock summary replaced the provider's summary. */
internal data class SpeechResult(val transcript: String, val summary: String?, val demo: Boolean, val fallback: String? = null)
internal val SPEECH_DEMO = mapOf(SpeechMode.TRANSCRIBE to "This is a transcription demo.", SpeechMode.CONVERSATE to "This is a conversation demo.")

/** Provider failures are surfaced; demo mode never invokes capture or a provider. */
internal suspend fun runGlassesSpeech(
    mode: SpeechMode,
    demo: Boolean,
    capture: suspend () -> ByteArray,
    transcribe: suspend (ByteArray) -> String,
    summarize: suspend (String) -> String,
    send: suspend (SpeechResult) -> Unit,
): SpeechResult {
    if (demo) return startSpeech(mode, SPEECH_DEMO.getValue(mode), null, send)
    val pcm = capture()
    currentCoroutineContext().ensureActive()
    require(pcm.isNotEmpty()) { "No decoded glasses audio was captured." }
    val text = transcribe(pcm).trim().also { require(it.isNotEmpty()) { "Speech recognition returned no text." } }
    return startSpeech(mode, text, summarize, send)
}

/** Sends a transcript. Only an unavailable model gets a mock summary, and the transcript is kept. */
internal suspend fun startSpeech(
    mode: SpeechMode, transcript: String, summarize: (suspend (String) -> String)?, send: suspend (SpeechResult) -> Unit,
): SpeechResult {
    currentCoroutineContext().ensureActive()
    val mock = { text: String -> dev.h82.evenrealities.bindings.mockConversateSummary(listOf(text)) }
    val summary = when {
        mode != SpeechMode.CONVERSATE -> null
        summarize == null -> InferenceAnswer(mock(transcript))
        else -> answerWithFallback(transcript, mock) { summarize(transcript).trim().also { require(it.isNotEmpty()) { "The provider returned no summary." } } }
    }
    currentCoroutineContext().ensureActive()
    val result = SpeechResult(transcript, summary?.text, summarize == null, summary?.fallback)
    send(result)
    return result
}

/** A session-backed capture delegates microphone ownership to the common SDK. */
internal interface GlassesCaptureApi {
    suspend fun start()
    suspend fun snapshot(): String
    suspend fun take(): ByteArray?
    suspend fun cancel()
}

/** The timeout measures real time, because the glasses do not follow the UI clock. */
internal suspend fun captureGlassesSpeech(session: dev.h82.evenrealities.EvenRealities): ByteArray = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
    captureGlassesSpeech(object : GlassesCaptureApi {
        override suspend fun start() { session.submitAction("action.ai.g2-even-ai-start-capture", """{"durationMs":4000}""") }
        override suspend fun snapshot(): String = session.evenAiSnapshot()
        override suspend fun take(): ByteArray? = session.takeEvenAiCapture()
        override suspend fun cancel() { session.submitAction("action.ai.g2-even-ai-cancel-capture") }
    })
}

internal suspend fun captureGlassesSpeech(api: GlassesCaptureApi, pause: suspend () -> Unit = { kotlinx.coroutines.delay(100) }): ByteArray {
    var started = false
    var completed = false
    try {
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            api.start()
            started = true
        }
        return kotlinx.coroutines.withTimeout(30_000) {
            while (true) {
                val state = org.json.JSONObject(api.snapshot())
                val mic = state.optJSONObject("mic") ?: throw IllegalStateException("Microphone status is unavailable.")
                if (mic.optBoolean("captureReady")) {
                    val pcm = api.take() ?: throw IllegalStateException("Captured audio is unavailable.")
                    completed = true
                    return@withTimeout pcm
                }
                if (!mic.optBoolean("capturing") && !mic.optBoolean("pending")) {
                    throw IllegalStateException("Glasses audio capture failed. Check the connection and retry.")
                }
                pause()
            }
            @Suppress("UNREACHABLE_CODE") byteArrayOf()
        }
    } finally {
        if (started && !completed) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            runCatching { api.cancel() }
        }
    }
}
