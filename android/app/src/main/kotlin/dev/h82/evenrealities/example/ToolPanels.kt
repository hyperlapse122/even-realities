package dev.h82.evenrealities.example

import androidx.compose.ui.platform.testTag

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import org.json.JSONObject

private fun showText(session: EvenRealities?, title: String, body: String) {
    val page = MockTools.clippedPage(title, body)
    session?.performAction("action.tools.send-text-to-glasses", JSONObject().put("title", page.first).put("body", page.second).toString())
}

@Composable
internal fun MockTranslationPanel(session: EvenRealities?, store: LocalDocumentStore) {
    val document by store.state.collectAsState()
    val saved = document.tools.translation
    var text by remember { mutableStateOf("How is the weather today?") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Translation demo", style = MaterialTheme.typography.titleLarge)
        Text("Local mock translations do not use an AI service.")
        OutlinedTextField(text, { text = it }, label = { Text("Text to translate") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("English" to "en", "日本語" to "ja", "한국어" to "ko").forEach { (label, code) ->
                OutlinedButton(modifier = Modifier.testTag(if (code == "en") "action-tools-mock-translate" else "action-tools-mock-translate-$code"), onClick = { store.updateTools { it.copy(translation = Translation(code, dev.h82.evenrealities.bindings.mockTranslate(text, code))) } }) { Text(label) }
            }
        }
        LocalDocumentError(document, store.canWrite)
        if (saved != null) {
            Text("${saved.target.uppercase()}: ${saved.output}", Modifier.testTag("tools-translation-result"))
            OutlinedButton(enabled = session != null, modifier = Modifier.testTag("tools-translation-show-glasses"), onClick = { showText(session, "Translate (${saved.target})", saved.output) }) { Text("Show on glasses") }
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
        Button(modifier = Modifier.testTag("action-tools-mock-add-note"), enabled = body.isNotBlank(), onClick = { if (store.addNote(title, body) != null) body = "" }) { Text("Save note") }
        LocalDocumentError(state, store.canWrite)
        state.notes.forEach { note ->
            ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                Text(note.title, style = MaterialTheme.typography.titleMedium); Text(note.body)
                Row { TextButton(modifier = Modifier.testTag("action-tools-mock-show-note"), enabled = session != null, onClick = { showText(session, "Notes · ${note.title}", note.body) }) { Text("Show on glasses") }; TextButton(modifier = Modifier.testTag("action-tools-mock-delete-note"), onClick = { store.deleteNote(note.id) }) { Text("Delete") } }
            } }
        }
    }
}

