package dev.h82.evenrealities.example

import org.json.JSONObject

internal data class AiView(
    val generation: ULong = 0u, val sessionId: Long = 1, val active: Boolean = false,
    val status: String = "Waiting for glasses", val error: String? = null,
    val question: String = "", val answer: String = "", val replyTurn: Long? = null,
    val voiceEnabled: Boolean? = null, val selectedAgent: String = "", val agentMenu: String = "",
    val skill: String = "", val historyStatus: String = "", val historyRecords: List<String> = emptyList(),
    val lastPacket: String = ""
)
private data class HistoryRequest(val direction: Int, val generation: ULong, val sessionId: Long)

/** View-level state only: all packet parsing and wire encoding are provided by the Rust SDK. */
internal class AiSessionState {
    var view = AiView(); private set
    private val historyRequests = mutableMapOf<Long, HistoryRequest>()
    private val localTurns = linkedSetOf<Long>()
    fun markLocalTurn(id: Long) { localTurns.add(id); if (localTurns.size > 100) localTurns.remove(localTurns.first()) }
    fun forgetLocalTurn(id: Long) { localTurns.remove(id) }
    fun bind(generation: ULong) {
        if (generation != view.generation) { historyRequests.clear(); localTurns.clear(); view = AiView(generation = generation) }
    }
    fun disconnected(detail: String?) {
        historyRequests.clear(); localTurns.clear()
        view = view.copy(active = false, status = "Glasses disconnected", error = detail, historyStatus = "", historyRecords = emptyList())
    }
    fun registerHistory(id: Long, direction: Int) {
        historyRequests[id] = HistoryRequest(direction, view.generation, view.sessionId)
        view = view.copy(historyStatus = "Requested history #$id", historyRecords = emptyList())
    }
    fun cancelHistory(id: Long) { historyRequests.remove(id) }
    fun expireHistory(id: Long): Boolean {
        if (historyRequests.remove(id) == null) return false
        view = view.copy(historyStatus = "History #$id timed out", error = "History request timed out")
        return true
    }
    fun apply(generation: ULong, json: String): AiView {
        if (generation != view.generation) return view
        val p = JSONObject(json)
        val ctrl = p.optJSONObject("ctrl")
        val id = p.optLong("sessionId", 0)
        if (ctrl != null && id > 0) view = view.copy(sessionId = id)
        if (ctrl != null) {
            val code = ctrl.optInt("errorCode")
            if (code != 0) view = view.copy(error = "Even AI control error $code")
            view = when (ctrl.optInt("status")) {
                1 -> view.copy(active = true, status = "Glasses woke Even AI")
                3 -> view.copy(active = false, status = "Ended from glasses")
                4 -> view.copy(active = false, status = "Glasses are idle")
                else -> view
            }
        }
        p.optJSONObject("config")?.let { config -> view = view.copy(voiceEnabled = config.optInt("voiceSwitch") == 0) }
        p.optJSONObject("vad")?.let { vad -> view = view.copy(status = "Voice activity: ${vad.optInt("vadStatus")}") }
        p.optJSONObject("ask")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { view = view.copy(question = it) }
        p.optJSONObject("reply")?.let { reply ->
            val turn = reply.optLong("turnId")
            if (turn in localTurns) return@let
            val text = reply.optString("text")
            val answer = if (reply.optInt("cmdCnt") == 0 || view.replyTurn != turn) text else view.answer + text
            val code = reply.optInt("errorCode")
            view = view.copy(answer = answer, replyTurn = turn,
                status = if (reply.optInt("fTextEnd") != 0) "Glasses response complete" else "Receiving glasses response",
                error = if (code != 0) "Even AI reply error $code" else view.error)
        }
        p.optJSONObject("skill")?.let { view = view.copy(skill = it.toString(), status = "Glasses skill received") }
        p.optJSONObject("agentMenu")?.let { view = view.copy(agentMenu = it.toString()) }
        p.optJSONObject("agentSwitchInfo")?.let { view = view.copy(selectedAgent = it.toString()) }
        p.optJSONObject("history")?.let { history ->
            val item = history.optJSONObject("pageItem")
            val end = history.optJSONObject("pageEnd")
            val page = item ?: end
            if (page != null) {
                val requestId = page.optLong("requestId", -1)
                val pending = historyRequests[requestId]
                val matches = pending != null && pending.direction == page.optInt("direction", -1) && pending.generation == generation && (id == 0L || pending.sessionId == 0L || id == pending.sessionId)
                if (matches && item != null) view = view.copy(historyRecords = (view.historyRecords + item.toString()).takeLast(100), historyStatus = "Received history item for #$requestId")
                if (matches && end != null) {
                    historyRequests.remove(requestId)
                    val status = end.optInt("status")
                    view = view.copy(historyStatus = "History #$requestId completed: ${end.optInt("itemCount")} items", error = if (status != 0) "History error $status" else view.error)
                }
            }
        }
        view = view.copy(lastPacket = "command ${p.optInt("commandId")} · magic ${p.optInt("magic")}")
        return view
    }
}
