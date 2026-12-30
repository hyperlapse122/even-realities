package dev.h82.evenrealities.example

import androidx.compose.ui.platform.testTag

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import org.json.JSONArray
import org.json.JSONObject

private fun showText(session: EvenRealities?, title: String, body: String) {
    val page = MockTools.clippedPage(title, body)
    session?.performAction("action.tools.send-text-to-glasses", JSONObject().put("title", page.first).put("body", page.second).toString())
}

@Composable
internal fun MockTranslationPanel(session: EvenRealities?) {
    val prefs = LocalContext.current.getSharedPreferences("mock_tools", Context.MODE_PRIVATE)
    var text by remember { mutableStateOf("How is the weather today?") }
    var result by remember { mutableStateOf(prefs.getString("translation", "").orEmpty()) }
    var target by remember { mutableStateOf(prefs.getString("language", "").orEmpty()) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Translation demo", style = MaterialTheme.typography.titleLarge)
        Text("Local mock translations do not use an AI service.")
        OutlinedTextField(text, { text = it }, label = { Text("Text to translate") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("English" to "en", "日本語" to "ja", "한국어" to "ko").forEach { (label, code) ->
                OutlinedButton(onClick = { target = code; result = dev.h82.evenrealities.bindings.mockTranslate(text, code); prefs.edit().putString("language", code).putString("translation", result).apply() }) { Text(label) }
            }
        }
        if (target.isNotBlank()) {
            Text("${target.uppercase()}: $result")
            OutlinedButton(enabled = session != null, onClick = { showText(session, "Translate ($target)", result) }) { Text("Show on glasses") }
        }
    }
}

@Composable
internal fun MockNotesPanel(session: EvenRealities?, store: LocalDocumentStore) {
    val state by store.state.collectAsState()
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Notes demo", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(title, { title = it }, label = { Text("Note title") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(body, { body = it }, label = { Text("Note body") }, modifier = Modifier.fillMaxWidth())
        Button(enabled = body.isNotBlank(), onClick = { if (store.addNote(title, body) != null) body = "" }) { Text("Save note") }
        LocalDocumentError(state, store.canWrite)
        state.notes.forEach { note ->
            ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                Text(note.title, style = MaterialTheme.typography.titleMedium); Text(note.body)
                Row { TextButton(enabled = session != null, onClick = { showText(session, "Notes · ${note.title}", note.body) }) { Text("Show on glasses") }; TextButton(onClick = { store.deleteNote(note.id) }) { Text("Delete") } }
            } }
        }
    }
}

