package dev.h82.evenrealities.example

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.bindings.mockConversateSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Speech input for Transcribe and Conversate. A failure keeps the draft, so the user can retry or choose the demo. */
@Composable
internal fun GlassesSpeechPanel(
    mode: SpeechMode, enabled: Boolean, transcribe: TranscribeControls, audioUnavailable: String?, host: () -> HostInference?,
    capture: suspend () -> ByteArray, send: suspend (String, JSONObject) -> Unit,
) {
    val conversation = mode == SpeechMode.CONVERSATE
    val startAction = if (conversation) "g2-conversate-start" else "g2-transcribe-start"
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    val busy = job != null
    val phoneSpeech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val recognized = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if (result.resultCode == Activity.RESULT_OK && recognized.isNotEmpty()) {
            text = recognized
            status = "Phone speech recognized. Review the transcript before sending."
        } else status = "Speech recognition did not return text. Retry or choose the local demo."
    }
    fun recognizePhoneSpeech() {
        try {
            phoneSpeech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
        } catch (_: ActivityNotFoundException) { status = "Speech recognition is unavailable. Retry or choose the local demo." }
        catch (_: SecurityException) { status = "Speech recognition is not permitted. Check system permissions or choose the local demo." }
    }
    fun run(progress: String, work: suspend (HostInference) -> SpeechResult) {
        if (busy) return
        val started = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val provider = host()
                if (provider == null) { status = "Enable the host inference bridge in Even AI to use speech and summaries."; return@launch }
                status = progress
                val result = work(provider)
                text = result.transcript; summary = result.summary.orEmpty()
                status = result.fallback?.let { "$it Mock summary queued with your transcript." } ?: "Host result queued. Await device events."
            } catch (_: TimeoutCancellationException) { status = "Glasses audio timed out. Check the connection and retry." }
            catch (e: CancellationException) { status = "Glasses speech cancelled."; throw e }
            catch (e: Exception) { status = "${e.message ?: "Glasses speech failed."} Retry or choose the local demo." }
            finally { job = null }
        }
        job = started
        started.start()
    }
    suspend fun deliver(result: SpeechResult) = send(startAction, JSONObject().put("text", result.transcript).apply { result.summary?.let { put("summary", it) } })
    fun queue(action: String, body: JSONObject = JSONObject()) {
        scope.launch {
            try { send(action, body) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "Could not queue the request." }
        }
    }
    @Composable fun Control(label: String, action: String, command: Int?, usable: Boolean, tag: String = "action-glassapps-$action") =
        OutlinedButton({ queue(action, JSONObject().apply { command?.let { put("cmd", it) } }) }, Modifier.testTag(tag), enabled = enabled && usable) { Text(label) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (conversation) "Conversation" else "Transcription", style = MaterialTheme.typography.titleLarge)
        if (!conversation) Text(transcribe.status)
        OutlinedTextField(text, { text = it }, label = { Text("Transcript") }, modifier = Modifier.fillMaxWidth().testTag("speech-transcript"), minLines = 3)
        if (conversation) OutlinedTextField(summary, { summary = it }, label = { Text("Summary") }, modifier = Modifier.fillMaxWidth().testTag("speech-summary"))
        Text("Phone speech recognition uses the phone microphone, not glasses audio.")
        OutlinedButton({ run("Capturing glasses audio and waiting for the host provider…") { provider ->
            runGlassesSpeech(mode, false, capture, { provider.transcribe(it, null) }, provider::summarize, ::deliver)
        } }, Modifier.testTag("speech-capture"), enabled = enabled && !busy && audioUnavailable == null) { Text("Capture glasses speech and start") }
        audioUnavailable?.let { Text(it, Modifier.testTag("speech-unavailable"), style = MaterialTheme.typography.bodySmall) }
        if (busy) TextButton({ job?.cancel() }) { Text("Cancel glasses speech") }
        Row {
            TextButton({ recognizePhoneSpeech() }, enabled = !busy) { Text("Recognize phone speech") }
            TextButton({
                text = SPEECH_DEMO.getValue(mode)
                if (conversation) summary = mockConversateSummary(listOf(text))
                status = "Local demo text; no speech was recognized."
            }, Modifier.testTag("speech-demo"), enabled = !busy) { Text("Use local demo") }
        }
        if (status.isNotBlank()) Text(status, Modifier.testTag("speech-status").semantics { liveRegion = LiveRegionMode.Polite })
        if (conversation) {
            TextButton({ summary = mockConversateSummary(listOf(text)) }, enabled = text.isNotBlank() && !busy) { Text("Generate local demo summary") }
            OutlinedButton({ run("Summarizing the transcript…") { provider -> startSpeech(mode, text.trim(), provider::summarize, ::deliver) } },
                Modifier.testTag("speech-summarize"), enabled = enabled && !busy && text.isNotBlank()) { Text("Summarize with host and start") }
        }
        OutlinedButton({ queue(startAction, JSONObject().put("text", text).apply { if (conversation) put("summary", summary) }) },
            Modifier.testTag("action-glassapps-$startAction"), enabled = enabled && !busy && text.isNotBlank()) { Text("Start") }
        if (conversation) OutlinedButton({ queue(startAction, JSONObject().put("demo", true)) },
            Modifier.testTag("conversate-demo-recovery"), enabled = enabled && !busy) { Text("Start conversation demo") }
        Row {
            if (conversation) {
                Control("Pause", "g2-conversate-control", 3, true)
                Control("Resume", "g2-conversate-control", 4, true, "action-glassapps-g2-conversate-control-4")
                Control("Stop", "g2-conversate-control", 2, true, "action-glassapps-g2-conversate-control-2")
            } else {
                Control("Pause", "g2-transcribe-control", 2, transcribe.canPauseResume)
                Control("Resume", "g2-transcribe-control", 3, transcribe.canPauseResume, "action-glassapps-g2-transcribe-control-3")
                Control("Stop", "g2-transcribe-stop", null, transcribe.canStop)
            }
        }
        if (conversation) Control("Update settings", "g2-conversate-control", 5, true, "action-glassapps-g2-conversate-control-5")
    }
}
