package dev.h82.evenrealities.example

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.LinkPhase
import dev.h82.evenrealities.bindings.SessionSnapshot

private data class Shortcut(val id: String, val label: String, val path: String, val detail: String? = null)

private fun LazyListScope.section(title: String, links: List<Shortcut>, open: (String) -> Unit) {
    item(key = "heading-$title") {
        Text(title, Modifier.padding(top = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleMedium)
    }
    items(links, key = { it.id }) { link ->
        val gear = link.id.startsWith("tab-")
        ListItem(
            headlineContent = { Text(link.label) },
            supportingContent = link.detail?.let { detail -> { Text(detail) } },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .testTag(link.id)
                .semantics { if (gear) contentDescription = "${link.label} tab" }
                .clickable(role = Role.Button, onClickLabel = "Open ${link.label}") { open(link.path) },
        )
    }
}

internal fun LazyListScope.homeMenu(snapshot: SessionSnapshot?, open: (String) -> Unit) {
    val ready = snapshot?.links.orEmpty().filter { it.phase == LinkPhase.READY }.map { it.role }
    val glasses = DeviceRole.G2_RIGHT in ready
    val ring = DeviceRole.R1 in ready
    val status = when {
        glasses && ring -> "Glasses and ring ready"
        glasses -> "Glasses ready"
        ring -> "Ring ready"
        else -> "No device ready"
    }
    section("Devices", listOf(
        Shortcut("home-devices", "Manage connections", "/more/devices", status),
        Shortcut("home-status", "Device status", "/more/status", "Battery, firmware and links"),
        Shortcut("home-display", "Adjust brightness", "/more/settings/brightness"),
    ), open)
    section("Voice and notes", listOf(
        Shortcut("home-talk", "Ask Even", "/ai"),
        Shortcut("home-transcribe", "Transcribe speech", "/apps/transcribe"),
        Shortcut("home-conversate", "Summarize a conversation", "/apps/conversate"),
        Shortcut("home-note", "Write a note", "/apps/note"),
        Shortcut("home-translate", "Translate", "/apps/translate"),
    ), open)
    section("Send to your lenses", listOf(
        Shortcut("home-image-hub", "Image", "/apps/image-hub"),
        Shortcut("home-notify", "Notification", "/more/tools/notifications"),
        Shortcut("home-send", "Text", "/more/tools/send-text"),
    ), open)
}

internal fun LazyListScope.destinationMenu(path: String, open: (String) -> Unit) {
    fun pages(heading: String, vararg tasks: Pair<String, String>) {
        section(heading, tasks.map { (slug, name) ->
            val tag = when (path) {
                "/more/tools" -> "tools-$slug-card-toggle"
                "/more/settings" -> "settings-$slug-toggle"
                "/more" -> "tab-$slug"
                else -> "apps-section-tab-$slug"
            }
            Shortcut(tag, name, "$path/$slug")
        }, open)
    }
    when (path) {
        "/apps" -> {
            pages("Voice and text", "translate" to "Translate", "note" to "Note", "quicklist" to "Quicklist",
                "teleprompt" to "Teleprompt", "transcribe" to "Transcribe", "conversate" to "Conversate")
            pages("Lens apps", "navigation" to "Navigation", "terminal" to "Terminal", "dashboard" to "Dashboard and menu",
                "image-hub" to "Image and EvenHub", "health-device" to "Health and device", "firmware" to "Firmware")
        }
        "/more" -> {
            pages("Your gear", "devices" to "Devices", "status" to "Status", "settings" to "Settings", "tools" to "Tools")
            pages("Support", "console" to "Console", "info" to "Info", "diagnostics" to "Diagnostics")
        }
        "/more/settings" -> {
            pages("Display", "brightness" to "Brightness", "display" to "Position and pages", "head" to "Head gestures")
            pages("Preferences", "wear" to "Wear detection and silent mode", "button" to "Button shortcuts",
                "units" to "Language and units", "advanced" to "Advanced settings")
        }
        "/more/tools" -> {
            pages("Notifications", "notifications" to "Send a notification", "recent-notifications" to "Recent notifications",
                "notification-settings" to "Delivery preferences", "whitelist" to "Allowed apps")
            pages("Lens display", "send-text" to "Send text", "storage" to "Transfer status")
            pages("Offline demos", "translate" to "Translation", "notes" to "Notes", "quicklist" to "Quick list", "briefing" to "Weather and calendar")
            pages("Maintenance", "pairing" to "Pairing and reset", "bridge" to "Developer bridge")
        }
    }
}
