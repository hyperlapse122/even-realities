package dev.h82.evenrealities.example

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun EvenAiControls(
    view: AiView, ready: Boolean, emulator: Boolean, onSend: (String, JSONObject) -> Unit,
    onHistory: (Int, Boolean) -> Unit, live: String? = null
) {
    var voice by remember(view.voiceEnabled) { mutableStateOf(view.voiceEnabled ?: false) }
    var event by remember { mutableStateOf("1") }
    var agentId by remember { mutableStateOf("1") }; var agentName by remember { mutableStateOf("Even AI") }
    var instance by remember { mutableStateOf("1") }; var suggestion by remember { mutableStateOf("1") }
    var demoSkill by remember { mutableStateOf<JSONObject?>(null) }
    val demoMenu = remember { runCatching { JSONObject(dev.h82.evenrealities.bindings.evenAiDemoPacket("action.ai.g2-even-ai-send-agent-menu", "{}")).optJSONObject("agentMenu") }.getOrNull() }
    val receivedMenu = remember(view.agentMenu) { runCatching { JSONObject(view.agentMenu) }.getOrNull() }
    val menuItems = (receivedMenu ?: demoMenu)?.optJSONArray("items") ?: JSONArray()
    val receivedSkill = remember(view.skill) { runCatching { JSONObject(view.skill) }.getOrNull() }
    LaunchedEffect(view.skill) { if (view.skill.isNotBlank()) demoSkill = null }
    val skill = demoSkill ?: receivedSkill
    val ui = skill?.optJSONObject("actionUi")
    val skillInstance = skill?.optLong("skillInstanceId")?.takeIf { it > 0 }
    var selected by remember(view.skill, demoSkill) {
        val values = ui?.optJSONArray("selectedActionIds")
        mutableStateOf(SkillSelection.initial(if (values == null) emptyList() else (0 until values.length()).map { values.optInt(it) }, ui?.optInt("focusedActionId") ?: 0))
    }
    fun payload() = AiRequests.base(view.sessionId, emulator, view.active)
    fun send(suffix: String, body: JSONObject = payload()) = onSend("action.ai.g2-even-ai-$suffix", body)
    val parsedInstance = instance.toLongOrNull()?.takeIf { it in 0..0xffff_ffffL }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider()
        Text("Glasses Even AI", style = MaterialTheme.typography.titleLarge)
        Text("${view.status} · session ${view.sessionId}", Modifier.testTag("ai-session-status"))
        live?.let { AiSessionDetails(it) }
        (view.error ?: aiRefusal(live))?.let { Text(it, Modifier.testTag("ai-error").semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
        if (emulator && !view.active) Text("Wake Even AI from the firmware emulator before sending a question.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-simulate-hey-even"), enabled = ready && !emulator && !view.active, onClick = { send("simulate-hey-even") }) { Text("Try Hey Even") }
            OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-exit"), enabled = ready && view.active, onClick = { send("exit") }) { Text("End session") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Voice wake"); Switch(voice, { voice = it }, Modifier.testTag("ai-voice-wake")) }
        OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-set-voice-wake"), enabled = ready, onClick = { send("set-voice-wake", payload().put("enable", voice)) }) { Text("Send voice wake setting") }
        if (view.voiceEnabled != null) Text("Glasses report voice wake ${if (view.voiceEnabled) "on" else "off"}.")
        OutlinedTextField(event, { event = it }, label = { Text("Event number") }, singleLine = true)
        OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-send-event"), enabled = ready && event.toIntOrNull() in 0..255, onClick = { send("send-event", payload().put("event", event.toInt())) }) { Text("Send event") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-home"), enabled = ready, onClick = { send("home") }) { Text("Home") }
            OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-send-agent-menu"), enabled = ready, onClick = { send("send-agent-menu") }) { Text("Send agent menu") }
        }
        if (view.selectedAgent.isNotBlank()) Text("Glasses agent: ${view.selectedAgent}", style = MaterialTheme.typography.bodySmall)
        Text(if (receivedMenu == null) "Agent menu preview (delivery unconfirmed)" else "Agent menu from glasses", style = MaterialTheme.typography.titleMedium)
        for (i in 0 until menuItems.length()) {
            val agent = menuItems.optJSONObject(i) ?: continue
            val id = agent.optLong("agentId"); val label = agent.optString("name", "Agent $id")
            FilterChip(selected = agentId == id.toString(), onClick = { agentId = id.toString(); agentName = label }, label = { Text(label) })
        }
        OutlinedTextField(agentId, { agentId = it }, label = { Text("Agent ID") }, singleLine = true)
        OutlinedTextField(agentName, { agentName = it }, label = { Text("Agent name") }, singleLine = true)
        OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-select-agent"), enabled = ready && agentId.toLongOrNull() in 0..0xffff_ffffL && agentName.isNotBlank(), onClick = { send("select-agent", payload().put("agentId", agentId.toLong()).put("agentName", agentName.trim())) }) { Text("Select agent") }
        Text("Skills", style = MaterialTheme.typography.titleMedium)
        listOf(1 to "Brightness", 2 to "Translate", 9 to "Notes", 10 to "Calendar", 7 to "Quicklist").forEach { (skillId, label) ->
            OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-send-demo-skill-$skillId"), enabled = ready && parsedInstance != null, onClick = {
                val body = payload().put("skillId", skillId).put("instanceId", parsedInstance)
                demoSkill = runCatching { JSONObject(dev.h82.evenrealities.bindings.evenAiDemoPacket("action.ai.g2-even-ai-send-demo-skill", body.toString())).optJSONObject("skill") }.getOrNull()
                send("send-demo-skill", body)
            }) { Text("Show $label skill") }
        }
        OutlinedTextField(instance, { instance = it }, label = { Text("Skill instance ID") }, singleLine = true)
        if (skill != null) {
            Text("${if (demoSkill != null) "Local preview (delivery unconfirmed)" else "Received skill"} ${skill.optInt("skillId")} · instance ${skillInstance ?: "—"}")
            skill.optString("text").takeIf { it.isNotBlank() }?.let { Text(it) }
            ui?.optString("primaryText")?.takeIf { it.isNotBlank() }?.let { Text(it) }
            ui?.optString("secondaryText")?.takeIf { it.isNotBlank() }?.let { Text(it) }
            val actions = ui?.optJSONArray("actions") ?: JSONArray()
            val multi = ui?.optInt("selectionMode", 0) != 0 || (ui?.optInt("maxSelectionCount", 0) ?: 0) > 1
            for (i in 0 until actions.length()) {
                val action = actions.optJSONObject(i) ?: continue
                val id = action.optInt("actionId")
                FilterChip(selected = id in selected, onClick = { selected = SkillSelection.toggle(selected, id, multi, ui?.optInt("maxSelectionCount") ?: 0) }, label = { Text(action.optString("text", "Action $id")) })
            }
            listOf("itemListUi", "valueUi", "featureUi").forEach { key -> skill.optJSONObject(key)?.let { Text(it.toString(), style = MaterialTheme.typography.bodySmall) } }
        }
        val target = skillInstance ?: parsedInstance
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-confirm-skill"), enabled = ready && target != null, onClick = { send("confirm-skill", payload().put("instanceId", target).put("selectedActionIds", JSONArray(SkillSelection.confirm(selected, ui?.optInt("focusedActionId") ?: 0)))) }) { Text("Confirm") }
            OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-cancel-skill"), enabled = ready && target != null, onClick = { send("cancel-skill", payload().put("instanceId", target)) }) { Text("Cancel") }
            OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-skill-timeout"), enabled = ready && target != null, onClick = { send("skill-timeout", payload().put("instanceId", target)) }) { Text("Timeout") }
        }
        OutlinedTextField(suggestion, { suggestion = it }, label = { Text("Suggestion ID") }, singleLine = true)
        OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-suggestion-confirm"), enabled = ready && suggestion.toLongOrNull() in 0..0xffff_ffffL, onClick = { send("suggestion-confirm", payload().put("suggestionId", suggestion.toLong())) }) { Text("Confirm suggestion") }
        HorizontalDivider()
        Text("Glasses history", style = MaterialTheme.typography.titleMedium)
        if (view.historyStatus.isNotBlank()) Text(view.historyStatus, Modifier.testTag("ai-history-status"))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(1 to "Latest", 2 to "Older", 3 to "Newer").forEach { (direction, text) -> TextButton(modifier = Modifier.testTag(if (direction == 1) "action-ai-g2-even-ai-request-history" else "action-ai-g2-even-ai-request-history-$direction"), enabled = ready, onClick = { onHistory(direction, false) }) { Text(text) } }
        }
        OutlinedButton(modifier = Modifier.testTag("action-ai-g2-even-ai-serve-local-history"), enabled = ready, onClick = { onHistory(1, true) }) { Text("Send local history to glasses") }
        AiHistory(view.historyRecords)
        if (view.lastPacket.isNotBlank()) Text("Last event: ${view.lastPacket}", style = MaterialTheme.typography.bodySmall)
    }
}
