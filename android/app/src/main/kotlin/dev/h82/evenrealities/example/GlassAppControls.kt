package dev.h82.evenrealities.example

import androidx.compose.ui.platform.testTag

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.mockAiAnswer
import dev.h82.evenrealities.bindings.mockConversateSummary
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.R1ActionPhase
import dev.h82.evenrealities.bindings.R1ActionErrorCode
import dev.h82.evenrealities.bindings.decodeG2Packet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/** Controls queue protocol operations; the shared session reports protocol failures separately. */
@Composable
internal fun GlassAppControls(path: String, session: EvenRealities?, goMoreKeys: GoMoreKeyCoordinator?) {
    val scope = rememberCoroutineScope()
    val inferencePreferences = LocalContext.current.getSharedPreferences("inference", android.content.Context.MODE_PRIVATE)
    var speechJob by remember(path, session) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var capturingSpeech by remember(path, session) { mutableStateOf(false) }
    DisposableEffect(path, session) { onDispose { speechJob?.cancel() } }
    var status by remember(path, session) { mutableStateOf("") }
    var speechStatus by remember(path) { mutableStateOf("") }
    var lastEvent by remember(path, session) { mutableStateOf("") }
    val snapshot = session?.snapshot?.collectAsState()?.value
    LaunchedEffect(path, session) {
        val services = when (path) {
            "/apps/transcribe" -> setOf(10); "/apps/conversate" -> setOf(11); "/apps/terminal" -> setOf(48)
            "/apps/health-device" -> setOf(19); "/apps/dashboard" -> setOf(3, 13, 16); else -> emptySet()
        }
        session?.events?.collect { event ->
            val service = event.service?.toInt()
            if (event.role == DeviceRole.G2_RIGHT && service != null && service in services) {
                lastEvent = runCatching { decodeG2Packet(service.toUByte(), event.payload) }.getOrElse { "Could not decode device event." }
            }
        }
    }
    var text by remember(path) { mutableStateOf("") }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val recognized = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if (result.resultCode == Activity.RESULT_OK && recognized.isNotEmpty()) {
            text = recognized
            speechStatus = "Phone speech recognized. Review the transcript before sending."
        } else {
            speechStatus = "Speech recognition did not return text. Retry or choose the local demo."
        }
    }
    fun startPhoneSpeech() {
        try {
            speech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
        } catch (_: ActivityNotFoundException) {
            speechStatus = "Speech recognition is unavailable. Retry or choose the local demo."
        } catch (_: SecurityException) {
            speechStatus = "Speech recognition is not permitted. Check system permissions or choose the local demo."
        }
    }
    var summary by remember(path) { mutableStateOf("") }
    var agents by remember(path) { mutableStateOf("Assistant, Planner") }
    var metrics by remember(path) { mutableStateOf("0,0,0,0") }
    var rightMac by remember(path) { mutableStateOf("") }
    var leftMac by remember(path) { mutableStateOf("") }
    var key by remember(path, session) { mutableStateOf("") }
    val ringId = snapshot?.links?.firstOrNull { it.role == DeviceRole.R1 && it.phase == dev.h82.evenrealities.bindings.LinkPhase.READY }?.deviceId
    val keyStatus = goMoreKeys?.status?.collectAsState()?.value.orEmpty()
    LaunchedEffect(path, goMoreKeys, ringId) {
        if (path == "/apps/health-device") {
            key = ""
            if (goMoreKeys != null && !ringId.isNullOrBlank()) {
                try { key = goMoreKeys.load(ringId).orEmpty() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { status = "Could not restore the securely stored key." }
            }
        }
    }
    var widget by remember(path) { mutableStateOf("0") }
    var position by remember(path) { mutableStateOf("0") }
    var widgetName by remember(path) { mutableStateOf("Widget") }
    var widgetMini by remember(path) { mutableStateOf("W") }
    var widgetLayout by remember(path) { mutableStateOf("0,0,1,1") }
    fun send(action: String, payload: JSONObject = JSONObject()) {
        if (session == null) return
        scope.launch {
            try { session.submitAction(if (action.startsWith("action.")) action else "action.glassapps.$action", payload.toString()); status = "Request queued. Await device events or errors." }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "Could not queue the request." }
        }
    }
    fun captureAndSendSpeech(mode: SpeechMode) {
        val activeSession = session ?: return
        if (!inferencePreferences.getBoolean("hostEnabled", false)) {
            speechStatus = "Enable the host inference bridge in Even AI to transcribe glasses audio."
            return
        }
        val endpoint = inferencePreferences.getString("endpoint", "http://10.0.2.2:17865").orEmpty()
        speechJob?.cancel()
        speechJob = scope.launch {
            capturingSpeech = true
            try {
                val host = HostInference(endpoint)
                speechStatus = "Capturing glasses audio and waiting for the host provider…"
                val result = runGlassesSpeech(mode, false, { captureGlassesSpeech(activeSession) },
                    { host.transcribe(it, null) }, { host.summarize(it) }) { result ->
                    val payload = JSONObject().put("text", result.transcript)
                    result.summary?.let { payload.put("summary", it) }
                    activeSession.submitAction(if (mode == SpeechMode.TRANSCRIBE) "action.glassapps.g2-transcribe-start" else "action.glassapps.g2-conversate-start", payload.toString())
                }
                text = result.transcript; summary = result.summary.orEmpty()
                speechStatus = "Recognized by the host provider; request queued. Await device events."
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) { speechStatus = "Glasses audio timed out. Check the connection and retry." }
            catch (e: CancellationException) { speechStatus = "Glasses speech cancelled."; throw e }
            catch (_: Exception) { speechStatus = "Glasses speech failed. Check both lenses and the host provider, then retry or choose the local demo." }
            finally { capturingSpeech = false }
        }
    }
    @Composable fun Send(label: String, action: String, payload: () -> JSONObject = { JSONObject() }, enabled: Boolean = true) {
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-$action"), enabled = session != null && enabled, onClick = { try { send(action, payload()) } catch (e: Exception) { status = e.message ?: "Invalid input." } }) { Text(label) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (path) {
            "/apps/transcribe" -> {
                Text("Transcription", style = MaterialTheme.typography.titleLarge)
                val controls = transcribeControls(
                    snapshot?.links?.any { it.role == DeviceRole.G2_RIGHT && it.phase == dev.h82.evenrealities.bindings.LinkPhase.READY } == true,
                    snapshot?.transcribeActive == true,
                    snapshot?.transcribeClose?.name ?: "IDLE",
                )
                Text(controls.status)
                OutlinedTextField(text, { text = it }, label = { Text("Transcript") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                Text("Enter a transcript or use phone speech recognition. This uses the phone microphone, not glasses audio.")
                OutlinedButton(enabled = session != null && !capturingSpeech, onClick = { captureAndSendSpeech(SpeechMode.TRANSCRIBE) }) { Text("Capture glasses speech and start") }
                if (capturingSpeech) TextButton(onClick = { speechJob?.cancel() }) { Text("Cancel glasses speech") }
                Row {
                    TextButton(enabled = !capturingSpeech, onClick = { startPhoneSpeech() }) { Text("Recognize phone speech") }
                    TextButton(enabled = !capturingSpeech, onClick = { text = "This is a transcription demo."; speechStatus = "Local demo text; no speech was recognized." }) { Text("Use local demo") }
                }
                if (speechStatus.isNotBlank()) Text(speechStatus)
                Send("Start", "g2-transcribe-start", { JSONObject().put("text", text) }, text.isNotBlank() && !capturingSpeech)
                Row {
                    Send("Pause", "g2-transcribe-control", { JSONObject().put("cmd", 2) }, controls.canPauseResume)
                    Send("Resume", "g2-transcribe-control", { JSONObject().put("cmd", 3) }, controls.canPauseResume)
                    Send("Stop", "g2-transcribe-stop", enabled = controls.canStop)
                }
            }
            "/apps/conversate" -> {
                Text("Conversation", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(text, { text = it }, label = { Text("Transcript") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                OutlinedTextField(summary, { summary = it }, label = { Text("Summary") }, modifier = Modifier.fillMaxWidth())
                Text("Phone speech recognition uses the phone microphone, not glasses audio.")
                OutlinedButton(enabled = session != null && !capturingSpeech, onClick = { captureAndSendSpeech(SpeechMode.CONVERSATE) }) { Text("Capture glasses speech and start") }
                if (capturingSpeech) TextButton(onClick = { speechJob?.cancel() }) { Text("Cancel glasses speech") }
                Row {
                    TextButton(enabled = !capturingSpeech, onClick = { startPhoneSpeech() }) { Text("Recognize phone speech") }
                    TextButton(enabled = !capturingSpeech, onClick = { text = "This is a conversation demo."; summary = mockConversateSummary(listOf(text)); speechStatus = "Local demo text and summary; no speech was recognized." }) { Text("Use local demo") }
                }
                if (speechStatus.isNotBlank()) Text(speechStatus)
                TextButton(enabled = text.isNotBlank() && !capturingSpeech, onClick = { summary = mockConversateSummary(listOf(text)) }) { Text("Generate local demo summary") }
                Send("Start", "g2-conversate-start", { JSONObject().put("text", text).put("summary", summary) }, text.isNotBlank() && !capturingSpeech)
                Row { Send("Pause", "g2-conversate-control", { JSONObject().put("cmd", 3) }); Send("Resume", "g2-conversate-control", { JSONObject().put("cmd", 4) }); Send("Stop", "g2-conversate-control", { JSONObject().put("cmd", 2) }) }
                Send("Update settings", "g2-conversate-control", { JSONObject().put("cmd", 5) })
            }
            "/apps/terminal" -> {
                Text("Terminal demo", style = MaterialTheme.typography.titleLarge)
                Text("This local demo does not connect to Even Cloud. Responses are explicitly generated by the mock provider.")
                OutlinedTextField(agents, { agents = it }, label = { Text("Agents, comma-separated") }, modifier = Modifier.fillMaxWidth())
                Send("Open demo", "g2-terminal-open-demo", { JSONObject().put("agents", JSONArray(agents.split(',').map(String::trim).filter(String::isNotBlank))) }, agents.isNotBlank())
                OutlinedTextField(text, { text = it }, label = { Text("Question") }, modifier = Modifier.fillMaxWidth())
                Send("Ask local demo", "g2-terminal-ask", {
                    val now = Instant.now(); val offset = ZoneId.systemDefault().rules.getOffset(now).totalSeconds / 60
                    val answer = mockAiAnswer(text, "", now.toEpochMilli(), offset)
                    JSONObject().put("prompt", text).put("answer", answer)
                }, text.isNotBlank())
                Send("Close", "g2-terminal-close")
            }
            "/apps/health-device" -> {
                snapshot?.r1Action?.let { action ->
                    healthOperationLabel(action.phase, action.error, action.errorCode)?.let { Text(it) }
                }
                Text("Audio report", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(text, { text = it }, label = { Text("Report prompt") }, modifier = Modifier.fillMaxWidth())
                Send("Start audio report", "g2-audio-report-start", { JSONObject().put("prompt", text) }, text.isNotBlank())
                Send("Stop audio report", "g2-audio-report-stop")
                OutlinedTextField(summary, { summary = it }, label = { Text("Simulated report result") }, modifier = Modifier.fillMaxWidth())
                Send("Send simulated result", "g2-simulate-audio-report-end", { JSONObject().put("result", summary) }, summary.isNotBlank())
                OutlinedTextField(key, { key = it }, label = { Text("GoMore key (64 ASCII characters)") }, modifier = Modifier.fillMaxWidth(), visualTransformation = PasswordVisualTransformation())
                val validKey = key.length == 64 && key.all { it.code < 128 }
                listOf("Set GoMore key" to "ring-set-go-more-pkey", "Activate local GoMore" to "ring-activate-go-more-local", "Send offline algorithm key" to "ring-send-offline-algo-key").forEach { (label, action) ->
                    OutlinedButton(enabled = goMoreKeys != null && validKey && !ringId.isNullOrBlank(), onClick = {
                        goMoreKeys?.submit("action.glassapps.$action", key)
                    }) { Text(label) }
                }
                if (keyStatus.isNotBlank()) Text(keyStatus, style = MaterialTheme.typography.bodySmall)
                Text("Only a key acknowledged by this ring is stored securely. A saved key is reapplied when the ring requests it; no key is generated automatically.", style = MaterialTheme.typography.bodySmall)
                Send("Retry ring binding", "g2-retry-ring-bind", { JSONObject().put("modeled", session?.isEmulator == true) })
            }
            "/more/settings/advanced" -> {
                Text("Ring information", style = MaterialTheme.typography.titleLarge)
                Text("Send the selected connected ring information to the glasses.")
                Send("Send ring information", "action.settings.g2-send-ring-info")
            }
            "/more/console" -> {
                Text("Ring configuration", style = MaterialTheme.typography.titleLarge)
                Send("Read ring configuration", "action.console.ring-read-config")
                OutlinedTextField(rightMac, { rightMac = it }, label = { Text("Right lens MAC") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(leftMac, { leftMac = it }, label = { Text("Left lens MAC") }, modifier = Modifier.fillMaxWidth())
                Text(if (session?.isEmulator == true) "Using the modeled emulator binding." else "Hardware binding requires Bluetooth bonding support.")
                Send("Bind connected ring and lenses", "action.console.ring-bind-to-glasses", { JSONObject().put("rightMac", rightMac.trim()).put("leftMac", leftMac.trim()).put("modeled", session?.isEmulator == true) }, rightMac.isNotBlank() && leftMac.isNotBlank())
            }
            "/apps/dashboard" -> {
                Text("Dashboard data", style = MaterialTheme.typography.titleLarge)
                Text("Health values are manually entered demo data; no sensor measurement is implied.")
                OutlinedTextField(metrics, { metrics = it }, label = { Text("Steps, heart rate, SpO₂, HRV") }, modifier = Modifier.fillMaxWidth())
                Send("Send health snapshot", "g2-push-health-snapshot", {
                    val v = metrics.split(',').map { it.trim().toIntOrNull() ?: error("Enter four whole numbers.") }; require(v.size == 4) { "Enter four whole numbers." }
                    JSONObject().put("steps", v[0]).put("heartRate", v[1]).put("spo2", v[2]).put("hrv", v[3])
                })
                OutlinedTextField(text, { text = it }, label = { Text("Menu item name") }, modifier = Modifier.fillMaxWidth())
                Send("Send menu item", "g2-push-menu-info", { JSONObject().put("items", JSONArray().put(JSONObject().put("itemName", text).put("itemType", 0).put("iconNum", 0).put("itemAppId", 0))) }, text.isNotBlank())
                Send("Request sync information", "g2-request-sync-info")
                Send("Send onboarding status", "g2-send-onboarding", { JSONObject().put("processId", 1) })
                HorizontalDivider()
                Text("Dashboard layout", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(position, { position = it }, label = { Text("Position (0–2)") }, modifier = Modifier.fillMaxWidth())
                Send("Set position", "g2-dashboard-ext-set-pos", { JSONObject().put("pos", position.toIntOrNull()?.takeIf { it in 0..2 } ?: error("Position must be 0–2.")) })
                OutlinedTextField(widget, { widget = it }, label = { Text("Widget sequence") }, modifier = Modifier.fillMaxWidth())
                fun widgetSeq(): Int = widget.toIntOrNull()?.takeIf { it >= 0 } ?: error("Enter a nonnegative widget sequence.")
                Row { Send("Toggle", "g2-dashboard-ext-toggle-widget", { JSONObject().put("seq", widgetSeq()) }); Send("Move back", "g2-dashboard-ext-move-widget", { JSONObject().put("seq", widgetSeq()).put("forward", false) }); Send("Move forward", "g2-dashboard-ext-move-widget", { JSONObject().put("seq", widgetSeq()).put("forward", true) }) }
                OutlinedTextField(widgetName, { widgetName = it }, label = { Text("Custom widget name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(widgetMini, { widgetMini = it }, label = { Text("Short label") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(widgetLayout, { widgetLayout = it }, label = { Text("Layout X, Y, height, length") }, modifier = Modifier.fillMaxWidth())
                Send("Set custom widget", "g2-dashboard-ext-set-user-ext", {
                    val v = widgetLayout.split(',').map { it.trim().toIntOrNull() ?: error("Enter four whole numbers.") }; require(v.size == 4) { "Enter four whole numbers." }
                    JSONObject().put("name", widgetName).put("mini", widgetMini).put("layoutX", v[0]).put("layoutY", v[1]).put("layoutHeight", v[2]).put("layoutLength", v[3])
                }, widgetName.isNotBlank() && widgetMini.isNotBlank())
                Send("Send demo dashboard", "g2-push-dashboard-demo")
                Send("Request layout information", "g2-request-dashboard-ext-info")
                Send("Preview layout", "g2-preview-dashboard-ext-layout")
                Send("Upload layout", "g2-upload-dashboard-ext-layout")
            }
        }
        snapshot?.let { state ->
            if (state.pendingAppService != null) Text("Device request pending: service ${state.pendingAppService}")
            when (path) {
                "/apps/conversate" -> Text(if (state.conversatePaused) "Conversation paused" else "Conversation: see device events")
                "/apps/terminal" -> Text(state.terminalSession?.let { "Terminal session $it" } ?: "No active terminal session")
                "/apps/health-device" -> {
                    Text("Audio report: ${if (state.audioReportActive) "active" else "inactive"}${state.audioReportResult?.let { " · result $it" }.orEmpty()}")
                    when (state.audioReportErrorCode) {
                        dev.h82.evenrealities.bindings.AudioReportErrorCode.REJECTED -> Text("The glasses rejected the audio report.")
                        dev.h82.evenrealities.bindings.AudioReportErrorCode.TIMEOUT -> Text("The glasses did not confirm the audio report in time.")
                        null -> Unit
                    }
                }
                "/apps/dashboard" -> {
                    val layout = state.dashboard
                    Text("Layout ${layout.phase}: ${layout.progress}% · position ${layout.pos} · ${layout.fileSize} bytes")
                    if (layout.hash.isNotBlank()) Text("Layout hash: ${layout.hash}", style = MaterialTheme.typography.bodySmall)
                    layout.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        if (status.isNotBlank()) Text(status)
        if (lastEvent.isNotBlank()) Text("Last device event: $lastEvent", style = MaterialTheme.typography.bodySmall)
    }
}

internal fun healthOperationLabel(phase: R1ActionPhase, error: String?, code: R1ActionErrorCode? = null): String? = when (phase) {
    R1ActionPhase.IDLE -> null
    R1ActionPhase.PENDING -> "Ring operation pending"
    R1ActionPhase.SUBMITTED -> "Ring write submitted; awaiting device confirmation"
    R1ActionPhase.SUCCEEDED -> "Ring operation completed"
    R1ActionPhase.FAILED -> when (code) {
        R1ActionErrorCode.ACK_TIMEOUT -> "Ring operation timed out waiting for confirmation."
        R1ActionErrorCode.ACK_REJECTED -> "Ring rejected the operation."
        R1ActionErrorCode.TRANSPORT -> "Ring connection failed. Reconnect and retry."
        R1ActionErrorCode.UNSUPPORTED -> "This ring firmware does not support the operation."
        R1ActionErrorCode.PROTOCOL -> "The ring returned an invalid response."
        else -> "Ring operation failed${error?.let { ": $it" }.orEmpty()}"
    }
    R1ActionPhase.CANCELLED -> if (error?.contains("R1 disconnected", ignoreCase = true) == true) "Ring operation failed: R1 disconnected" else "Ring operation cancelled${error?.let { ": $it" }.orEmpty()}"
}
