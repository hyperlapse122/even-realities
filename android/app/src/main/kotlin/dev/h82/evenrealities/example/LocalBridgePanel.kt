package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun LocalBridgePanel(bridge: LocalBleBridge?) {
    val state = bridge?.state?.collectAsState()?.value
    var port by remember { mutableStateOf("8765") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("ADB BLE bridge", style = MaterialTheme.typography.titleLarge)
        Text("Explicitly share this app session on localhost for debugging. ADB port forwarding is required on your computer; traffic can contain personal data.")
        OutlinedTextField(port, { port = it }, label = { Text("Local port") }, enabled = state?.running != true, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Text(if (state?.running == true) "Running · 127.0.0.1:${state.port} · ${state.clients} clients" else "Stopped")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = bridge != null && state?.running != true, onClick = {
                val value = port.toIntOrNull()
                if (value == null || value !in 1..65535) error = "Enter a valid port." else { bridge?.start(value); error = null }
            }) { Text("Start bridge") }
            OutlinedButton(enabled = state?.running == true, onClick = { bridge?.stop() }) { Text("Stop bridge") }
        }
        (error ?: state?.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
