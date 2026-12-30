package dev.h82.evenrealities.example

import org.json.JSONArray
import org.json.JSONObject

/** Typed UI inputs for the shared SDK action contract. */
internal object AiRequests {
    fun base(sessionId: Long, renode: Boolean, active: Boolean): JSONObject {
        require(sessionId in 0..0xffff_ffffL) { "Session ID is outside the uint32 range" }
        return JSONObject().put("sessionId", sessionId).put("renode", renode).put("active", active)
    }
    fun ask(sessionId: Long, renode: Boolean, active: Boolean, question: String, answer: String, turnId: Long): JSONObject {
        require(turnId >= 0 && answer.isNotBlank()) { "A completed answer and non-negative turn ID are required" }
        return base(sessionId, renode, active).put("question", question).put("answer", answer).put("turnId", turnId)
    }
    fun history(sessionId: Long, renode: Boolean, active: Boolean, id: Long, direction: Int, anchor: Long, limit: Int, records: JSONArray? = null): JSONObject {
        require(id in 0..0xffff_ffffL && direction in 0..3 && anchor >= 0 && limit >= 0) { "Invalid history request" }
        return base(sessionId, renode, active).put("requestId", id).put("direction", direction).put("anchorId", anchor)
            .put("maxRecords", limit).apply { if (records != null) put("records", records) }
    }
}
