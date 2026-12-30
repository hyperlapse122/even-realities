package dev.h82.evenrealities.example

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.LinkPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject

internal fun decodeAiPayload(payload: ByteArray): String = dev.h82.evenrealities.bindings.decodeEvenAiPacket(payload)

@Composable
internal fun InferencePanel(session: EvenRealities?, emulator: Boolean, microphone: PhoneMicrophone, glasses: GlassesMicCapture, model: AiSessionState, view: AiView, vadCapture: VadCapture?, updateView: (AiView) -> Unit) {
    val prefs = LocalContext.current.getSharedPreferences("inference", Context.MODE_PRIVATE)
    val history = remember { ConversationHistory({ prefs.edit().putString("history", it).apply() }, prefs.getString("history", "[]").orEmpty()) }
    var turns by remember { mutableStateOf(history.snapshot()) }
    val scope = rememberCoroutineScope()
    var hostEnabled by remember { mutableStateOf(prefs.getBoolean("hostEnabled", false)) }
    var endpoint by remember { mutableStateOf(prefs.getString("endpoint", "http://10.0.2.2:17865").orEmpty()) }
    var question by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var pendingTurn by remember(session) { mutableStateOf<Long?>(null) }
    var sequence by remember { mutableIntStateOf(0) }
    var requestId by remember(session) { mutableLongStateOf(0L) }
    val micState by microphone.state.collectAsState()
    val glassesStats by glasses.states.collectAsState()
    val snapshot = session?.snapshot?.collectAsState()?.value
    val right = snapshot?.links?.firstOrNull { it.role == DeviceRole.G2_RIGHT }
    val ready = right?.phase == LinkPhase.READY
    DisposableEffect(Unit) { onDispose { job?.cancel() } }
    LaunchedEffect(session) {
        if (session == null) return@LaunchedEffect
        launch { session.snapshot.collect { snap ->
            val link = snap.links.firstOrNull { it.role == DeviceRole.G2_RIGHT }
            val generation = link?.generation ?: 0u
            if (generation != model.view.generation) { job?.cancel(); pendingTurn = null }
            model.bind(generation)
            if (model.view.active && link?.phase != LinkPhase.READY) { job?.cancel(); pendingTurn = null; model.disconnected(link?.error) }
            updateView(model.view)
        } }
        launch { session.events.collect { event ->
            if (event.role != DeviceRole.G2_RIGHT || event.service?.toInt() != 7) return@collect
            try {
                val json = decodeAiPayload(event.payload)
                updateView(model.apply(event.generation, json))
                val control = JSONObject(json).optJSONObject("ctrl")?.optInt("status")
                if (control == 3 || control == 4) { job?.cancel(); pendingTurn = null }
                val reply = JSONObject(json).optJSONObject("reply")
                if (reply != null && reply.optLong("turnId", -1) == pendingTurn && reply.optInt("fTextEnd") != 0) pendingTurn = null
                val request = JSONObject(json).optJSONObject("history")?.optJSONObject("pageRequest")
                if (request != null && event.generation == model.view.generation) {
                    val body = AiRequests.history(model.view.sessionId, emulator, model.view.active,
                        request.optLong("requestId"), request.optInt("direction"), request.optLong("anchorId"), request.optInt("maxRecords"), history.requestRecords())
                    try { session.submitAction("action.ai.g2-even-ai-serve-local-history", body.toString()); status = "History reply queued; awaiting glasses response." }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { status = e.message ?: "Could not send history." }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = "Could not decode an Even AI event: ${e.cause?.message ?: e.message}" }
        } }
    }
    fun sendAction(id: String, body: JSONObject) {
        if (session == null) return
        scope.launch {
            try { session.submitAction(id, body.toString()); status = "Request queued; waiting for glasses events." }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "Could not send request." }
        }
    }
    fun requestHistory(direction: Int, serve: Boolean) {
        if (session == null) return
        val id = (++requestId).coerceAtMost(0xffff_ffffL)
        val now = System.currentTimeMillis() / 1000
        val anchor = when (direction) { 2 -> now; 3 -> maxOf(0, now - 6 * 3600); else -> 0 }
        val body = AiRequests.history(model.view.sessionId, emulator, model.view.active, id, direction, anchor, 20, if (serve) history.requestRecords() else null)
        if (!serve) { model.registerHistory(id, direction); updateView(model.view) }
        scope.launch {
            try {
                session.submitAction(if (serve) "action.ai.g2-even-ai-serve-local-history" else "action.ai.g2-even-ai-request-history", body.toString())
                status = "History request queued."
                if (!serve) { kotlinx.coroutines.delay(15_000); if (model.expireHistory(id)) updateView(model.view) }
            }
            catch (e: CancellationException) { model.cancelHistory(id); throw e }
            catch (e: Exception) { model.cancelHistory(id); status = e.message ?: "Could not request history." }
        }
    }
    fun ask(input: String, pcm: ByteArray? = null, phone: Boolean = false) {
        if ((pcm != null || phone) && !hostEnabled) { status = "Enable the host bridge to transcribe audio."; return }
        if (phone && microphone.stoppedPcmOrNull() == null) { status = "Stop phone recording before asking."; return }
        if (pcm != null && pcm.isEmpty()) { status = "No captured PCM audio is available."; return }
        job?.cancel(); val request = ++sequence; val useHost = hostEnabled; val address = endpoint
        job = scope.launch(start = CoroutineStart.LAZY) {
            status = if (pcm != null || phone) "Transcribing audio…" else if (useHost) "Waiting for host…" else ""; answer = ""
            try {
                if (session != null && pendingTurn != null && ready) {
                    session.submitAction("action.ai.g2-even-ai-cancel-ask")
                    pendingTurn = null
                }
                val client = if (useHost) HostInference(address) else null
                val text = (if (phone) transcribeStoppedPhone(microphone, client!!) ?: error("Stop phone recording before asking.") else if (pcm != null) client!!.transcribe(pcm, null) else input.trim()).ifBlank { "Hello Even, what can you do?" }
                val result = if (client != null) answerWithFallback(text) { client.answer(text) } else InferenceAnswer(mockAnswer(text))
                answer = result.text; question = text
                val turn = history.add(text, result.text, System.currentTimeMillis()); turns = history.snapshot()
                status = result.fallback?.let { "$it Showing a local mock answer." }.orEmpty()
                if (session != null && ready) {
                    val body = AiRequests.ask(model.view.sessionId, emulator, model.view.active, text, result.text, turn.turnId)
                    model.markLocalTurn(turn.turnId)
                    try { session.submitAction("action.ai.g2-even-ai-ask-mock", body.toString()) }
                    catch (e: Exception) { model.forgetLocalTurn(turn.turnId); throw e }
                    pendingTurn = turn.turnId
                    status = listOf(status, "Question and answer queued for glasses; waiting for events.").filter { it.isNotBlank() }.joinToString(" ")
                } else status = listOf(status, "Answer saved locally; connect glasses to send it.").filter { it.isNotBlank() }.joinToString(" ")
            } catch (e: CancellationException) { if (sequence == request) status = "Cancelled."; throw e }
            catch (e: Exception) { if (sequence == request) status = if (e.message?.contains("firmware_wake_required") == true) "Wake Even AI from the firmware emulator before sending to glasses." else e.message ?: "The request failed." }
            finally { if (sequence == request) job = null }
        }
        job?.start()
    }
    LaunchedEffect(vadCapture?.sequence) {
        val captured = vadCapture ?: return@LaunchedEffect
        if (view.active && hostEnabled) ask("", captured.pcm)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Ask Even AI", style = MaterialTheme.typography.titleLarge)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Use host-local inference")
            Switch(hostEnabled, onCheckedChange = { hostEnabled = it; prefs.edit().putBoolean("hostEnabled", it).apply() })
        }
        if (hostEnabled) {
            OutlinedTextField(endpoint, { endpoint = it; prefs.edit().putString("endpoint", it).apply() }, label = { Text("Host bridge URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Your question or audio is sent to this host. The bridge returns one complete answer.", style = MaterialTheme.typography.bodySmall)
        } else Text("Local mock responses are examples, not AI-generated answers.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(question, { question = it }, label = { Text("Question") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { ask(question) }) { Text("Ask") }
            if (job != null || pendingTurn != null) OutlinedButton(onClick = {
                job?.cancel()
                if (session != null && ready) scope.launch {
                    try {
                        session.submitAction("action.ai.g2-even-ai-cancel-ask")
                        pendingTurn = null; status = "Cancellation requested; writes already started cannot be recalled."
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { status = e.message ?: "Could not cancel the queued reply." }
                }
            }) { Text("Cancel") }
        }
        OutlinedButton(enabled = hostEnabled && !micState.running && !micState.starting && micState.retainedBytes > 0, onClick = {
            ask("", phone = true)
        }) { Text("Ask from phone recording") }
        OutlinedButton(enabled = hostEnabled && glassesStats.pcmRingBytes > 0, onClick = { ask("", glasses.pcm()) }) { Text("Ask from glasses recording") }
        if (status.isNotEmpty()) Text(status, Modifier.testTag("ai-request-status"))
        if (answer.isNotEmpty()) Text(answer)
        if (view.question.isNotEmpty()) Text("Glasses question: ${view.question}")
        if (view.answer.isNotEmpty()) Text("Glasses reply: ${view.answer}")
        Text("Local history", style = MaterialTheme.typography.titleMedium)
        if (turns.isEmpty()) Text("No completed conversations.")
        turns.asReversed().forEach { turn ->
            ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                Text(turn.question, style = MaterialTheme.typography.titleSmall); Text(turn.answer)
                TextButton(onClick = { history.delete(turn.id); turns = history.snapshot() }) { Text("Delete") }
            } }
        }
        if (turns.isNotEmpty()) TextButton(onClick = { history.clear(); turns = history.snapshot() }) { Text("Clear local history") }
        EvenAiControls(view, ready, emulator, ::sendAction, ::requestHistory)
    }
}

internal fun mockAnswer(question: String): String {
    val now = java.time.Instant.now()
    val offset = java.time.ZoneId.systemDefault().rules.getOffset(now).totalSeconds / 60
    return dev.h82.evenrealities.bindings.mockAiAnswer(question, "", now.toEpochMilli(), offset)
}
