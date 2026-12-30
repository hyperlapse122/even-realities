package dev.h82.evenrealities.example

import org.json.JSONArray
import org.json.JSONObject

internal data class ConversationTurn(val id: Long, val createdAt: Long, val turnId: Long, val question: String, val answer: String)

/** Completed turns only; persistence is supplied by the application. */
internal class ConversationHistory(private val save: (String) -> Unit, initial: String = "[]") {
    private var records = parse(initial).takeLast(100)
    private var nextId = maxOf((records.maxOfOrNull { maxOf(it.id, it.turnId) } ?: 0L) + 1L,
        runCatching { JSONObject(initial).optLong("nextId", 1L) }.getOrDefault(1L))
    fun snapshot() = records.toList()
    fun add(question: String, answer: String, nowMs: Long): ConversationTurn {
        require(question.isNotBlank() && answer.isNotBlank())
        check(nextId < Long.MAX_VALUE) { "Conversation ID space exhausted" }
        val next = nextId++
        val item = ConversationTurn(next, nowMs / 1000L, next, question.trim(), answer.trim())
        records = (records + item).takeLast(100); persist(); return item
    }
    fun delete(id: Long) { records = records.filterNot { it.id == id }; persist() }
    fun clear() { records = emptyList(); persist() }
    fun requestRecords() = JSONArray().apply {
        records.forEach { put(JSONObject().put("id", it.id).put("createdAt", it.createdAt).put("turnId", it.turnId).put("question", it.question).put("answer", it.answer)) }
    }
    private fun persist() { save(JSONObject().put("nextId", nextId).put("records", requestRecords()).toString()) }
    private fun parse(value: String): List<ConversationTurn> = try {
        val array = if (value.trimStart().startsWith("[")) JSONArray(value) else JSONObject(value).getJSONArray("records")
        (0 until array.length()).map { array.getJSONObject(it) }.map {
            ConversationTurn(it.getLong("id"), it.getLong("createdAt"), it.getLong("turnId"), it.getString("question"), it.getString("answer"))
        }.filter { it.id > 0 && it.question.isNotBlank() && it.answer.isNotBlank() }
    } catch (_: Exception) { emptyList() }
}
