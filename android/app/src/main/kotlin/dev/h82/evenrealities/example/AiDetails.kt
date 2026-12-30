package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import org.json.JSONObject

private fun JSONObject.value(key: String): String? = opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.ifBlank { null }
private fun JSONObject.positive(key: String): Long? = optLong(key).takeIf { it > 0 }

internal data class AiHistoryRecord(
    val stableId: Long, val createdAt: Long, val time: String?, val topic: String?, val topicId: Long?, val anchorId: Long?,
    val askId: Long?, val replyId: Long?, val question: String?, val reply: String?, val skillInstance: Long?, val skill: String?,
    val agent: String?, val direction: String,
)

private val SKILLS = listOf("None", "Brightness", "Translate", "Notifications", "Teleprompt", "Navigation", "Conversation",
    "Quicklist", "Auto brightness", "Note", "Calendar", "EvenHub", "Terminal", "Even AI")
internal const val HISTORY_SHOWN = 8

/** Newest first. A record that arrives again replaces the earlier copy. */
internal fun aiHistoryRecords(items: List<String>): List<AiHistoryRecord> {
    val records = linkedMapOf<Pair<Long, Long>, AiHistoryRecord>()
    for (item in items) {
        val page = runCatching { JSONObject(item) }.getOrNull() ?: continue
        val record = page.optJSONObject("record") ?: continue
        val topic = page.optJSONObject("topic"); val skill = record.optJSONObject("skill")
        val ask = record.optJSONObject("ask"); val reply = record.optJSONObject("reply")
        val created = record.optLong("createdAtUtcS")
        val askId = ask?.positive("id"); val replyId = reply?.positive("id")
        val id = replyId ?: askId?.plus(1) ?: created
        records[id to created] = AiHistoryRecord(id, created, topic?.value("timeText"), topic?.value("title"),
            topic?.positive("topicId"), topic?.positive("anchorId"), askId, replyId,
            ask?.value("text") ?: record.optJSONObject("prompt")?.value("text"), reply?.value("text"),
            skill?.positive("skillInstanceId"), skill?.let { SKILLS.getOrNull(it.optInt("skillId")) ?: "Skill ${it.optInt("skillId")}" },
            record.optJSONObject("agentSwitchInfo")?.value("primaryText"),
            when (val code = page.optInt("direction")) { 1 -> "Latest"; 2 -> "Older"; 3 -> "Newer"; else -> "Code $code" })
    }
    return records.values.sortedWith(compareByDescending<AiHistoryRecord> { it.createdAt }.thenByDescending { it.stableId })
}

@Composable
internal fun AiHistory(items: List<String>) {
    val records = remember(items) { aiHistoryRecords(items) }
    var selected by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    if (records.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${records.size} records received", Modifier.testTag("ai-history-count"))
        records.take(HISTORY_SHOWN).forEach { record ->
            val key = record.stableId to record.createdAt
            FilterChip(selected == key, { selected = key }, { Text(record.topic ?: record.time ?: "Record #${record.stableId}") },
                Modifier.testTag("ai-history-record-${record.stableId}"))
            Text("Q: ${record.question.orEmpty().take(60)}\nA: ${record.reply.orEmpty().take(80)}", style = MaterialTheme.typography.bodySmall)
        }
        val record = records.firstOrNull { it.stableId to it.createdAt == selected }
        if (record == null) Text("Select a conversation to see its details.", Modifier.testTag("ai-history-select-hint"))
        else Column(Modifier.testTag("ai-history-selected"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FeatureHeading("Selected conversation")
            listOf(
                "Stable ID" to record.stableId, "Created" to reportTime(record.createdAt.takeIf { it > 0 }?.times(1000)),
                "Time" to record.time, "Topic" to record.topic, "Ask ID" to record.askId, "Reply ID" to record.replyId,
                "Skill instance" to record.skillInstance, "Skill" to record.skill, "Agent" to record.agent, "Direction" to record.direction,
                "Topic ID / anchor" to "${record.topicId ?: NOT_REPORTED} / ${record.anchorId ?: NOT_REPORTED}",
                "Question" to record.question, "Reply" to record.reply,
            ).forEach { (label, value) -> InfoRow(label, value?.toString() ?: NOT_REPORTED) }
        }
    }
}

/** The SDK reports a refusal as a code and its number, such as `evenai_response_error: 7`. */
internal fun aiRefusal(json: String?): String? {
    val error = runCatching { JSONObject(json.orEmpty()) }.getOrNull()?.value("error") ?: return null
    val number = Regex("(?:evenai_response_error|g2_result_code): (\\d+)").matchEntire(error)?.groupValues?.get(1)
    return number?.let { "The glasses rejected the last Even AI request (error $it)." } ?: error
}

@Composable
internal fun AiSessionDetails(json: String) {
    val state = remember(json) { runCatching { JSONObject(json) }.getOrNull() } ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoRow("Started by", state.value("triggerSource") ?: NOT_REPORTED, "ai-trigger")
        InfoRow("Session / turn / heartbeats", listOf("sessionId", "turnId", "heartbeatCount").joinToString(" / ") { state.value(it) ?: NOT_REPORTED }, "ai-session-counters")
        state.value("skillEvent")?.let { InfoRow("Last skill event", it, "ai-skill-event") }
        val skills = state.optJSONArray("skills")
        if (skills != null && skills.length() > 0) InfoRow("Recent skills",
            (maxOf(0, skills.length() - 4) until skills.length()).mapNotNull(skills::optJSONObject).joinToString("\n") {
                val chosen = it.optJSONArray("selectedActionIds")?.takeIf { ids -> ids.length() > 0 }?.join(", ")
                "${it.value("skillName")} #${it.value("instanceId")} · ${if (it.optBoolean("active")) "active" else "closed"}${chosen?.let { ids -> " · choice $ids" }.orEmpty()}"
            }, "ai-skills")
    }
}
