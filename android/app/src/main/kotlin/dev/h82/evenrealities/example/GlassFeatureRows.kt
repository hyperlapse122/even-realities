package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.bindings.ActionProgress
import dev.h82.evenrealities.bindings.ConversateSnapshot
import dev.h82.evenrealities.bindings.DashboardSnapshot
import dev.h82.evenrealities.bindings.GlassesHealthMetric
import dev.h82.evenrealities.bindings.GlassesHealthReport
import dev.h82.evenrealities.bindings.GlassesCaseReport
import dev.h82.evenrealities.bindings.GlassesQuicklistReport
import dev.h82.evenrealities.bindings.GlassesStatusSnapshot
import dev.h82.evenrealities.bindings.GoMoreKeySource
import dev.h82.evenrealities.bindings.GoMoreSetupPhase
import dev.h82.evenrealities.bindings.GoMoreSetupSnapshot
import dev.h82.evenrealities.bindings.HubImageReport
import dev.h82.evenrealities.bindings.HubLiveReport
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Shown for a value that the device has not reported. It is not zero. */
internal const val NOT_REPORTED = "-"

private val reportTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
internal fun reportTime(ms: Long?, zone: ZoneId = ZoneId.systemDefault()): String =
    ms?.let { reportTime.format(Instant.ofEpochMilli(it).atZone(zone)) } ?: NOT_REPORTED

private fun Any?.shown() = this?.toString()?.ifBlank { NOT_REPORTED } ?: NOT_REPORTED

