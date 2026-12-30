package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.DeviceSettings
import dev.h82.evenrealities.bindings.LinkPhase
import dev.h82.evenrealities.bindings.parseLanguageCode
import dev.h82.evenrealities.bindings.settingOptions
import org.json.JSONObject

private val formatFields = listOf(
    Triple("unit", "Unit system", "unitFormat"),
    Triple("distance", "Distance unit", "distanceUnit"),
    Triple("time", "Time format", "timeFormat"),
    Triple("date", "Date format", "dateFormat"),
    Triple("temperature", "Temperature", "temperatureUnit"),
)

private fun DeviceSettings.formats() = mapOf(
    "unit" to unitFormat, "distance" to distanceUnit, "time" to timeFormat,
    "date" to dateFormat, "temperature" to temperatureUnit,
)

@Composable
internal fun DeviceFormats(session: EvenRealities?) {
    val device = session?.deviceSettings?.collectAsState()?.value
    val link = session?.snapshot?.collectAsState()?.value?.links?.firstOrNull { it.role == DeviceRole.G2_RIGHT }
    key(session, link?.generation) {
        FormatEditor(
            ready = link?.phase == LinkPhase.READY,
            formats = device?.formats().orEmpty(),
            languageCode = device?.languageIndex,
            dashboardTimeout = device?.dashboardAutoClose,
            acknowledged = device?.lastAck?.let { it.ok && it.label == "G2_UNIVERSE_TX" } == true,
            send = { action, data -> session?.performAction(action, data.toString()) },
        )
    }
}

@Composable
private fun SettingChoice(name: String, label: String, code: ULong?, ready: Boolean, change: (ULong) -> Unit) {
    val choices = remember(name) { settingOptions(name) }
    val text = choices.firstOrNull { it.code == code }?.label ?: code?.let { "Firmware code $it" } ?: "Choose"
    var expanded by remember { mutableStateOf(false) }
    val tag = if (name == "dashboard") "settings-dashboard-autoclose" else "settings-$name"
    Box {
        OutlinedButton(
            enabled = ready, onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = "$label, $text" },
        ) {
            Text(label, Modifier.weight(1f))
            Text(text)
        }
        // A menu is a window of its own, so it does not inherit the screen's setting.
        @OptIn(ExperimentalComposeUiApi::class)
        DropdownMenu(expanded = expanded && ready, onDismissRequest = { expanded = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true }) {
            choices.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    modifier = Modifier.testTag("$tag-${option.code}"),
                    onClick = { change(option.code); expanded = false },
                )
            }
        }
    }
}

@Composable
internal fun FormatEditor(
    ready: Boolean,
    formats: Map<String, ULong?>,
    languageCode: ULong?,
    dashboardTimeout: ULong?,
    acknowledged: Boolean,
    send: (String, JSONObject) -> Unit,
) {
    var language by remember { mutableStateOf<ULong?>(null) }
    var dashboard by remember { mutableStateOf<ULong?>(null) }
    var manual by remember { mutableStateOf<String?>(null) }
    val draft = remember { mutableStateMapOf<String, ULong>() }
    LaunchedEffect(acknowledged, formats) {
        if (acknowledged) {
            for ((field, code) in formats) if (code != null && draft[field] == code) draft.remove(field)
        }
    }
    val values = formats + draft
    val complete = formatFields.all { (name) -> values[name] != null }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!ready) Text("Connect the right lens to change these settings.")
        Text("Glasses", style = MaterialTheme.typography.titleMedium)
        SettingChoice("language", "Language", language ?: languageCode, ready) { language = it }
        Button(
            enabled = ready && language != null, modifier = Modifier.testTag("action-settings-g2-apply-language"),
            onClick = {
                language?.let { send("action.glassapps.g2-set-language-index", JSONObject().put("index", it.toLong())) }
                language = null
            },
        ) { Text("Apply language") }
        HorizontalDivider()
        Text("Units and formats", style = MaterialTheme.typography.titleMedium)
        if (!complete) Text("Choose each format the glasses haven’t reported.")
        formatFields.forEach { (name, label) ->
            SettingChoice(name, label, values[name], ready) { draft[name] = it }
        }
        Button(
            enabled = ready && complete, modifier = Modifier.testTag("action-settings-g2-set-universe"),
            onClick = {
                val payload = JSONObject()
                for ((name, _, field) in formatFields) payload.put(field, checkNotNull(values[name]).toLong())
                send("action.settings.g2-set-universe", payload)
            },
        ) { Text("Apply formats") }
        HorizontalDivider()
        SettingChoice("dashboard", "Dashboard auto-off", dashboard ?: dashboardTimeout, ready) { dashboard = it }
        Button(
            enabled = ready && dashboard != null, modifier = Modifier.testTag("action-settings-g2-set-dashboard-auto-close"),
            onClick = {
                dashboard?.let { send("action.glassapps.g2-set-dashboard-auto-close", JSONObject().put("value", it.toLong())) }
                dashboard = null
            },
        ) { Text("Apply dashboard auto-off") }
        HorizontalDivider()
        val code = remember(manual) { manual?.let { parseLanguageCode(it) } }
        OutlinedTextField(
            value = manual ?: languageCode?.toString().orEmpty(), onValueChange = { manual = it },
            singleLine = true, enabled = ready,
            modifier = Modifier.fillMaxWidth().testTag("settings-language-input"),
            isError = !manual.isNullOrEmpty() && code == null,
            label = { Text("Firmware language code") },
            supportingText = { Text("Enter a whole number from 0 to 255.") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        OutlinedButton(
            enabled = ready && code != null, modifier = Modifier.testTag("action-settings-g2-set-language-index"),
            onClick = {
                code?.let { send("action.glassapps.g2-set-language-index", JSONObject().put("index", it.toLong())) }
                manual = null
            },
        ) { Text("Set language code") }
    }
}
