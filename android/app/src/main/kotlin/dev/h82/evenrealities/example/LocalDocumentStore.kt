package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.AppDocument
import dev.h82.evenrealities.bindings.AppStorage
import dev.h82.evenrealities.bindings.StorageException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

internal data class LocalNote(val id: String, val title: String, val body: String)
internal data class LocalQuickItem(val id: String, val text: String, val checked: Boolean)

internal enum class DocumentStatus { MISSING, LOADED, CORRUPT, ERROR }

internal data class LocalDocumentState(
    val notes: List<LocalNote> = emptyList(),
    val items: List<LocalQuickItem> = emptyList(),
    val tools: ToolsValues = ToolsValues(),
    val status: DocumentStatus = DocumentStatus.MISSING,
    val error: String? = null,
)

/** Owns one feature document on the example app’s UI thread. */
internal class LocalDocumentStore(
    private val storage: Result<AppStorage>,
    private val document: AppDocument,
    legacyNotes: () -> String? = { null },
    legacyItems: () -> String? = { null },
    private val legacyTools: () -> ToolsValues? = { null },
) {
    private val filename = when (document) {
        AppDocument.TOOLS_SETTINGS -> "tools_settings.json"
        AppDocument.G2_APPS_DATA -> "g2_apps_data.json"
        else -> error("Unsupported local feature document")
    }
    private val current = MutableStateFlow(load(legacyNotes, legacyItems))
    val state = current.asStateFlow()
    val canWrite = current.value.error == null

    fun addNote(title: String, body: String, newestFirst: Boolean = true): LocalNote? {
        val clean = body.trim()
        if (clean.isEmpty()) return null
        val note = LocalNote(UUID.randomUUID().toString(), title.trim().ifEmpty { "Untitled" }, clean)
        val value = current.value
        val notes = if (newestFirst) listOf(note) + value.notes else value.notes + note
        return note.takeIf { save(value.copy(notes = notes)) }
    }

    fun deleteNote(id: String) {
        val value = current.value
        save(value.copy(notes = value.notes.filterNot { it.id == id }))
    }

    fun addItem(text: String): LocalQuickItem? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val value = current.value
        var id: String
        do {
            id = UUID.randomUUID().toString()
        } while (value.items.any { it.id.hashCode() == id.hashCode() })
        val item = LocalQuickItem(id, clean, false)
        return item.takeIf { save(value.copy(items = value.items + item)) }
    }

    fun setItemChecked(id: String, checked: Boolean): Boolean {
        val value = current.value
        return save(value.copy(items = value.items.map { if (it.id == id) it.copy(checked = checked) else it }))
    }

    fun deleteItem(id: String): Boolean {
        val value = current.value
        return save(value.copy(items = value.items.filterNot { it.id == id }))
    }

    /** Damaged storage stays untouched, but the choice still applies until the app closes. */
    fun updateTools(change: (ToolsValues) -> ToolsValues): Boolean {
        val value = current.value
        val next = value.copy(tools = change(value.tools))
        if (save(next)) return true
        current.value = current.value.copy(tools = next.tools)
        return false
    }

    private fun load(legacyNotes: () -> String?, legacyItems: () -> String?): LocalDocumentState {
        return try {
            val raw = storage.getOrThrow().readDocument(document)
            if (raw == null) {
                val notes = legacyNotes()
                val items = legacyItems()
                val tools = legacyTools()
                if (notes.isNullOrBlank() && items.isNullOrBlank() && tools == null) return LocalDocumentState()
                LocalDocumentState(
                    notes = notes?.takeUnless(String::isBlank)?.let(::decodeLegacyNotes).orEmpty(),
                    items = items?.takeUnless(String::isBlank)?.let { decodeItems(JSONArray(it)) }.orEmpty(),
                    tools = tools ?: ToolsValues(),
                    status = DocumentStatus.LOADED,
                )
            } else {
                val json = JSONObject(raw)
                if (json.get("version") != 1) throw JSONException("Unsupported document version")
                LocalDocumentState(
                    notes = json.getJSONArray("notes").objects().map { note ->
                        LocalNote(note.string("id"), note.string("title"), note.string("body"))
                    },
                    items = decodeItems(json.getJSONArray("items")),
                    tools = if (document == AppDocument.TOOLS_SETTINGS) decodeTools(json, legacyTools() ?: ToolsValues()) else ToolsValues(),
                    status = DocumentStatus.LOADED,
                )
            }
        } catch (e: StorageException.InvalidJson) {
            LocalDocumentState(status = DocumentStatus.CORRUPT, error = "Parsing $filename failed: ${e.message}")
        } catch (e: JSONException) {
            LocalDocumentState(status = DocumentStatus.CORRUPT, error = "Parsing $filename failed: ${e.message}")
        } catch (e: Exception) {
            LocalDocumentState(status = DocumentStatus.ERROR, error = "Reading $filename failed: ${e.message}")
        }
    }

    private fun decodeLegacyNotes(raw: String): List<LocalNote> =
        JSONArray(raw).objects().map { note ->
            if (document == AppDocument.TOOLS_SETTINGS) {
                LocalNote(note.string("id"), note.string("title"), note.string("body"))
            } else {
                val body = note.string("text")
                LocalNote(note.string("id"), body.lineSequence().first().take(120), body)
            }
        }

    private fun decodeItems(array: JSONArray): List<LocalQuickItem> =
        array.objects().map { item ->
            val checked = item.get("checked") as? Boolean ?: throw JSONException("Invalid checked value")
            LocalQuickItem(item.string("id"), item.string("text"), checked)
        }

    private fun save(value: LocalDocumentState): Boolean {
        if (!canWrite) return false
        return try {
            val notes = JSONArray(value.notes.map { note ->
                JSONObject().put("id", note.id).put("title", note.title).put("body", note.body)
            })
            val items = JSONArray(value.items.map { item ->
                JSONObject().put("id", item.id).put("text", item.text).put("checked", item.checked)
            })
            val raw = JSONObject().put("version", 1).put("notes", notes).put("items", items)
                .also { if (document == AppDocument.TOOLS_SETTINGS) encodeTools(value.tools, it) }.toString()
            storage.getOrThrow().writeDocument(document, raw)
            current.value = value.copy(status = DocumentStatus.LOADED, error = null)
            true
        } catch (e: Exception) {
            current.value = current.value.copy(status = DocumentStatus.ERROR, error = "Writing $filename failed: ${e.message}")
            false
        }
    }
}

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)

private fun JSONObject.string(key: String): String =
    get(key) as? String ?: throw JSONException("Invalid $key value")
