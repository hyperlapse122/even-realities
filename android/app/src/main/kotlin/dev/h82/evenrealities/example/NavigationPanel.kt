package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.NavigationSnapshot
import org.json.JSONObject

@Composable
internal fun NavigationPanel(session: EvenRealities?) = NavigationContent(session != null, session?.snapshot?.collectAsState()?.value?.navigation) { action, body ->
    session?.performAction("action.glassapps.$action", body.toString())
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NavigationContent(enabled: Boolean, navigation: NavigationSnapshot?, send: (String, JSONObject) -> Unit) {
    var destination by remember { mutableStateOf("") }
    var instruction by remember { mutableStateOf("Go straight, then turn right") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Navigation", style = MaterialTheme.typography.titleLarge)
        navigation?.let { value ->
            Text(if (value.arrived) "Arrived: ${value.destination}" else if (value.active) "Navigating: ${value.destination}" else "Navigation inactive")
            InfoRow("Instruction", value.instruction.ifBlank { NOT_REPORTED }, "navigation-instruction", live = true)
            InfoRow("Distance remaining", if (value.active) "${value.remainingMeters} m" else NOT_REPORTED, "navigation-distance")
            InfoRow("Transport code", value.method.toString(), "navigation-transport")
            InfoRow("Compass", value.compass?.toString() ?: NOT_REPORTED, "navigation-compass")
        }
        OutlinedTextField(destination, { destination = it }, label = { Text("Destination") }, modifier = Modifier.fillMaxWidth().testTag("navigation-destination"))
        OutlinedTextField(instruction, { instruction = it }, label = { Text("First instruction") }, modifier = Modifier.fillMaxWidth().testTag("apps-navigation-instruction-input"))
        Button({ send("g2-navigation-start", JSONObject().put("destination", destination).put("instruction", instruction.trim())) },
            Modifier.testTag("action-glassapps-g2-navigation-start"), enabled = enabled && destination.isNotBlank()) { Text("Start navigation") }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Recalculate" to "recalc", "Arrived" to "arrive", "Stop" to "stop").forEach { (label, action) ->
                TextButton({ send("g2-navigation-$action", JSONObject()) }, Modifier.testTag("action-glassapps-g2-navigation-$action"), enabled = enabled) { Text(label) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Code 0" to 0, "Walk" to 1, "Cycle" to 2).forEach { (label, method) ->
                TextButton({ send("g2-navigation-switch-transport", JSONObject().put("method", method)) },
                    Modifier.testTag("action-glassapps-g2-navigation-switch-transport-$method"), enabled = enabled) { Text(label) }
            }
        }
        Text("The route is a fixed demo, not live directions. Walk and cycle codes are unverified.", style = MaterialTheme.typography.bodySmall)
    }
}
