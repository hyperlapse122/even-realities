package dev.h82.evenrealities.example

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The part of the SDK session that a question needs. */
internal interface AiPort {
    val emulator: Boolean
    suspend fun submit(action: String, payload: String = "{}")
    /** Finished glasses audio. Each capture is returned once. */
    suspend fun takeCapture(): ByteArray?
}

private sealed interface QuestionInput {
    data class Typed(val text: String) : QuestionInput
    data class Audio(val pcm: ByteArray) : QuestionInput
    data object Phone : QuestionInput
}

internal class InferencePreferences(private val prefs: android.content.SharedPreferences) {
    /** Audio and questions leave the phone only after the user turns this on. */
    var hostEnabled: Boolean
        get() = prefs.getBoolean("hostEnabled", false)
        set(value) { prefs.edit().putBoolean("hostEnabled", value).apply() }
    var endpoint: String
        get() = prefs.getString("endpoint", null) ?: "http://10.0.2.2:17865"
        set(value) { prefs.edit().putString("endpoint", value).apply() }
    fun host(): HostInference? = if (hostEnabled) HostInference(endpoint) else null
}

/**
 * Asks questions from text, phone audio and glasses audio. It outlives the Talk screen, so that a
 * question spoken to the glasses is answered on every screen.
 */
@Stable
internal class AiQuestions(
    val monitor: AiMonitor, private val scope: CoroutineScope, private val port: AiPort?, private val preferences: InferencePreferences,
) {
    var hostEnabled by mutableStateOf(preferences.hostEnabled); private set
    var endpoint by mutableStateOf(preferences.endpoint); private set
    var question by mutableStateOf("")
    var answer by mutableStateOf(""); private set
    var turns by mutableStateOf(monitor.history.snapshot()); private set
    private var job by mutableStateOf<Job?>(null)
    val running: Boolean get() = job != null
    private var ready = false
    private var autoCapture: Pair<ULong, Boolean>? = null
    private var prepared: ULong? = null

    suspend fun enableHost(enabled: Boolean) {
        preferences.hostEnabled = enabled
        hostEnabled = enabled
        autoCapture?.let { (generation, _) -> updateAutoCapture(generation) }
    }
    fun useEndpoint(value: String) { preferences.endpoint = value; endpoint = value }
    fun deleteTurn(id: Long) { monitor.history.delete(id); turns = monitor.history.snapshot() }
    fun clearTurns() { monitor.history.clear(); turns = monitor.history.snapshot() }

    /** The SDK listens for spoken questions only while the host can transcribe them. */
    suspend fun linkChanged(generation: ULong, ready: Boolean) {
        this.ready = ready
        if (!ready) { autoCapture = null; prepared = null; return }
        if (prepared != generation) prepare(generation)
        if (autoCapture?.first != generation) updateAutoCapture(generation)
    }

    /** Turns voice wake on. Emulated glasses ignore a new wake while a session from before an app restart is still open, so it ends first. */
    private suspend fun prepare(generation: ULong) {
        prepared = generation
        try { port?.submit("action.ai.g2-even-ai-initialize", JSONObject().put("renode", port.emulator).toString()) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { prepared = null; monitor.status = e.message ?: "Could not turn on voice wake." }
    }

    private suspend fun updateAutoCapture(generation: ULong) {
        val wanted = generation to hostEnabled
        if (autoCapture == wanted) return
        autoCapture = wanted
        try { port?.submit("action.ai.g2-even-ai-set-auto-capture", JSONObject().put("enable", hostEnabled).toString()) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { autoCapture = null; monitor.status = e.message ?: "Could not listen for spoken questions." }
    }

    /** Submits audio only when the SDK detected a spoken question. A timed capture belongs to its requester. */
    suspend fun observe(evenAi: String) {
        val mic = JSONObject(evenAi).optJSONObject("mic") ?: return
        if (!mic.optBoolean("captureReady") || mic.optString("captureSource") != "voice") return
        val pcm = port?.takeCapture() ?: return
        if (!running && monitor.view.active) submit(QuestionInput.Audio(pcm))
    }

    fun ask(text: String) = submit(QuestionInput.Typed(text))

    fun askPhone(microphone: PhoneMicrophone) {
        if (microphone.stoppedPcmOrNull() == null) { monitor.status = "Stop phone recording before asking."; return }
        submit(QuestionInput.Phone, microphone)
    }

    /** Asks from what the glasses heard since the current wake. */
    suspend fun askGlasses() {
        val port = port ?: return
        if (running) return
        if (!hostEnabled) { monitor.status = HOST_REQUIRED; return }
        try {
            port.submit("action.ai.g2-even-ai-capture-recent")
            submit(QuestionInput.Audio(requireNotNull(port.takeCapture()) { NO_RECENT_AUDIO }))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { monitor.status = recentAudioMessage(e.message.orEmpty()) }
    }

    fun cancel() { job?.cancel() }

    private fun submit(input: QuestionInput, microphone: PhoneMicrophone? = null) {
        if (input !is QuestionInput.Typed && !hostEnabled) { monitor.status = HOST_REQUIRED; return }
        job?.cancel()
        var current: Job? = null
        current = scope.launch(start = CoroutineStart.LAZY) {
            monitor.status = if (input !is QuestionInput.Typed) "Transcribing audio…" else if (hostEnabled) "Waiting for host…" else ""
            answer = ""
            try { answer(input, microphone) }
            catch (e: CancellationException) { if (job === current) monitor.status = "Cancelled."; throw e }
            catch (e: Exception) {
                if (job === current) monitor.status = if (e.message?.contains("firmware_wake_required") == true)
                    "Wake Even AI from the firmware emulator before sending to glasses." else e.message ?: "The request failed."
            } finally { if (job === current) job = null }
        }
        job = current
        current.start()
    }

    private suspend fun answer(input: QuestionInput, microphone: PhoneMicrophone?) {
        if (port != null && monitor.pendingTurn != null && ready) {
            port.submit("action.ai.g2-even-ai-cancel-ask")
            monitor.pendingTurn = null
        }
        val host = preferences.host()
        val text = when (input) {
            is QuestionInput.Typed -> input.text.trim().ifEmpty { "Hello Even, what can you do?" }
            is QuestionInput.Audio -> requireNotNull(host) { HOST_REQUIRED }.transcribe(input.pcm, null)
            QuestionInput.Phone -> transcribeStoppedPhone(requireNotNull(microphone), requireNotNull(host) { HOST_REQUIRED })
                ?: error("Stop phone recording before asking.")
        }
        question = text
        val result = if (host == null) InferenceAnswer(mockAnswer(text)) else answerWithFallback(text) { host.answer(text) }
        answer = result.text
        val turn = monitor.history.add(text, result.text, System.currentTimeMillis())
        turns = monitor.history.snapshot()
        val note = result.fallback?.let { "$it Showing a local mock answer." }
        monitor.status = note.orEmpty()
        val delivery = if (port != null && ready) {
            val view = monitor.view
            monitor.model.markLocalTurn(turn.turnId)
            try { port.submit("action.ai.g2-even-ai-ask-mock", AiRequests.ask(view.sessionId, port.emulator, view.active, text, result.text, turn.turnId).toString()) }
            catch (e: Exception) { monitor.model.forgetLocalTurn(turn.turnId); throw e }
            monitor.pendingTurn = turn.turnId
            "Question and answer queued for glasses; waiting for events."
        } else "Answer saved locally; connect glasses to send it."
        monitor.status = listOfNotNull(note, delivery).joinToString(" ")
    }

    companion object {
        const val HOST_REQUIRED = "Enable the host bridge to transcribe audio."
        const val NO_RECENT_AUDIO = "No recent glasses audio. Speak during the current wake and try again."
        fun recentAudioMessage(error: String) = when {
            "recent_audio_too_quiet" in error -> "Recent glasses audio is too quiet. Speak closer to the glasses and try again."
            "no_recent_audio" in error -> NO_RECENT_AUDIO
            "firmware wake is required" in error -> "Wake Even AI on the firmware emulator, speak, and try again."
            "left G2 lens is required" in error -> "Connect the left lens to use the glasses microphone."
            error.isBlank() -> "Could not read glasses audio."
            else -> error
        }
    }
}
