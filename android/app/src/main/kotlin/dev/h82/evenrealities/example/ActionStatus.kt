package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.bindings.ActionPhase
import dev.h82.evenrealities.bindings.ActionProgress

/** The device's answer to the last request, or null when nothing was requested. */
internal fun actionStatusText(action: ActionProgress): String? {
    val name = title(action.actionId.substringAfterLast('.').removePrefix("g2-").removePrefix("ring-"))
    return when (action.phase) {
        ActionPhase.IDLE -> null
        ActionPhase.PENDING -> "$name: waiting for the device"
        ActionPhase.SENT -> "$name: sent to the device"
        ActionPhase.CONFIRMED -> "$name: confirmed by the device"
        ActionPhase.LOCAL -> "$name: changed on this phone"
        ActionPhase.FAILED -> "$name: failed. ${action.error.orEmpty()}".trimEnd()
    }
}

/** Stays visible on every screen, because the control that sent a request can be far from its result. */
@Composable
internal fun ActionStatus(action: ActionProgress, modifier: Modifier = Modifier) {
    val text = actionStatusText(action) ?: return
    val failed = action.phase == ActionPhase.FAILED
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = if (failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("action-status")
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
