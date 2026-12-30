package dev.h82.evenrealities.example

import org.json.JSONArray
import org.json.JSONObject

/** User-editable choices. Wire-format serialization remains in the shared Rust SDK. */
internal object WhitelistDraft {
    val defaults = listOf(
        "com.android.even_calendar" to "Calendar",
        "com.android.even_phone" to "Phone",
        "com.android.even_sms" to "Messages",
        "com.google.android.gm" to "Gmail",
        "com.kakao.talk" to "KakaoTalk",
        "dev.h82.evenrealities.example" to "EvenRealities"
    )
    fun add(apps: List<Pair<String, String>>, id: String, name: String): List<Pair<String, String>> {
        val trimmed = id.trim()
        require(trimmed.isNotEmpty()) { "Enter an app ID" }
        if (apps.any { it.first == trimmed }) return apps
        require(apps.size < 60) { "Whitelist limit of 60 reached" }
        return apps + (trimmed to name.trim().ifEmpty { trimmed })
    }
    fun request(apps: List<Pair<String, String>>, disabled: Boolean = false): String = JSONObject()
        .put("apps", JSONArray().apply { apps.forEach { put(JSONObject().put("id", it.first).put("name", it.second)) } })
        .put("calendar", true).put("call", true).put("message", true).put("iosMail", true).put("enabled", true).put("whitelistDisabled", disabled).toString()
    fun crcText(state: JSONObject) = "List checksum: " + if (state.isNull("whitelistCrc")) "none yet" else "0x" + state.getLong("whitelistCrc").toString(16)
    /** The glasses answer 1 or 3 when they need the file, and the SDK then sends it again. */
    fun checkText(state: JSONObject) = "Check on the glasses: " + when (val code = if (state.isNull("whitelistStatus")) null else state.optLong("whitelistStatus")) {
        null -> "not done yet"; 1L -> "the glasses had no list, so it was sent again"; 2L -> "the lists match"; 3L -> "the lists differed, so it was sent again"; else -> "answered with code $code"
    }
    fun transferText(state: JSONObject): String {
        val file = state.optJSONObject("fileService")
        val error = state.optString("settingsError").takeUnless { state.isNull("settingsError") || it.isBlank() }
        return "Transfer: ${file?.optString("status") ?: "none yet"}${error?.let { " ($it)" }.orEmpty()}"
    }
}
