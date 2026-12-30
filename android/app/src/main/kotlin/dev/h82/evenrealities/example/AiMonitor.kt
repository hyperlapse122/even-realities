package dev.h82.evenrealities.example

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.LinkPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The glasses keep an Even AI session open while the user looks at another tab, so its state belongs to the app. */
@Stable
internal class AiMonitor(val history: ConversationHistory) {
    val model = AiSessionState()
    var view by mutableStateOf(model.view)
        private set
    var pendingTurn by mutableStateOf<Long?>(null)
    var status by mutableStateOf("")
    /** Changes when a session ends, so work started for that session can stop. */
    var endedSessions by mutableIntStateOf(0)
        private set
    private var requestId = 0L

    fun publish() { view = model.view }
    fun nextRequestId(): Long { requestId = (requestId + 1).coerceAtMost(0xffff_ffffL); return requestId }

    fun linkChanged(generation: ULong, ready: Boolean, error: String?) {
        if (generation != model.view.generation) ended()
        model.bind(generation)
        if (model.view.active && !ready) { ended(); model.disconnected(error) }
        publish()
    }

    /** Returns the history page that the glasses asked for, if any. */
    fun received(generation: ULong, json: String): JSONObject? {
        model.apply(generation, json)
        publish()
        if (generation != model.view.generation) return null
        val packet = JSONObject(json)
        if (packet.optJSONObject("ctrl")?.optInt("status") in setOf(3, 4)) ended()
        val reply = packet.optJSONObject("reply")
        if (reply != null && reply.optLong("turnId", -1) == pendingTurn && reply.optInt("fTextEnd") != 0) pendingTurn = null
        return packet.optJSONObject("history")?.optJSONObject("pageRequest")
    }

    private fun ended() { pendingTurn = null; endedSessions++ }
}

@Composable
internal fun rememberAiMonitor(session: EvenRealities?, emulator: Boolean): AiQuestions {
    val prefs = LocalContext.current.getSharedPreferences("inference", Context.MODE_PRIVATE)
    val scope = rememberCoroutineScope()
    val history = remember {
        ConversationHistory({ prefs.edit().putString("history", it).apply() }, prefs.getString("history", "[]").orEmpty())
    }
    val questions = remember(session) {
        AiQuestions(AiMonitor(history), scope, session?.let { sdk -> object : AiPort {
            override val emulator get() = sdk.isEmulator
            override suspend fun submit(action: String, payload: String) { sdk.submitAction(action, payload) }
            override suspend fun takeCapture() = sdk.takeEvenAiCapture()
        } }, InferencePreferences(prefs))
    }
    val monitor = questions.monitor
    DisposableEffect(questions) { onDispose { questions.cancel() } }
    LaunchedEffect(monitor.endedSessions) { questions.cancel() }
    LaunchedEffect(questions, emulator) {
        if (session == null) return@LaunchedEffect
        launch {
            session.snapshot.collect { snapshot ->
                val link = snapshot.links.firstOrNull { it.role == DeviceRole.G2_RIGHT }
                val ready = link?.phase == LinkPhase.READY
                monitor.linkChanged(link?.generation ?: 0u, ready, link?.error)
                questions.linkChanged(link?.generation ?: 0u, ready)
            }
        }
        launch { session.glassFeatures.collect { questions.observe(it.evenAi) } }
        session.events.collect { event ->
            if (event.role != DeviceRole.G2_RIGHT || event.service?.toInt() != 7) return@collect
            try {
                val request = monitor.received(event.generation, decodeAiPayload(event.payload)) ?: return@collect
                val view = monitor.view
                val body = AiRequests.history(view.sessionId, emulator, view.active, request.optLong("requestId"),
                    request.optInt("direction"), request.optLong("anchorId"), request.optInt("maxRecords"), history.requestRecords())
                try {
                    session.submitAction("action.ai.g2-even-ai-serve-local-history", body.toString())
                    monitor.status = "History reply queued; awaiting glasses response."
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { monitor.status = e.message ?: "Could not send history." }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { monitor.status = "Could not decode an Even AI event: ${e.cause?.message ?: e.message}" }
        }
    }
    return questions
}
