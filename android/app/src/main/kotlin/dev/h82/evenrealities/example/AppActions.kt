package dev.h82.evenrealities.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

internal data class AppAction(val id: String, val path: String, val constraint: String?) {
    val testTag: String get() = id.replace('.', '-')
}

/** Console actions that also belong to an app on the glasses. */
private val sharedConsoleActions = mapOf(
    "/apps/image-hub" to listOf("action.console.g2-even-hub-show", "action.console.g2-even-hub-close"),
    "/apps/health-device" to listOf("action.console.ring-time-sync", "action.console.ring-read-config", "action.console.ring-start-hrv"),
)

private val constraints = mapOf(
    "action.glassapps.g2-upload-dashboard-ext-layout" to "Needs glasses firmware 2.5.0.14 or later with DashboardExt.",
    "action.glassapps.g2-even-hub-show-bitmap" to "Choose an image with the system picker. Images larger than 1 megapixel are reduced.",
    "action.glassapps.g2-retry-ring-bind" to "The emulator uses modeled pairing. Glasses and rings need a Bluetooth bond and their MAC addresses.",
    "action.glassapps.g2-firmware-update-latest" to "The app does not include firmware. Choose a firmware bundle first. Installation on real glasses is not verified.",
    "action.glassapps.r1-firmware-update-latest" to "The app does not include firmware. Choose a firmware bundle first. Installation on a real ring is not verified.",
)

/** Every action that an app section shows, in section order. */
internal val appActions: List<AppAction> = destinations.filter { it.path.startsWith("/apps/") }.flatMap { section ->
    (section.actions + sharedConsoleActions[section.path].orEmpty()).map { AppAction(it, section.path, constraints[it]) }
}

@Composable
internal fun ActionConstraint(id: String) {
    val action = appActions.first { it.id == id }
    Text(requireNotNull(action.constraint), Modifier.testTag("constraint-${action.testTag}"), style = MaterialTheme.typography.bodySmall)
}
