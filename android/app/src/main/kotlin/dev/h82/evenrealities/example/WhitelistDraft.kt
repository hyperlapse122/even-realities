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
    fun request(apps: List<Pair<String, String>>): String = JSONObject()
        .put("apps", JSONArray().apply { apps.forEach { put(JSONObject().put("id", it.first).put("name", it.second)) } })
        .put("calendar", true).put("call", true).put("message", true).put("iosMail", true).put("enabled", true).toString()
}
