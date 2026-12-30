package dev.h82.evenrealities.example

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal data class NotificationPrefs(val enabled: Boolean = true, val autoDisplay: Boolean = true, val durationSec: Int = 8,
    val avoidDisturb: Boolean = false, val forwardIncoming: Boolean = false)
internal data class Translation(val target: String, val output: String)

/** The tool choices kept in the versioned tools document beside notes and the quick list. */
internal data class ToolsValues(
    val prefs: NotificationPrefs = NotificationPrefs(),
    val whitelist: List<Pair<String, String>> = WhitelistDraft.defaults,
    val whitelistDisabled: Boolean = false,
    val weather: MockWeather = MockTools.weather(),
    val events: List<MockEvent> = MockTools.events(),
    val translation: Translation? = null,
)

internal fun encodeTools(value: ToolsValues, into: JSONObject): JSONObject = into
    .put("notificationPrefs", JSONObject().put("enabled", value.prefs.enabled).put("autoDisplay", value.prefs.autoDisplay)
        .put("durationSec", value.prefs.durationSec).put("avoidDisturb", value.prefs.avoidDisturb).put("forwardIncoming", value.prefs.forwardIncoming))
    .put("whitelistApps", JSONArray(value.whitelist.map { JSONObject().put("id", it.first).put("name", it.second) }))
    .put("whitelistDisabled", value.whitelistDisabled)
    .put("weather", value.weather.let { JSONObject().put("city", it.city).put("temperature", it.temperature).put("condition", it.condition).put("icon", it.icon) })
    .put("events", JSONArray(value.events.map { JSONObject().put("title", it.title).put("time", it.time).put("location", it.location) }))
    .put("lastTranslation", value.translation?.let { JSONObject().put("target", it.target).put("output", it.output) } ?: JSONObject.NULL)

/** One damaged section falls back alone, so a bad weather record cannot hide the allowed apps. */
internal fun decodeTools(json: JSONObject, fallback: ToolsValues): ToolsValues {
    fun rows(key: String) = json.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) }
    fun JSONObject.text(key: String) = opt(key) as? String
    return ToolsValues(
        prefs = json.optJSONObject("notificationPrefs")?.let {
            val d = NotificationPrefs()
            fun flag(key: String, other: Boolean) = it.opt(key) as? Boolean ?: other
            NotificationPrefs(flag("enabled", d.enabled), flag("autoDisplay", d.autoDisplay),
                (it.opt("durationSec") as? Number)?.toInt()?.coerceIn(3, 30) ?: d.durationSec,
                flag("avoidDisturb", d.avoidDisturb), flag("forwardIncoming", d.forwardIncoming))
        } ?: fallback.prefs,
        whitelist = rows("whitelistApps")?.mapNotNull {
            val id = it.text("id")?.trim().orEmpty()
            if (id.isEmpty()) null else id to it.text("name")?.trim().orEmpty().ifEmpty { id }
        }?.take(60) ?: fallback.whitelist,
        whitelistDisabled = json.opt("whitelistDisabled") as? Boolean ?: fallback.whitelistDisabled,
        weather = json.optJSONObject("weather")?.let {
            val city = it.text("city"); val condition = it.text("condition"); val temperature = it.opt("temperature") as? Number
            if (city == null || condition == null || temperature == null) null
            else MockWeather(city, temperature.toInt(), condition, (it.opt("icon") as? Number)?.toInt() ?: MockTools.weather().icon)
        } ?: fallback.weather,
        events = rows("events")?.mapNotNull {
            MockEvent(it.text("title") ?: return@mapNotNull null, it.text("time") ?: return@mapNotNull null, it.text("location") ?: return@mapNotNull null)
        } ?: fallback.events,
        translation = if (!json.has("lastTranslation")) fallback.translation else json.optJSONObject("lastTranslation")?.let {
            Translation(it.text("target") ?: return@let null, it.text("output") ?: return@let null)
        },
    )
}

/** Earlier builds kept each section in its own preference. Null when there is nothing to carry over. */
internal fun legacyToolsValues(context: Context): ToolsValues? {
    val mock = context.getSharedPreferences("mock_tools", Context.MODE_PRIVATE)
    val sent = context.getSharedPreferences("notifications", Context.MODE_PRIVATE)
    if (listOf("whitelist", "weather", "events", "translation").none(mock::contains) &&
        listOf("sendEnabled", "autoDisplay", "duration", "avoidDisturb", "capture").none(sent::contains)) return null
    val json = JSONObject()
    fun <T> read(parse: () -> T): T? = try { parse() } catch (_: Exception) { null }
    mock.getString("whitelist", null)?.let { raw -> read { json.put("whitelistApps", JSONArray(raw)) } }
    mock.getString("weather", null)?.let { raw -> read { json.put("weather", JSONObject(raw)) } }
    mock.getString("events", null)?.let { raw -> read { json.put("events", JSONArray(raw)) } }
    val target = mock.getString("language", "").orEmpty()
    if (target.isNotEmpty()) json.put("lastTranslation", JSONObject().put("target", target).put("output", mock.getString("translation", "").orEmpty()))
    val d = NotificationPrefs()
    return decodeTools(json, ToolsValues()).copy(prefs = NotificationPrefs(sent.getBoolean("sendEnabled", d.enabled), sent.getBoolean("autoDisplay", d.autoDisplay),
        sent.getInt("duration", d.durationSec).coerceIn(3, 30), sent.getBoolean("avoidDisturb", d.avoidDisturb), sent.getBoolean("capture", d.forwardIncoming)))
}

internal fun storageText(state: LocalDocumentState) = when (state.status) {
    DocumentStatus.MISSING -> "Saved tools: nothing saved yet, showing defaults"
    DocumentStatus.LOADED -> "Saved tools: loaded"
    DocumentStatus.CORRUPT -> "Saved tools: the saved file is damaged, so defaults are shown and changes last until the app closes"
    DocumentStatus.ERROR -> "Saved tools: ${state.error ?: "unknown storage error"}"
}
