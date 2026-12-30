package dev.h82.evenrealities.example

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class ModelUnavailable : IOException("The host Apple Intelligence model is unavailable.")

/** Opt-in bridge from the original app. HTTP is limited to local emulator/loopback hosts. */
internal class HostInference(base: String, private val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).callTimeout(90, TimeUnit.SECONDS).build()) {
    private val url = base.trim().trimEnd('/').toHttpUrl().also {
        require(it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null && it.encodedPath == "/") { "Enter a host origin without credentials, path, query, or fragment." }
        require(it.isHttps || it.host in setOf("10.0.2.2", "127.0.0.1", "localhost", "::1")) { "Use HTTPS or an emulator/loopback address." }
    }
    suspend fun answer(question: String) = request("generate", JSONObject().put("instruction", "Answer the question concisely.").put("text", question))
    suspend fun translate(text: String, language: String) = request("generate", JSONObject().put("instruction", "Translate into $language. Return only the translation.").put("text", text))
    suspend fun summarize(transcript: String) = request("generate", JSONObject().put("instruction", "Summarize the conversation concisely.").put("text", transcript))
    suspend fun transcribe(pcm: ByteArray, language: String?) : String {
        require(pcm.isNotEmpty()) { "No decoded G2 microphone audio is available." }
        val encoded = java.util.Base64.getEncoder().encodeToString(pcm)
        return request("transcribe", JSONObject().put("pcm", encoded).apply { if (!language.isNullOrBlank()) put("language", language) })
    }
    private suspend fun request(path: String, body: JSONObject): String = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url.newBuilder().addPathSegment(path).build()).post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) { if (continuation.isActive) continuation.resumeWithException(error) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        val content = it.body?.string().orEmpty()
                        if (it.code == 503 && runCatching { JSONObject(content).optString("code") }.getOrNull() == "ERR_MODEL_UNAVAILABLE") throw ModelUnavailable()
                        if (!it.isSuccessful) throw IOException("Local inference failed (HTTP ${it.code}).")
                        val text = runCatching { JSONObject(content).opt("text") as? String }.getOrNull()?.trim().orEmpty()
                        if (text.isEmpty()) throw IOException("Local inference returned no text.")
                        if (continuation.isActive) continuation.resume(text)
                    }
                } catch (error: Exception) { if (continuation.isActive) continuation.resumeWithException(error) }
            }
        })
    }
}

internal data class InferenceAnswer(val text: String, val fallback: String? = null)
/** A phone recording can only be sent after capture and cleanup have finished. */
internal suspend fun transcribeStoppedPhone(microphone: PhoneMicrophone, host: HostInference): String? =
    microphone.stoppedPcmOrNull()?.let { host.transcribe(it, null) }

internal suspend fun answerWithFallback(question: String, mock: (String) -> String = ::mockAnswer, generate: suspend () -> String): InferenceAnswer {
    try {
        val answer = generate()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        return InferenceAnswer(answer)
    }
    catch (e: ModelUnavailable) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        return InferenceAnswer(mock(question), e.message)
    }
}
