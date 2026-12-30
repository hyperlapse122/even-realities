package dev.h82.evenrealities.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EmulatorCapabilities
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.BondState
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.DeviceSettings
import dev.h82.evenrealities.bindings.HealthHistory
import dev.h82.evenrealities.bindings.LinkPhase
import dev.h82.evenrealities.bindings.LinkSnapshot
import dev.h82.evenrealities.bindings.OfflinePairingPhase
import dev.h82.evenrealities.bindings.SessionSnapshot
import org.json.JSONObject

private fun known(value: Boolean?) = when (value) { true -> "on"; false -> "off"; null -> "unknown" }
private fun supported(value: Boolean) = if (value) "yes" else "no"

internal fun SessionSnapshot.ready(role: DeviceRole) = links.any { it.role == role && it.phase == LinkPhase.READY }

internal fun DeviceSettings.summary(): String {
    val base = "Brightness: ${brightness ?: "unknown"} · Silent mode: ${known(silentMode)} · Wear detection: ${known(wearDetection)}"
    return if (pending) "$base · waiting for the glasses" else base
}

private fun done(value: Boolean, yes: String) = if (value) yes else "not yet"

/** Each step of the glasses handshake, so a link that is stuck shows where. */
internal fun SessionSnapshot.glassesSteps(): String? = links.firstOrNull { it.role == DeviceRole.G2_RIGHT }?.takeIf { it.phase != LinkPhase.IDLE }?.let {
    val pipe = it.phase == LinkPhase.SYNCING_TIME || it.phase == LinkPhase.READY
    "Authentication: ${done(it.authenticated, "done")} · Command channel: ${done(pipe, "open")} · Time: ${done(it.timeSynced, "synced")}"
}

internal fun SessionSnapshot.ringSteps(): String? = links.firstOrNull { it.role == DeviceRole.R1 }?.takeIf { it.phase != LinkPhase.IDLE }?.let {
    val bond = when (it.bondState) {
        BondState.BONDED -> "bonded"; BondState.PENDING -> "in progress"; BondState.FAILED -> "failed"
        BondState.SKIPPED -> "not used"; BondState.UNBONDED -> "none"
    }
    "Pairing: ${done(it.authenticated, "done")} · Time: ${done(it.timeSynced, "synced")} · System bond: $bond${it.bondDetail?.let { d -> " ($d)" }.orEmpty()}"
}

/** The time of the newest stored ring frame. Its bytes stay out of the status page. */
internal fun lastSampleText(history: HealthHistory?): String {
    val frame = history?.recentFrames?.firstOrNull() ?: return "Last health sample: none"
    return "Last health sample: ${frame.substringBefore(" [m").substringBeforeLast(' ')}"
}

/** A finished pairing says nothing about links that dropped afterwards. */
internal fun SessionSnapshot.pairingText(): String {
    val g2 = ready(DeviceRole.G2_RIGHT)
    val r1 = ready(DeviceRole.R1)
    if (offlinePairing.phase != OfflinePairingPhase.COMPLETE || (g2 && r1)) return offlinePairing.status
    return "Paired. G2 ${if (g2) "ready" else "disconnected"}, R1 ${if (r1) "ready" else "disconnected"}."
}

internal fun connectLabel(link: LinkSnapshot?, deviceId: String) =
    if (link?.phase == LinkPhase.FAILED && link.deviceId == deviceId) "Reconnect" else "Connect"

internal fun vitalsText(connected: Boolean, vitals: String?) = when {
    !connected -> "Ring disconnected. Previous health data is unavailable."
    vitals.isNullOrBlank() -> "Waiting for ring data."
    else -> vitals
}

/** A permission denied twice can only be granted there. */
internal fun openAppSettings(context: Context) = context.startActivity(
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
)

@Composable
internal fun EmulatorStatus(capabilities: EmulatorCapabilities) {
    Column {
        Text("Backend: ${capabilities.backend}", Modifier.testTag("backend-value"), style = MaterialTheme.typography.bodySmall)
        Text("Runs device firmware: ${supported(capabilities.executesFirmware)}", Modifier.testTag("executes-firmware-value"), style = MaterialTheme.typography.bodySmall)
        Text("Bond control: ${supported(capabilities.bondControl)} · MAC addresses: ${supported(capabilities.macAddress)}",
            Modifier.testTag("capabilities-value"), style = MaterialTheme.typography.bodySmall)
        Text("G2 left microphone: ${supported(capabilities.g2LeftMic)} · G2 firmware update: ${supported(capabilities.g2Ota)} · R1 firmware update: ${supported(capabilities.r1Dfu)}",
            Modifier.testTag("device-capabilities-value"), style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeviceReadings(session: EvenRealities, health: GoMoreController?) {
    val snapshot by session.snapshot.collectAsState()
    val settings by session.deviceSettings.collectAsState()
    val capture = health?.state?.collectAsState()?.value
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Glasses", style = MaterialTheme.typography.titleMedium)
        snapshot.glassesSteps()?.let { Text(it, Modifier.testTag("state-g2-steps"), style = MaterialTheme.typography.bodySmall) }
        if (snapshot.ready(DeviceRole.G2_RIGHT)) {
            Text("Battery: ${settings.battery?.let { "$it%" } ?: "unknown"}", Modifier.testTag("status-battery"))
            Text(settings.summary(), Modifier.testTag("state-g2-settings"))
            Text("Firmware: left ${settings.firmwareLeft ?: "unknown"}, right ${settings.firmwareRight ?: "unknown"}", Modifier.testTag("state-g2-firmware"))
            fun switch(action: String) = session.performAction(action, JSONObject().put("enabled", !settings.shown(action)).toString())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ session.performAction("action.settings.g2-set-brightness", """{"level":80}""") }, Modifier.testTag("g2-brightness")) { Text("Brightness 80") }
                OutlinedButton({ switch("action.settings.g2-set-silent-mode") }, Modifier.testTag("g2-silent")) { Text("Switch silent mode") }
                OutlinedButton({ switch("action.settings.g2-set-wear-detection") }, Modifier.testTag("g2-wear")) { Text("Switch wear detection") }
            }
        } else Text("Connect the right lens to see battery, settings and firmware.", Modifier.testTag("state-g2-settings"))
        Spacer(Modifier.height(4.dp))
        Text("Ring", style = MaterialTheme.typography.titleMedium)
        snapshot.ringSteps()?.let { Text(it, Modifier.testTag("state-r1-steps"), style = MaterialTheme.typography.bodySmall) }
        Text(vitalsText(snapshot.ready(DeviceRole.R1), capture?.history?.vitals), Modifier.testTag("state-r1-vitals"))
        if (snapshot.ready(DeviceRole.R1)) {
            Text(lastSampleText(capture?.history), Modifier.testTag("state-r1-last-health"), style = MaterialTheme.typography.bodySmall)
            OutlinedButton({ session.performAction("action.console.ring-time-sync") }, Modifier.testTag("r1-time-sync")) { Text("Sync ring time") }
        }
    }
}