@Composable
internal fun MockBriefingPanel(session: EvenRealities?, store: LocalDocumentStore) {
    val document by store.state.collectAsState()
    val weather = document.tools.weather
    val events = document.tools.events
    var city by remember { mutableStateOf(weather.city) }; var temperature by remember { mutableStateOf(weather.temperature.toString()) }; var condition by remember { mutableStateOf(weather.condition) }; var icon by remember { mutableStateOf(weather.icon.toString()) }
    var title by remember { mutableStateOf("") }; var time by remember { mutableStateOf("") }; var location by remember { mutableStateOf("") }; var error by remember { mutableStateOf("") }
    fun save(w: MockWeather, e: List<MockEvent>) {
        store.updateTools { it.copy(weather = w, events = e) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Weather and calendar demo", style = MaterialTheme.typography.titleLarge)
        Text("${weather.city} · ${weather.condition} · ${weather.temperature}°C")
        listOf(Triple("City", city, { s: String -> city = s }), Triple("Temperature °C", temperature, { s: String -> temperature = s }), Triple("Condition", condition, { s: String -> condition = s }), Triple("Weather icon code", icon, { s: String -> icon = s })).forEach { (label, value, update) -> OutlinedTextField(value, update, label = { Text(label) }, modifier = Modifier.fillMaxWidth()) }
        OutlinedButton(onClick = { try { save(MockTools.weather(city, temperature, condition, icon), events); error = "" } catch (e: IllegalArgumentException) { error = e.message.orEmpty() } }) { Text("Save weather") }
        events.forEachIndexed { index, event -> Row(Modifier.fillMaxWidth()) { Text("${event.time} · ${event.title} · ${event.location}", Modifier.weight(1f)); TextButton(onClick = { save(weather, events.filterIndexed { i, _ -> i != index }) }) { Text("Remove") } } }
        listOf(Triple("Event title", title, { s: String -> title = s }), Triple("Event time", time, { s: String -> time = s }), Triple("Event location", location, { s: String -> location = s })).forEach { (label, value, update) -> OutlinedTextField(value, update, label = { Text(label) }, modifier = Modifier.fillMaxWidth()) }
        Button(onClick = { try { save(weather, events + MockTools.event(title, time, location)); title = ""; time = ""; location = ""; error = "" } catch (e: IllegalArgumentException) { error = e.message.orEmpty() } }) { Text("Add event") }
        OutlinedButton(modifier = Modifier.testTag("action-tools-mock-refresh-briefing"), onClick = { val w = MockTools.weather(); save(w, MockTools.events()); city = w.city; temperature = w.temperature.toString(); condition = w.condition; icon = w.icon.toString(); error = "" }) { Text("Refresh mock briefing") }
        OutlinedButton(modifier = Modifier.testTag("action-tools-mock-show-briefing"), enabled = session != null, onClick = { showText(session, "Today's briefing", dev.h82.evenrealities.bindings.mockBriefingText(dev.h82.evenrealities.bindings.MockWeather(weather.city, weather.condition, weather.temperature), events.map { dev.h82.evenrealities.bindings.MockCalendarEvent(it.title, it.time) })) }) { Text("Show briefing on glasses") }
        LocalDocumentError(document, store.canWrite)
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
internal fun WhitelistPanel(session: EvenRealities?, store: LocalDocumentStore) {
    val document by store.state.collectAsState()
    val apps = document.tools.whitelist
    val disabled = document.tools.whitelistDisabled
    val sdkState = session?.notificationState?.collectAsState()?.value?.let(::JSONObject)
    val ready = session?.snapshot?.collectAsState()?.value?.ready(dev.h82.evenrealities.bindings.DeviceRole.G2_RIGHT) == true
    var id by remember { mutableStateOf("") }; var name by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    fun save(value: List<Pair<String, String>>) { store.updateTools { it.copy(whitelist = value) } }
    fun upload(value: List<Pair<String, String>>) {
        if (session == null || !ready) { message = "Saved on this phone. Connect glasses and send the list."; return }
        session.performAction("action.glassapps.g2-push-notification-settings", WhitelistDraft.request(value, disabled))
        message = "Upload requested. Watch for a session error if the transfer fails."
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Allowed apps", style = MaterialTheme.typography.titleLarge)
        if (sdkState != null) {
            Text(WhitelistDraft.transferText(sdkState), Modifier.testTag("tools-file-status"), style = MaterialTheme.typography.bodySmall)
            Text(WhitelistDraft.crcText(sdkState), Modifier.testTag("tools-whitelist-crc"), style = MaterialTheme.typography.bodySmall)
            Text(WhitelistDraft.checkText(sdkState), Modifier.testTag("tools-whitelist-status"), style = MaterialTheme.typography.bodySmall)
        }
        LocalDocumentError(document, store.canWrite)
        OutlinedTextField(id, { id = it }, label = { Text("App ID") }, modifier = Modifier.fillMaxWidth().testTag("tools-whitelist-id-input"))
        OutlinedTextField(name, { name = it }, label = { Text("App name (optional)") }, modifier = Modifier.fillMaxWidth().testTag("tools-whitelist-name-input"))
        OutlinedButton(enabled = id.isNotBlank(), modifier = Modifier.testTag("tools-whitelist-add"), onClick = {
            try { val updated = WhitelistDraft.add(apps, id, name); if (updated != apps) { save(updated); upload(updated) }; id = ""; name = "" }
            catch (e: IllegalArgumentException) { message = e.message.orEmpty() }
        }) { Text("Add app") }
        Column(Modifier.testTag("action-tools-g2-whitelist-apps")) {
            apps.forEach { entry -> Row(Modifier.fillMaxWidth()) { Text("${entry.second} · ${entry.first}", Modifier.weight(1f)); TextButton(modifier = Modifier.testTag("tools-whitelist-remove-${entry.first}"), onClick = { val updated = apps.filterNot { it.first == entry.first }; save(updated); upload(updated) }) { Text("Remove") } } }
        }
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-push-notification-settings"), enabled = session != null, onClick = { upload(apps) }) { Text("Send allowed apps to glasses") }
        // Unchanged settings make the SDK compare the lists and upload only when the glasses need it.
        OutlinedButton(modifier = Modifier.testTag("tools-request-whitelist-info"), enabled = ready, onClick = {
            session?.performAction("action.tools.update-notification-prefs", document.tools.prefs.json(session.isEmulator).toString())
        }) { Text("Check the list on the glasses") }
        TextButton(modifier = Modifier.testTag("action-tools-g2-reset-whitelist-apps"), onClick = { save(WhitelistDraft.defaults); upload(WhitelistDraft.defaults) }) { Text("Reset to default apps") }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Disable glasses whitelist"); Switch(disabled, { on -> store.updateTools { it.copy(whitelistDisabled = on) } }, Modifier.testTag("whitelist-disabled")) }
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-set-whitelist-disabled"), enabled = session != null, onClick = { session?.performAction("action.glassapps.g2-set-whitelist-disabled", JSONObject().put("disabled", disabled).toString()) }) { Text("Send whitelist state") }
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
    }
}