/** Read as one item. The value sits under its label so that neither is cut at large text sizes. */
@Composable
internal fun InfoRow(label: String, value: String, tag: String? = null, live: Boolean = false) {
    Column(
        (if (tag == null) Modifier else Modifier.testTag(tag)).fillMaxWidth()
            .semantics(mergeDescendants = true) { if (live) liveRegion = LiveRegionMode.Polite },
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun FeatureHeading(text: String) =
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)

@Composable
private fun Rows(content: @Composable () -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }

@Composable
internal fun ConversationReport(conversation: ConversateSnapshot) = Rows {
    InfoRow("Status", when {
        conversation.paused -> "Paused"
        conversation.active -> "Active"
        else -> "Not active"
    }, "conversate-status", live = true)
    InfoRow("Transcript", "${conversation.turns.size} turns", "conversate-turn-count")
    conversation.turns.takeLast(6).forEach { Text(it) }
    if (conversation.tags.isNotEmpty()) InfoRow("Tags", conversation.tags.takeLast(5).joinToString(), "conversate-tags")
    conversation.summary?.let {
        InfoRow(if (conversation.summaryIsPreview) "Summary (sample)" else "Summary", it, "apps-conversate-summary")
    }
}

@Composable
internal fun GlassesDashboardReport(status: GlassesStatusSnapshot) = Rows {
    InfoRow("Glasses state", status.dashboardState.shown(), "dashboard-glasses-state")
    InfoRow("Last sync", reportTime(status.dashboardAtMs), "dashboard-last-sync")
    InfoRow("Menu response", status.menuResponse.shown(), "dashboard-menu-response")
    InfoRow("Background app / foreground app", "${status.backgroundAppId.shown()} / ${status.foregroundAppId.shown()}", "dashboard-sync-apps")
    InfoRow("Setup guide", status.onboarding.shown(), "dashboard-onboarding")
    status.onboardingError?.let { InfoRow("Setup guide error", it.toString(), "dashboard-onboarding-error") }
}

/** The glasses take the layout file in pieces of this size. */
private const val LAYOUT_FRAGMENT = 4094u

@Composable
internal fun DashboardLayoutReport(layout: DashboardSnapshot) = Rows {
    InfoRow("Upload", "${title(layout.phase)} · ${layout.progress}%", "dashboard-upload", live = true)
    InfoRow("File on glasses", when (layout.fileExists) { true -> "Present"; false -> "Absent"; null -> NOT_REPORTED }, "dashboard-file-exists")
    InfoRow("Last file", if (layout.fileSize == 0u) NOT_REPORTED
        else "${layout.fileSize} bytes · ${(layout.fileSize + LAYOUT_FRAGMENT - 1u) / LAYOUT_FRAGMENT} fragments", "dashboard-last-file")
    InfoRow("Layout hash", layout.hash.take(24).shown(), "dashboard-hash")
    InfoRow("Current order", layout.widgets.joinToString(" → ") { widgetName(it.toInt()) }.shown(), "dashboard-order")
    layout.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

private fun metricText(metric: GlassesHealthMetric) = listOfNotNull(metric.value,
    metric.average?.let { "average $it" }, metric.goal?.let { "goal $it" }).joinToString(" · ")

@Composable
internal fun GlassesHealthValues(health: GlassesHealthReport) = Rows {
    FeatureHeading("Health values from the glasses")
    InfoRow("Last update", reportTime(health.atMs), "glasses-health-time")
    (listOfNotNull(health.single) + health.multiple).forEach { InfoRow(it.label, metricText(it)) }
    health.highlight?.let { InfoRow("Highlight", it) }
    health.sleepGrade?.let { InfoRow("Sleep grade", it) }
    health.sleepSegments.forEachIndexed { index, segment -> InfoRow(segment.label, sleepDuration(segment.durationSec), "sleep-segment-$index") }
    health.ringRelay?.let { InfoRow("Ring values through the glasses", it, "glasses-ring-relay") }
}

internal fun sleepDuration(seconds: Long): String {
    val hours = seconds / 3600; val minutes = seconds % 3600 / 60; val rest = seconds % 60
    return listOfNotNull("$hours h".takeIf { hours > 0 }, "$minutes min".takeIf { minutes > 0 },
        "$rest s".takeIf { rest > 0 || seconds == 0L }).joinToString(" ")
}

/** The lid, charge and case codes are shown as sent, because their meaning is not documented. */
@Composable
internal fun GlassesCaseStatus(case: GlassesCaseReport?) = Rows {
    FeatureHeading("Glasses case")
    if (case == null) { Text("The glasses have not reported their case.", Modifier.testTag("glasses-case-empty")); return@Rows }
    InfoRow("Case battery", case.battery?.let { "$it%" } ?: NOT_REPORTED, "glasses-case-battery")
    InfoRow("Charge code", case.chargeStatus.shown(), "glasses-case-charge")
    InfoRow("Lid code", case.lidStatus.shown(), "glasses-case-lid")
    InfoRow("In-case code", case.inCaseStatus.shown(), "glasses-case-in-case")
    case.errorCode?.let { InfoRow("Case error", it.toString()) }
    InfoRow("Last update", reportTime(case.atMs), "glasses-case-time")
}

@Composable
internal fun FileServiceStatus(notificationState: String) {
    val state = runCatching { JSONObject(notificationState) }.getOrNull() ?: return
    fun value(from: JSONObject?, key: String) = from?.opt(key)?.takeUnless { it == JSONObject.NULL }
    val file = state.optJSONObject("fileService")
    Rows {
        FeatureHeading("File service and allowed apps")
        InfoRow("File transfer", value(file, "status")?.toString() ?: "Idle", "file-service-status")
        InfoRow("Recent file", value(file, "lastFileName")?.let { "$it (${value(file, "lastSize") ?: 0} bytes)" } ?: NOT_REPORTED, "file-service-file")
        value(file, "lastError")?.let { InfoRow("File error", it.toString()) }
        val crc = (value(state, "whitelistCrc") as? Number)?.toLong()
        InfoRow("Allowed apps checksum", crc?.let { "0x%x".format(Locale.ROOT, it) } ?: NOT_REPORTED, "whitelist-crc")
        InfoRow("Allowed apps check", value(state, "whitelistStatus").shown(), "whitelist-status")
        InfoRow("Allowed apps filter", if (state.optBoolean("whitelistDisabled")) "Off" else "On", "whitelist-filter")
        value(state, "settingsError")?.let { InfoRow("Settings error", it.toString()) }
    }
}

internal fun goMoreStateText(setup: GoMoreSetupSnapshot): String = when (setup.phase) {
    GoMoreSetupPhase.IDLE -> if (setup.keyPreview == null) "Connect a ring to start" else "Local key ready. Connect a ring to activate it"
    GoMoreSetupPhase.READING_SETTINGS -> "Reading the ring settings"
    GoMoreSetupPhase.CHECKING_STATUS -> "Checking the ring key"
    GoMoreSetupPhase.WAITING_FOR_KEY -> "The ring needs a key"
    GoMoreSetupPhase.APPLYING_KEY -> "Sending the key to the ring"
    GoMoreSetupPhase.READING_FIRMWARE -> "Reading the ring firmware version"
    GoMoreSetupPhase.READING_DAILY -> "Requesting daily data"
    GoMoreSetupPhase.COMPLETE -> "Daily data requested. Values appear when the ring sends them"
    GoMoreSetupPhase.FAILED -> "Ring setup failed${setup.error?.let { ": $it" }.orEmpty()}"
}

@Composable
internal fun GoMoreReport(setup: GoMoreSetupSnapshot) = Rows {
    FeatureHeading("GoMore on this ring")
    InfoRow("Setup and sync", goMoreStateText(setup), "gomore-state", live = true)
    InfoRow("Local activation", if (setup.keyActive) "Active" else "Not confirmed", "gomore-active")
    InfoRow("Key status from the ring", when (setup.keyStatus) { null -> "Not received"; 0u -> "Key set"; 1u -> "Key missing"; else -> "Code ${setup.keyStatus}" }, "gomore-key-report")
    InfoRow("Key source", when (setup.keySource) {
        GoMoreKeySource.LOCAL -> "This phone, without an account"
        GoMoreKeySource.MANUAL -> "Entered by you"
        GoMoreKeySource.RING -> "Already on the ring"
        null -> NOT_REPORTED
    }, "gomore-key-source")
    InfoRow("Key preview", setup.keyPreview.shown(), "gomore-key-preview")
    InfoRow("Health settings", setup.healthSettings ?: "Not read", "ring-health-settings")
    InfoRow("System settings", setup.systemSettings ?: "Not read", "ring-system-settings")
    setup.settingsError?.let { InfoRow("Settings error", it, "ring-settings-error") }
}

@Composable
internal fun HubReport(live: HubLiveReport, image: HubImageReport) = Rows {
    InfoRow("Image status", image.status.shown(), "hub-image-status", live = true)
    InfoRow("Image tiles", image.tiles.toString(), "hub-image-tiles")
    InfoRow("Last image reply", "field ${image.lastAckField.shown()} · code ${image.lastAckCode.shown()}", "hub-last-ack")
    InfoRow("Motion", if (live.motionEnabled) "On" else "Off", "hub-motion")
    InfoRow("Latest motion (x, y, z)", live.motion?.let { "%.3f, %.3f, %.3f".format(Locale.ROOT, it.x, it.y, it.z) } ?: NOT_REPORTED, "hub-motion-latest")
    InfoRow("Motion time", reportTime(live.motion?.atMs), "hub-motion-time")
    InfoRow("Glasses menu", live.menu?.let { "Open · ${it.title}" } ?: "Closed", "hub-menu")
    InfoRow("Menu items", live.menu?.items?.joinToString().shown(), "hub-menu-items")
    InfoRow("Last event", live.lastEvent.shown(), "hub-last-event")
}

/** The result of the last list request, next to the list, and what the glasses sent about it. */
@Composable
internal fun QuicklistReport(report: GlassesQuicklistReport, action: ActionProgress) = Rows {
    val request = action.takeIf { "quicklist" in it.actionId }?.let(::actionStatusText)
    InfoRow("Last request", request ?: "No list request yet", "quicklist-result", live = true)
    report.status?.let { InfoRow("From glasses", it, "quicklist-status") }
    report.lastEvent?.let { InfoRow("Recent event", it, "quicklist-event") }
    report.speech?.let { InfoRow("Heard by the glasses", it, "quicklist-speech") }
    report.result?.let { InfoRow("Result", it, "quicklist-glasses-result") }
    report.error?.let { InfoRow("Error", it, "quicklist-error") }
}

@Composable
internal fun ActivityReport(sports: List<String>) = Rows {
    InfoRow("Latest activity", sports.lastOrNull() ?: NOT_REPORTED, "health-latest-sport")
    if (sports.size > 1) InfoRow("Earlier activities", sports.dropLast(1).takeLast(5).asReversed().joinToString("\n"), "health-sports")
    InfoRow("Sleep nights from the ring", "Not reported. The ring sends sleep data without nightly totals.", "health-sleep-nights")
}

@Composable
internal fun SyntheticNights(nights: List<String>) {
    if (nights.isNotEmpty()) InfoRow("Synthetic sleep nights, not measured", nights.joinToString("\n"), "health-demo-nights")
}