@Composable
internal fun MockBriefingPanel(session: EvenRealities?) {
    val prefs = LocalContext.current.getSharedPreferences("mock_tools", Context.MODE_PRIVATE)
    val initialWeather = remember { try { JSONObject(prefs.getString("weather", "{}").orEmpty()).let { MockWeather(it.getString("city"), it.getInt("temperature"), it.getString("condition"), it.getInt("icon")) } } catch (_: Exception) { MockTools.weather() } }
    val initialEvents = remember { try { JSONArray(prefs.getString("events", "[]").orEmpty()).let { a -> (0 until a.length()).map { a.getJSONObject(it).let { e -> MockEvent(e.getString("title"), e.getString("time"), e.getString("location")) } } } } catch (_: Exception) { emptyList() } }
    var weather by remember { mutableStateOf(initialWeather) }
    var events by remember { mutableStateOf(initialEvents) }
    var city by remember { mutableStateOf(weather.city) }; var temperature by remember { mutableStateOf(weather.temperature.toString()) }; var condition by remember { mutableStateOf(weather.condition) }; var icon by remember { mutableStateOf(weather.icon.toString()) }
    var title by remember { mutableStateOf("") }; var time by remember { mutableStateOf("") }; var location by remember { mutableStateOf("") }; var error by remember { mutableStateOf("") }
    fun save(w: MockWeather, e: List<MockEvent>) {
        weather = w; events = e
        prefs.edit().putString("weather", JSONObject().put("city", w.city).put("temperature", w.temperature).put("condition", w.condition).put("icon", w.icon).toString()).putString("events", JSONArray().apply { e.forEach { put(JSONObject().put("title", it.title).put("time", it.time).put("location", it.location)) } }.toString()).apply()
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Weather and calendar demo", style = MaterialTheme.typography.titleLarge)
        Text("${weather.city} · ${weather.condition} · ${weather.temperature}°C")
        listOf(Triple("City", city, { s: String -> city = s }), Triple("Temperature °C", temperature, { s: String -> temperature = s }), Triple("Condition", condition, { s: String -> condition = s }), Triple("Weather icon code", icon, { s: String -> icon = s })).forEach { (label, value, update) -> OutlinedTextField(value, update, label = { Text(label) }, modifier = Modifier.fillMaxWidth()) }
        OutlinedButton(onClick = { try { save(MockTools.weather(city, temperature, condition, icon), events); error = "" } catch (e: IllegalArgumentException) { error = e.message.orEmpty() } }) { Text("Save weather") }
        events.forEachIndexed { index, event -> Row(Modifier.fillMaxWidth()) { Text("${event.time} · ${event.title} · ${event.location}", Modifier.weight(1f)); TextButton(onClick = { save(weather, events.filterIndexed { i, _ -> i != index }) }) { Text("Remove") } } }
        listOf(Triple("Event title", title, { s: String -> title = s }), Triple("Event time", time, { s: String -> time = s }), Triple("Event location", location, { s: String -> location = s })).forEach { (label, value, update) -> OutlinedTextField(value, update, label = { Text(label) }, modifier = Modifier.fillMaxWidth()) }
        Button(onClick = { try { save(weather, events + MockTools.event(title, time, location)); title = ""; time = ""; location = ""; error = "" } catch (e: IllegalArgumentException) { error = e.message.orEmpty() } }) { Text("Add event") }
        OutlinedButton(onClick = { val w = MockTools.weather(); save(w, MockTools.events()); city = w.city; temperature = w.temperature.toString(); condition = w.condition; icon = w.icon.toString(); error = "" }) { Text("Refresh mock briefing") }
        OutlinedButton(enabled = session != null, onClick = { showText(session, "Today's briefing", dev.h82.evenrealities.bindings.mockBriefingText(dev.h82.evenrealities.bindings.MockWeather(weather.city, weather.condition, weather.temperature), events.map { dev.h82.evenrealities.bindings.MockCalendarEvent(it.title, it.time) })) }) { Text("Show briefing on glasses") }
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun SendTextPanel(session: EvenRealities?) {
    var title by remember { mutableStateOf("Even Companion") }; var body by remember { mutableStateOf("Hello from the companion app.") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Send text", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(title, { title = it }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(body, { body = it }, label = { Text("Body") }, modifier = Modifier.fillMaxWidth())
        Button(modifier = Modifier.testTag("action-tools-send-text-to-glasses"), enabled = session != null, onClick = { showText(session, title, body) }) { Text("Send text to glasses") }
    }
}

@Composable
internal fun WhitelistPanel(session: EvenRealities?) {
    val prefs = LocalContext.current.getSharedPreferences("mock_tools", Context.MODE_PRIVATE)
    fun read(): List<Pair<String, String>> = if (!prefs.contains("whitelist")) WhitelistDraft.defaults else try {
        JSONArray(prefs.getString("whitelist", "[]").orEmpty()).let { a ->
            (0 until a.length()).map { a.getJSONObject(it).let { item -> item.getString("id") to item.getString("name") } }
        }
    } catch (_: Exception) { WhitelistDraft.defaults }
    var apps by remember { mutableStateOf(read()) }
    var id by remember { mutableStateOf("") }; var name by remember { mutableStateOf("") }; var disabled by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun save(value: List<Pair<String, String>>) {
        apps = value
        prefs.edit().putString("whitelist", JSONArray().apply { value.forEach { put(JSONObject().put("id", it.first).put("name", it.second)) } }.toString()).apply()
    }
    fun upload(value: List<Pair<String, String>>) {
        if (session?.snapshot?.value?.links?.none { it.role == dev.h82.evenrealities.bindings.DeviceRole.G2_RIGHT && it.phase == dev.h82.evenrealities.bindings.LinkPhase.READY } != false) {
            message = "Saved on this phone. Connect glasses and send the list."; return
        }
        session.performAction("action.glassapps.g2-push-notification-settings", WhitelistDraft.request(value))
        message = "Upload requested. Watch for a session error if the transfer fails."
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Allowed apps", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(id, { id = it }, label = { Text("App ID") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(name, { name = it }, label = { Text("App name (optional)") }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(enabled = id.isNotBlank(), onClick = {
            try { val updated = WhitelistDraft.add(apps, id, name); if (updated != apps) { save(updated); upload(updated) }; id = ""; name = "" }
            catch (e: IllegalArgumentException) { message = e.message.orEmpty() }
        }) { Text("Add app") }
        apps.forEach { entry -> Row(Modifier.fillMaxWidth()) { Text("${entry.second} · ${entry.first}", Modifier.weight(1f)); TextButton(onClick = { val updated = apps.filterNot { it.first == entry.first }; save(updated); upload(updated) }) { Text("Remove") } } }
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-push-notification-settings"), enabled = session != null, onClick = { upload(apps) }) { Text("Send allowed apps to glasses") }
        TextButton(onClick = { save(WhitelistDraft.defaults); upload(WhitelistDraft.defaults) }) { Text("Reset to default apps") }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Disable glasses whitelist"); Switch(disabled, { disabled = it }) }
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-set-whitelist-disabled"), enabled = session != null, onClick = { session?.performAction("action.glassapps.g2-set-whitelist-disabled", JSONObject().put("disabled", disabled).toString()) }) { Text("Send whitelist state") }
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
    }
}
