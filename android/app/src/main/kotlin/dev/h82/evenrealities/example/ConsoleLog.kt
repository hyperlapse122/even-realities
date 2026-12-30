package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.SafeSessionDiagnostic
import dev.h82.evenrealities.SessionLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** RX covers everything received; TX covers the labelled session writes; SYS is anything without a direction. */
internal enum class LogDirection { TX, RX, SYS }

/** One log line. It never holds payload bytes, so search cannot reveal them either. */
internal data class ConsoleLine(val direction: LogDirection, val summary: String)

private const val CONSOLE_LINES = 120

internal fun consoleLines(logs: List<SessionLog>, diagnostics: List<SafeSessionDiagnostic>): List<ConsoleLine> {
    val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
    return diagnostics.asReversed().map {
        val direction = when { it.label.endsWith("_TX") -> LogDirection.TX; it.label.endsWith("_RX") -> LogDirection.RX; else -> LogDirection.SYS }
        ConsoleLine(direction, "${it.label} · ${it.role.name} · ${it.byteCount} bytes · ${it.hex}")
    } + logs.asReversed().map {
        ConsoleLine(LogDirection.RX, "${it.role.name} · ${it.characteristic.takeLast(4)}${it.service?.let { s -> " · service $s" }.orEmpty()} · ${it.byteCount} bytes · ${clock.format(Date(it.receivedAtMs))}")
    }
}

internal fun List<ConsoleLine>.matching(query: String, direction: LogDirection?): List<ConsoleLine> {
    val wanted = query.trim()
    return asSequence().filter { direction == null || it.direction == direction }
        .filter { it.summary.contains(wanted, ignoreCase = true) }.take(CONSOLE_LINES).toList()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConsoleLog(logs: List<SessionLog>, diagnostics: List<SafeSessionDiagnostic>) {
    var query by remember { mutableStateOf("") }
    var direction by remember { mutableStateOf<LogDirection?>(null) }
    val all = remember(logs, diagnostics) { consoleLines(logs, diagnostics) }
    val shown = remember(all, query, direction) { all.matching(query, direction) }
    Text("Recent protocol events", style = MaterialTheme.typography.titleMedium)
    Text("Payload contents are not recorded.", style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(query, { query = it }, label = { Text("Search events") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("console-log-query"))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (listOf(null) + LogDirection.entries).forEach { choice ->
            FilterChip(direction == choice, { direction = choice }, label = { Text(choice?.name ?: "All") },
                modifier = Modifier.testTag("console-log-direction-${choice?.name ?: "ALL"}"))
        }
    }
    when {
        all.isEmpty() -> Text("No events recorded.")
        shown.isEmpty() -> Text("No events match this search.", Modifier.testTag("console-log-no-match"))
    }
    shown.forEach { Text("${it.direction} · ${it.summary}", Modifier.testTag("console-log-line"), style = MaterialTheme.typography.bodySmall) }
}
