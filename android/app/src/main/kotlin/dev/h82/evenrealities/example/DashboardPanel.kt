package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.bindings.DashboardSnapshot
import dev.h82.evenrealities.bindings.GlassesStatusSnapshot
import org.json.JSONArray
import org.json.JSONObject

private val WIDGETS = linkedMapOf(0 to "News", 1 to "Stocks", 2 to "Schedule", 3 to "Health", 4 to "Quicklist", 6 to "Note", 7 to "Custom")
private val POSITIONS = listOf(Triple(0, "Left", ""), Triple(1, "Center", "-center"), Triple(2, "Right", "-right"))
private val SETUP_STEPS = listOf(
    Triple("Begin setup", "", JSONObject().put("processId", 1)),
    Triple("Practice opening the menu", "-touch", JSONObject().put("processId", 2).put("subProcessId", 5)),
    Triple("Practice raising your head", "-head-up", JSONObject().put("processId", 3)),
    Triple("Finish setup", "-finish", JSONObject().put("processId", 4)),
)
internal fun widgetName(sequence: Int) = WIDGETS[sequence] ?: "Widget $sequence"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DashboardPanel(enabled: Boolean, layout: DashboardSnapshot?, status: GlassesStatusSnapshot?, send: (String, JSONObject) -> Unit) {
    var metrics by remember { mutableStateOf("0,0,0,0") }
    var menuItem by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Int?>(null) }
    var name by remember { mutableStateOf("Widget") }
    var mini by remember { mutableStateOf(true) }
    val fields = remember { mutableStateMapOf("x" to "0", "y" to "0", "height" to "32", "length" to "144") }
    val widgets = layout?.widgets?.map { it.toInt() }.orEmpty()
    val moving = selected?.takeIf { it in widgets } ?: widgets.firstOrNull()

    @Composable fun Request(label: String, action: String, body: JSONObject? = JSONObject(), suffix: String = "", allowed: Boolean = true) =
        OutlinedButton({ if (body != null) send(action, body) }, Modifier.testTag("action-glassapps-$action$suffix"),
            enabled = enabled && allowed && body != null) { Text(label) }
    fun number(key: String, range: IntRange) = fields[key]?.trim()?.toIntOrNull()?.takeIf { it in range }
    val x = number("x", 0..Int.MAX_VALUE); val y = number("y", 0..Int.MAX_VALUE)
    val height = number("height", 0..144); val length = number("length", 0..576)
    val custom = if (name.isBlank() || x == null || y == null || height == null || length == null) null else
        JSONObject().put("name", name).put("mini", mini).put("layoutX", x).put("layoutY", y).put("layoutHeight", height).put("layoutLength", length)
    val health = metrics.split(',').map { it.trim().toIntOrNull() }.takeIf { it.size == 4 && null !in it }?.let {
        JSONObject().put("steps", it[0]).put("heartRate", it[1]).put("spo2", it[2]).put("hrv", it[3])
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Dashboard data", style = MaterialTheme.typography.titleLarge)
        if (!enabled) Text("Choose a connection to send dashboard data.")
        status?.let { GlassesDashboardReport(it) }
        Request("Send demo dashboard", "g2-push-dashboard-demo")
        Text("Health values are manually entered demo data; no sensor measurement is implied.")
        OutlinedTextField(metrics, { metrics = it }, label = { Text("Steps, heart rate, SpO₂, HRV") }, isError = health == null,
            supportingText = { if (health == null) Text("Enter four whole numbers.") }, modifier = Modifier.fillMaxWidth())
        Request("Send health snapshot", "g2-push-health-snapshot", health)
        OutlinedTextField(menuItem, { menuItem = it }, label = { Text("Menu item name") }, modifier = Modifier.fillMaxWidth())
        Request("Send menu item", "g2-push-menu-info", JSONObject().put("items", JSONArray().put(
            JSONObject().put("itemName", menuItem).put("itemType", 0).put("iconNum", 0).put("itemAppId", 0))), allowed = menuItem.isNotBlank())
        Request("Request sync information", "g2-request-sync-info")
        FeatureHeading("Setup guide on the glasses")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SETUP_STEPS.forEach { (label, suffix, body) -> Request(label, "g2-send-onboarding", body, suffix) }
        }
        HorizontalDivider()
        FeatureHeading("Widget layout")
        layout?.let { DashboardLayoutReport(it) }
        Text("Watch face position", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            POSITIONS.forEach { (code, label, suffix) ->
                FilterChip(layout?.pos?.toInt() == code, { send("g2-dashboard-ext-set-pos", JSONObject().put("pos", code)) }, { Text(label) },
                    Modifier.testTag("action-glassapps-g2-dashboard-ext-set-pos$suffix"), enabled)
            }
        }
        Text("Widgets", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WIDGETS.entries.forEachIndexed { index, (code, label) ->
                FilterChip(code in widgets, { send("g2-dashboard-ext-toggle-widget", JSONObject().put("seq", code)) }, { Text(label) },
                    Modifier.testTag("action-glassapps-g2-dashboard-ext-toggle-widget" + if (index == 0) "" else "-widget-$code"), enabled)
            }
        }
        if (moving != null) {
            Text("Widget to move", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                widgets.forEach { code -> FilterChip(code == moving, { selected = code }, { Text(widgetName(code)) }, Modifier.testTag("dashboard-move-select-$code")) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fun body(forward: Boolean) = JSONObject().put("seq", moving).put("forward", forward)
                Request("Move ${widgetName(moving)} forward", "g2-dashboard-ext-move-widget", body(true))
                Request("Move ${widgetName(moving)} backward", "g2-dashboard-ext-move-widget", body(false), "-backward")
            }
        }
        FeatureHeading("Custom widget")
        OutlinedTextField(name, { name = it }, label = { Text("Widget name") }, modifier = Modifier.fillMaxWidth().testTag("apps-dashboard-user-ext-name"))
        listOf("x" to "Horizontal offset", "y" to "Vertical offset", "height" to "Height (0–144)", "length" to "Length (0–576)").forEach { (key, label) ->
            val valid = when (key) { "x" -> x; "y" -> y; "height" -> height; else -> length } != null
            OutlinedTextField(fields.getValue(key), { fields[key] = it }, label = { Text(label) }, isError = !valid, singleLine = true,
                supportingText = { if (!valid) Text("Enter a whole number in range.") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().testTag("apps-dashboard-user-ext-$key"))
        }
        Row(Modifier.fillMaxWidth().toggleable(mini, role = Role.Switch) { mini = it }
            .testTag("action-glassapps-g2-dashboard-ext-set-user-ext-toggle-mini").padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Small widget"); Switch(mini, null)
        }
        Request("Apply widget changes", "g2-dashboard-ext-set-user-ext", custom)
        Request("Check saved layout", "g2-request-dashboard-ext-info")
        Request("Preview layout", "g2-preview-dashboard-ext-layout")
        OutlinedButton({
            if (custom != null) { send("g2-dashboard-ext-set-user-ext", custom); send("g2-upload-dashboard-ext-layout", JSONObject()) }
        }, Modifier.testTag("action-glassapps-g2-upload-dashboard-ext-layout"), enabled = enabled && custom != null) { Text("Upload layout") }
        ActionConstraint("action.glassapps.g2-upload-dashboard-ext-layout")
    }
}
