package dev.h82.evenrealities.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.testing.EmulatorControl
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.EmulatorGattTransport
import dev.h82.evenrealities.bindings.LinkPhase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Debug-only device harness for the separately packaged Android test controller. */
class TestControlActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                var url by remember { mutableStateOf("http://10.0.2.2:") }
                var token by remember { mutableStateOf("") }
                var outcome by remember { mutableStateOf("") }
                var bridgeUrl by remember { mutableStateOf("ws://10.0.2.2:") }
                var bridgeToken by remember { mutableStateOf("") }
                var appBridgePort by remember { mutableStateOf("8765") }
                var checking by remember { mutableStateOf(false) }
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Emulator test control", style = MaterialTheme.typography.headlineSmall)
                    OutlinedTextField(url, { url = it }, label = { Text("Control URL") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(token, { token = it }, label = { Text("Control token") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(bridgeUrl, { bridgeUrl = it }, label = { Text("Bridge URL") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(bridgeToken, { bridgeToken = it }, label = { Text("Bridge token") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    Button(enabled = token.isNotBlank() && bridgeToken.isNotBlank() && !checking, onClick = {
                        scope.launch {
                            checking = true; outcome = "Checking shared firmware session"
                            outcome = try {
                                withContext(Dispatchers.IO) {
                                    val controller = EmulatorControl(url, token)
                                    val info = JSONObject(controller.command("status"))
                                    check(info.getString("backend") == "renode" && info.getBoolean("executes_firmware")) { "Unexpected backend" }
                                    val before = JSONObject(controller.command("snapshot")).getLong("time_ms")
                                    val advance = JSONObject(controller.command("advance", JSONObject().put("ms", 100)))
                                    val after = JSONObject(controller.command("snapshot")).getLong("time_ms")
                                    check(advance.getLong("advanced_ms") == 100L && after >= advance.getLong("time_ms") && after > before) { "Time advance not confirmed" }
                                    EvenRealities(EmulatorGattTransport(bridgeUrl, bridgeToken)).use { session ->
                                        session.startScan()
                                        val devices = withTimeout(120_000) { session.snapshot.first { it.devices.size == 3 }.devices }
                                        session.stopScan(); devices.forEach { session.connect(it.role, it.deviceId) }
                                        withTimeout(120_000) { session.snapshot.first { it.links.size == 3 && it.links.all { link -> link.phase == LinkPhase.READY } } }
                                        check(controller.command("bridge_commands").contains("connect")) { "Bridge connection not recorded" }
                                    }
                                    "PASS: Renode status, virtual time, three READY links and bridge connect recorded"
                                }
                            } catch (e: Exception) { "FAIL: ${e.message ?: e.javaClass.simpleName}" }
                            checking = false
                        }
                    }) { Text("Run shared session check") }
                    Button(enabled = token.isNotBlank() && !checking, onClick = {
                        scope.launch {
                            outcome = "Checking firmware"
                            outcome = try {
                                val result = withContext(Dispatchers.IO) { JSONObject(EmulatorControl(url, token).command("status")) }
                                if (result.optString("backend") == "renode" && result.optBoolean("executes_firmware")) "Renode firmware is running" else "Unexpected emulator backend"
                            } catch (_: Exception) { "Could not reach the test control endpoint" }
                        }
                    }) { Text("Check status") }
                    OutlinedButton(enabled = token.isNotBlank(), onClick = {
                        scope.launch {
                            outcome = "Checking ring sensor"
                            outcome = try {
                                withContext(Dispatchers.IO) {
                                    val controller = EmulatorControl(url, token)
                                    fun actions(): Int = JSONObject(controller.command("snapshot")).getJSONObject("r1").getJSONObject("executor").getJSONObject("shim").getInt("firmwareActionsCompleted")
                                    val before = actions()
                                    val params = JSONObject().put("device", "r1").put("kind", "set_steps")
                                        .put("payload", JSONObject().put("value", 4321))
                                    controller.command("inject", params)
                                    controller.command("advance", JSONObject().put("ms", 1500))
                                    val snapshot = JSONObject(controller.command("snapshot"))
                                    val after = snapshot.getJSONObject("r1").getJSONObject("executor").getJSONObject("shim").getInt("firmwareActionsCompleted")
                                    val bridgeCount = org.json.JSONArray(controller.command("bridge_commands")).length()
                                    if (after > before) "Ring firmware handled sensor input. Actions $before to $after. Bridge commands $bridgeCount"
                                    else "Sensor input sent. Firmware action count remains $after. Bridge commands $bridgeCount"
                                }
                            } catch (_: Exception) { "Could not change ring sensor through test control" }
                        }
                    }) { Text("Test ring sensor") }
                    OutlinedButton(enabled = token.isNotBlank(), onClick = {
                        scope.launch {
                            outcome = "Advancing device time"
                            outcome = try {
                                withContext(Dispatchers.IO) {
                                    val controller = EmulatorControl(url, token)
                                    val before = JSONObject(controller.command("snapshot")).getLong("time_ms")
                                    val advanced = JSONObject(controller.command("advance", JSONObject().put("ms", 100)))
                                    val after = JSONObject(controller.command("snapshot")).getLong("time_ms")
                                    val count = org.json.JSONArray(controller.command("bridge_commands")).length()
                                    if (advanced.getLong("advanced_ms") == 100L && after >= advanced.getLong("time_ms") && after > before)
                                        "Device time advanced from $before to $after ms. Bridge commands $count"
                                    else "Device time advance could not be confirmed"
                                }
                            } catch (_: Exception) { "Could not advance device time through test control" }
                        }
                    }) { Text("Advance device time") }
                    OutlinedTextField(appBridgePort, { appBridgePort = it }, label = { Text("App local bridge port") }, singleLine = true)
                    OutlinedButton(enabled = !checking, onClick = {
                        scope.launch {
                            checking = true; outcome = "Checking app local bridge"
                            outcome = try {
                                withContext(Dispatchers.IO) {
                                    val port = appBridgePort.toInt().also { require(it in 1..65535) }
                                    java.net.Socket("127.0.0.1", port).use { socket ->
                                        socket.soTimeout = 15_000
                                        val reader = socket.getInputStream().bufferedReader(); val writer = socket.getOutputStream().bufferedWriter()
                                        fun request(body: JSONObject): JSONObject {
                                            writer.write(body.toString()); writer.newLine(); writer.flush()
                                            while (true) { val reply = JSONObject(reader.readLine() ?: error("Bridge closed")); if (reply.has("id")) return reply }
                                        }
                                        val ping = request(JSONObject().put("id", 1).put("cmd", "ping")); check(ping.getBoolean("ok") && ping.getString("result") == "pong")
                                        val list = request(JSONObject().put("id", 2).put("cmd", "connections")).getJSONObject("result").getJSONArray("connections")
                                        check((0 until list.length()).any { list.getJSONObject(it).optString("role") == "g2" && list.getJSONObject(it).optBoolean("ready") }) { "Right lens is not ready" }
                                        val send = request(JSONObject().put("id", 3).put("cmd", "send").put("role", "g2").put("data", "aa21110801018020080e10116a00ef47"))
                                        check(send.getBoolean("ok") && send.getJSONObject("result").getInt("written") == 16) { "Raw write was not confirmed" }
                                        "PASS: local ping, shared G2 connection, and confirmed sample heartbeat write"
                                    }
                                }
                            } catch (e: Exception) { "FAIL: ${e.message ?: e.javaClass.simpleName}" }
                            checking = false
                        }
                    }) { Text("Test app bridge (sends sample heartbeat)") }
                    if (outcome.isNotBlank()) Text(outcome)
                }
            }
        }
    }
}
