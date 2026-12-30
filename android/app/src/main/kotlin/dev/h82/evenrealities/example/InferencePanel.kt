package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.LinkPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal fun decodeAiPayload(payload: ByteArray): String = dev.h82.evenrealities.bindings.decodeEvenAiPacket(payload)

@Composable
internal fun InferencePanel(session: EvenRealities?, emulator: Boolean, microphone: PhoneMicrophone, questions: AiQuestions, glassesAudioUnavailable: String?) {
    val monitor = questions.monitor
    val model = monitor.model
    val view = monitor.view
    val history = monitor.history
    val scope = rememberCoroutineScope()
    val micState by microphone.state.collectAsState()
    val snapshot = session?.snapshot?.collectAsState()?.value
    val right = snapshot?.links?.firstOrNull { it.role == DeviceRole.G2_RIGHT }
    val ready = right?.phase == LinkPhase.READY
    fun sendAction(id: String, body: JSONObject) {
        if (session == null) return
        scope.launch {
            try { session.submitAction(id, body.toString()); monitor.status = "Request queued; waiting for glasses events." }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { monitor.status = e.message ?: "Could not send request." }
        }
    }
    fun requestHistory(direction: Int, serve: Boolean) {
        if (session == null) return
        val id = monitor.nextRequestId()
        val now = System.currentTimeMillis() / 1000
        val anchor = when (direction) { 2 -> now; 3 -> maxOf(0, now - 6 * 3600); else -> 0 }
        val body = AiRequests.history(model.view.sessionId, emulator, model.view.active, id, direction, anchor, 20, if (serve) history.requestRecords() else null)
        if (!serve) { model.registerHistory(id, direction); monitor.publish() }
        scope.launch {
            try {
                session.submitAction(if (serve) "action.ai.g2-even-ai-serve-local-history" else "action.ai.g2-even-ai-request-history", body.toString())
                monitor.status = "History request queued."
                if (!serve) { kotlinx.coroutines.delay(15_000); if (model.expireHistory(id)) monitor.publish() }
            }
            catch (e: CancellationException) { model.cancelHistory(id); throw e }
            catch (e: Exception) { model.cancelHistory(id); monitor.status = e.message ?: "Could not request history." }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Ask Even AI", style = MaterialTheme.typography.titleLarge)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Use host-local inference")
            Switch(questions.hostEnabled, onCheckedChange = { scope.launch { questions.enableHost(it) } }, modifier = Modifier.testTag("ai-host-enabled"))
        }
        if (questions.hostEnabled) {
            OutlinedTextField(questions.endpoint, { questions.useEndpoint(it) }, label = { Text("Host bridge URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Your question or audio is sent to this host. The bridge returns one complete answer.", style = MaterialTheme.typography.bodySmall)
        } else Text("Local mock responses are examples, not AI-generated answers.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(questions.question, { questions.question = it }, label = { Text("Question") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(modifier = Modifier.testTag("action-ai-g2-even-ai-ask-mock"), onClick = { questions.ask(questions.question) }) { Text("Ask") }
            if (questions.running || monitor.pendingTurn != null) OutlinedButton(onClick = {
                questions.cancel()
                if (session != null && ready) scope.launch {
                    try {
                        session.submitAction("action.ai.g2-even-ai-cancel-ask")
                        monitor.pendingTurn = null; monitor.status = "Cancellation requested; writes already started cannot be recalled."
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { monitor.status = e.message ?: "Could not cancel the queued reply." }
                }
            }) { Text("Cancel") }
        }
        val phoneIdle = !micState.running && !micState.starting
        OutlinedButton(modifier = Modifier.testTag("ai-ask-phone"), enabled = questions.hostEnabled && phoneIdle && micState.retainedBytes > 0,
            onClick = { questions.askPhone(microphone) }) { Text("Ask from phone recording") }
        val glassesReason = glassesAudioUnavailable ?: AiQuestions.HOST_REQUIRED.takeUnless { questions.hostEnabled }
            ?: "Wake Even AI on the glasses, then speak.".takeUnless { view.active }
        OutlinedButton(modifier = Modifier.testTag("ai-ask-glasses"), enabled = glassesReason == null && !questions.running,
            onClick = { scope.launch { questions.askGlasses() } }) { Text("Ask from glasses recording") }
        glassesReason?.let { Text(it, Modifier.testTag("ai-ask-glasses-reason"), style = MaterialTheme.typography.bodySmall) }
        if (questions.hostEnabled) Text("While Even AI is awake, a question spoken to the glasses is sent to the host when you stop speaking.", style = MaterialTheme.typography.bodySmall)
        if (monitor.status.isNotEmpty()) Text(monitor.status, Modifier.testTag("ai-request-status"))
        if (questions.answer.isNotEmpty()) Text(questions.answer, Modifier.testTag("ai-last-answer"))
        if (view.question.isNotEmpty()) Text("Glasses question: ${view.question}")
        if (view.answer.isNotEmpty()) Text("Glasses reply: ${view.answer}")
        Text("Local history", style = MaterialTheme.typography.titleMedium)
        if (questions.turns.isEmpty()) Text("No completed conversations.")
        questions.turns.asReversed().forEach { turn ->
            ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                Text(turn.question, style = MaterialTheme.typography.titleSmall); Text(turn.answer)
                TextButton(onClick = { questions.deleteTurn(turn.id) }) { Text("Delete") }
            } }
        }
        if (questions.turns.isNotEmpty()) TextButton(onClick = { questions.clearTurns() }) { Text("Clear local history") }
        EvenAiControls(view, ready, emulator, ::sendAction, ::requestHistory,
            session?.glassFeatures?.collectAsState()?.value?.evenAi)
    }
}

internal fun mockAnswer(question: String): String {
    val now = java.time.Instant.now()
    val offset = java.time.ZoneId.systemDefault().rules.getOffset(now).totalSeconds / 60
    return dev.h82.evenrealities.bindings.mockAiAnswer(question, "", now.toEpochMilli(), offset)
}
