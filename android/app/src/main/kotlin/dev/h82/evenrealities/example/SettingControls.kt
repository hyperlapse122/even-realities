package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.ActionPhase
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.DeviceSettings
import org.json.JSONObject

/** The shortcut codes the firmware accepts, in its order. */
internal val shortcutApps = listOf("None", "Even AI", "Menu", "Quick note", "Quicklist", "Notifications", "Conversation",
    "Translate", "Teleprompter", "Navigation", "Terminal", "Note", "EvenHub")
private val hands = listOf("Left hand", "Right hand")

private data class SwitchSetting(val title: String, val detail: String, val reported: (DeviceSettings) -> Boolean?, val unreported: Boolean = false)

private val switchSettings = mapOf(
    "action.settings.g2-set-auto-brightness" to SwitchSetting("Auto brightness", "Adjust to ambient light", { it.autoBrightness }),
    "action.settings.g2-set-silent-mode" to SwitchSetting("Silent mode", "Turns off notifications and vibration", { it.silentMode }),
    // The firmware ships with wear detection on, so the first press has to turn it off.
    "action.settings.g2-set-wear-detection" to SwitchSetting("Wear detection", "Turns off the display when you take the glasses off", { it.wearDetection }, unreported = true),
    "action.settings.g2-set-head-up" to SwitchSetting("Head-up display", "Shows when you look up", { it.headUpSwitch }),
    "action.settings.g2-set-head-up-calibration" to SwitchSetting("Head-up calibration mode", "Uses the current pose as the reference angle", { it.headUpCalibrationSwitch }),
)

/** Null when the glasses have not reported this switch. */
internal fun DeviceSettings.reported(action: String): Boolean? = switchSettings[action]?.reported?.invoke(this)
/** What the switch shows before anyone presses it. */
internal fun DeviceSettings.shown(action: String): Boolean = reported(action) ?: (switchSettings[action]?.unreported == true)

internal fun chargingText(status: ULong?) = when (status) {
    null -> "Charging: unknown"
    0uL -> "Charging: no"
    else -> "Charging: yes"
}

internal fun DeviceSettings.acknowledgementText(): String = lastAck.let { ack ->
    when {
        pending -> "Settings: waiting for the glasses"
        ack == null -> "Settings: nothing confirmed yet"
        ack.ok -> "Settings: ${ack.label} saved"
        else -> "Settings: ${ack.label} failed (${ack.error ?: "code ${ack.receiveFlag ?: "unknown"}"})"
    }
}

private fun tag(action: String) = action.replace('.', '-')
private fun onOff(value: Boolean?) = when (value) { true -> "on"; false -> "off"; null -> "unknown" }

@Composable
internal fun SettingAcknowledgement(session: EvenRealities) {
    val settings by session.deviceSettings.collectAsState()
    Text(settings.acknowledgementText(), Modifier.testTag("settings-last-ack").semantics { liveRegion = LiveRegionMode.Polite },
        color = if (settings.lastAck?.ok == false && !settings.pending) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SettingsReadings(session: EvenRealities) {
    val settings by session.deviceSettings.collectAsState()
    val ready = session.snapshot.collectAsState().value.ready(DeviceRole.G2_RIGHT)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!ready) Text("Connect the right lens to change settings.", Modifier.testTag("settings-ready-state"))
        else {
            Text("Battery: ${settings.battery?.let { "$it%" } ?: "unknown"}", Modifier.testTag("settings-battery"))
            Text(chargingText(settings.chargingStatus), Modifier.testTag("settings-charging"))
            Text("Firmware: left ${settings.firmwareLeft ?: "unknown"}, right ${settings.firmwareRight ?: "unknown"}", Modifier.testTag("settings-firmware"))
        }
    }
}

/** Draws the control for [action], or returns false when it is not one of these settings. */
@Composable
internal fun SettingControl(action: String, session: EvenRealities?): Boolean {
    if (action !in switchSettings && action !in setOf("action.settings.g2-set-shortcut-glasses",
            "action.settings.g2-set-shortcut-ring", "action.settings.g2-set-dominant-hand")) return false
    val settings = session?.deviceSettings?.collectAsState()?.value
    val ready = session?.snapshot?.collectAsState()?.value?.ready(DeviceRole.G2_RIGHT) == true
    fun send(vararg values: Pair<String, Any>) {
        session?.performAction(action, JSONObject().apply { values.forEach { put(it.first, it.second) } }.toString())
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (action) {
            "action.settings.g2-set-shortcut-glasses" -> Choices("Right lens button", shortcutApps, settings?.shortcutGlassesApp, ready, action, 1, "settings-shortcut-glasses-") { send("application" to it) }
            "action.settings.g2-set-shortcut-ring" -> {
                val app = settings?.shortcutRingApp
                val displayOff = settings?.shortcutRingDisplayOff ?: false
                Choices("Ring button", shortcutApps, app, ready, action, 1, "settings-shortcut-ring-") { send("application" to it) }
                SettingSwitch("Turn off display when running shortcut", if (app == null) "Select a ring shortcut app first" else null,
                    displayOff, ready && app != null, "settings-shortcut-ring-display-off", session, action) {
                    if (app != null) send("application" to app.toLong(), "displayOffEnable" to it)
                }
            }
            "action.settings.g2-set-dominant-hand" -> Choices("Dominant hand", hands, settings?.dominantHand, ready, action, 1, "settings-dominant-hand-") { send("hand" to it) }
            else -> {
                val setting = switchSettings.getValue(action)
                SettingSwitch(setting.title, setting.detail, settings?.shown(action) ?: setting.unreported, ready, tag(action), session, action) { send("enabled" to it) }
                Text("On the glasses: ${onOff(settings?.reported(action))}", Modifier.testTag("reported-" + tag(action)), style = MaterialTheme.typography.bodySmall)
                if (action == "action.settings.g2-set-head-up")
                    Amount("Head-up angle", 60, settings?.headUpAngle, 30, ready, "settings-headup-angle") { send("angle" to it) }
                if (action == "action.settings.g2-set-head-up-calibration")
                    Amount("Calibration value", 255, settings?.headUpCalibration, 0, ready, "settings-headup-calibration") { send("calibration" to it) }
            }
        }
    }
    return true
}

/** One press sends the opposite of what is shown. The glasses' answer decides what stays. */
@Composable
internal fun SettingSwitch(title: String, detail: String?, value: Boolean, enabled: Boolean, tag: String, session: EvenRealities?, action: String, send: (Boolean) -> Unit) {
    var asked by remember(session, tag) { mutableStateOf<Boolean?>(null) }
    val progress = session?.snapshot?.collectAsState()?.value?.action
    LaunchedEffect(value) { asked = null }
    LaunchedEffect(progress) {
        if (progress?.actionId == action && progress.phase in setOf(ActionPhase.CONFIRMED, ActionPhase.FAILED)) asked = null
    }
    val checked = asked ?: value
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
            .toggleable(checked, enabled = enabled, role = Role.Switch) { asked = it; send(it) },
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(title: String, options: List<String>, reported: ULong?, enabled: Boolean, action: String, actionCode: Int, prefix: String, send: (Int) -> Unit) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    if (reported == null) Text("Not reported by the glasses yet.", style = MaterialTheme.typography.bodySmall)
    else if (reported >= options.size.toULong()) Text("Current firmware code: $reported", style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { code, label ->
            FilterChip(selected = reported == code.toULong(), enabled = enabled, onClick = { send(code) }, label = { Text(label) },
                modifier = Modifier.testTag(if (code == actionCode) tag(action) else prefix + code))
        }
    }
}

@Composable
private fun Amount(title: String, max: Int, reported: ULong?, unreported: Int, enabled: Boolean, tag: String, send: (Int) -> Unit) {
    var draft by remember(reported) { mutableFloatStateOf((reported?.toFloat() ?: unreported.toFloat()).coerceIn(0f, max.toFloat())) }
    Text("$title: ${draft.toInt()} (0 to $max, on the glasses: ${reported ?: "unknown"})", Modifier.testTag("$tag-value"))
    Slider(draft, { draft = it }, valueRange = 0f..max.toFloat(), enabled = enabled, modifier = Modifier.testTag("$tag-input"))
    OutlinedButton({ send(draft.toInt()) }, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("$tag-apply")) { Text("Set ${title.lowercase()}") }
}
