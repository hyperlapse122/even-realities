package dev.h82.evenrealities.example

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.Lc3Decoder
import dev.h82.evenrealities.bindings.SdkException
import dev.h82.evenrealities.bindings.parseConsoleHex
import dev.h82.evenrealities.bindings.decodeR1Health
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private class LocalStore(context: Context) {
    private val prefs = context.getSharedPreferences("evenrealities", Context.MODE_PRIVATE)
    fun read(key: String): String = prefs.getString(key, "").orEmpty()
    fun write(key: String, value: String) { prefs.edit().putString(key, value).apply() }
}
private fun List<LocalNote>.payload(): JSONArray = JSONArray().apply {
    forEach { note -> put(JSONObject().put("id", note.id).put("title", note.title).put("body", note.body)) }
}

internal fun quicklistCachePayload(state: LocalDocumentState): String? {
    if (state.status != DocumentStatus.LOADED || state.error != null) return null
    val items = state.items.map { entry ->
        JSONObject().put("uid", entry.id.hashCode().toLong() and 0xffffffffL)
            .put("title", entry.text).put("completed", entry.checked)
    }
    return JSONObject().put("items", JSONArray(items)).toString()
}

/** Restores the library for glass-initiated requests even while its screens are closed. */
@Composable
internal fun SyncLibraryCache(session: EvenRealities?, store: LocalDocumentStore) {
    val state by store.state.collectAsState()
    val ready = session?.snapshot?.collectAsState()?.value?.links?.any { it.role == DeviceRole.G2_RIGHT && it.phase == dev.h82.evenrealities.bindings.LinkPhase.READY } == true
    LaunchedEffect(session, store, state.notes, ready) {
        if (session != null && store.canWrite) {
            try { session.submitAction("action.library.update-notes", JSONObject().put("notes", state.notes.payload()).toString()) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { /* Session error is observable through the SDK error state. */ }
        }
    }
    LaunchedEffect(session, store, state.items, state.status) {
        if (session == null) return@LaunchedEffect
        val payload = quicklistCachePayload(state) ?: return@LaunchedEffect
        try {
            session.submitAction("action.library.update-quicklist", payload)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // The SDK exposes a rejected cache update through its error state.
        }
    }
}

@Composable
internal fun LocalDocumentError(state: LocalDocumentState, canWrite: Boolean) {
    val message = when (state.status) {
        DocumentStatus.CORRUPT -> "Could not read saved data. The original file is still on this phone."
        DocumentStatus.ERROR -> if (canWrite) "Could not save changes. Try again." else
            "Could not open saved data. Reopen the app to try again."
        else -> return
    }
    Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error)
}

internal fun quicklistItemPayload(id: String, title: String, completed: Boolean, timestamp: Long): JSONObject =
    JSONObject().put("uid", id.hashCode().toLong() and 0xffffffffL).put("completed", completed).put("title", title).put("timestamp", timestamp)

/** User-owned local notes and checklist items survive process restarts. */
@Composable
internal fun EntriesPanel(store: LocalDocumentStore, checklist: Boolean, session: EvenRealities?, syncOnChange: Boolean = false) {
    val state by store.state.collectAsState()
    val entries = if (checklist) state.items else state.notes.map { LocalQuickItem(it.id, it.body, false) }
    var draft by remember(store, checklist) { mutableStateOf("") }
    var selectedNote by remember(store, checklist) { mutableStateOf<String?>(null) }
    var noteStatus by remember(store, checklist) { mutableStateOf("") }
    val noteScope = rememberCoroutineScope()
    fun addNote(text: String) = store.addNote(text.lineSequence().first().take(120), text, newestFirst = false)
    fun ready() = session?.snapshot?.value?.links?.any { it.role == DeviceRole.G2_RIGHT && it.phase == dev.h82.evenrealities.bindings.LinkPhase.READY } == true
    fun item(entry: LocalQuickItem, now: Long = System.currentTimeMillis()) = quicklistItemPayload(entry.id, entry.text, entry.checked, now)
    fun sync(value: List<LocalQuickItem>) {
        if (syncOnChange && ready()) {
            val now = System.currentTimeMillis()
            session?.performAction("action.glassapps.g2-quicklist-sync", JSONObject().put("items", JSONArray().apply { value.forEach { put(item(it, now)) } }).toString())
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (checklist) "Quicklist" else "Notes", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(value = draft, onValueChange = { draft = it }, label = { Text(if (checklist) "New item" else "New note") },
            modifier = Modifier.fillMaxWidth().testTag(if (checklist) "quicklist-draft" else "note-draft"))
        Button(onClick = {
            if (checklist) {
                store.addItem(draft)?.let { entry ->
                    draft = ""
                    if (syncOnChange && ready()) session?.performAction("action.glassapps.g2-quicklist-add", JSONObject().put("items", JSONArray().put(item(entry))).toString())
                }
            } else if (addNote(draft.trim()) != null) {
                draft = ""
            }
        }, enabled = draft.isNotBlank(), modifier = Modifier.testTag(if (!checklist) "note-save" else if (syncOnChange) "action-glassapps-g2-quicklist-add" else "action-tools-mock-add-quick-item")) {
            Text(if (checklist) "Add item" else "Save note")
        }
        LocalDocumentError(state, store.canWrite)
        if (entries.isEmpty() && store.canWrite) Text(if (checklist) "Your list is empty." else "No notes saved.")
        entries.forEach { entry ->
            ElevatedCard(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    if (checklist) Checkbox(modifier = Modifier.testTag(if (syncOnChange) "action-glassapps-g2-quicklist-toggle" else "action-tools-mock-toggle-quick-item").semantics { contentDescription = entry.text }, checked = entry.checked, onCheckedChange = { checked ->
                        val index = entries.indexOfFirst { it.id == entry.id }
                        val changed = entry.copy(checked = checked)
                        if (store.setItemChecked(entry.id, checked) && syncOnChange && ready() && index >= 0) {
                            session?.performAction("action.glassapps.g2-quicklist-toggle", item(changed).put("index", index).toString())
                        }
                    })
                    Text(entry.text, Modifier.weight(1f).padding(vertical = 12.dp))
                    if (!checklist) TextButton(enabled = session != null, onClick = {
                        val page = MockTools.clippedPage("Note", entry.text)
                        session?.performAction("action.console.g2-even-hub-show", JSONObject().put("title", page.first).put("body", page.second).toString())
                    }) { Text("Show") }
                    TextButton(onClick = {
                        if (checklist) {
                            if (store.deleteItem(entry.id)) sync(store.state.value.items)
                        } else store.deleteNote(entry.id)
                    }) { Text("Delete") }
                }
            }
        }
        if (checklist) {
            OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-quicklist-sync"), enabled = session != null, onClick = {
                val items = JSONArray()
                val now = System.currentTimeMillis()
                entries.forEach { entry -> items.put(item(entry, now)) }
                session?.performAction("action.glassapps.g2-quicklist-sync", JSONObject().put("items", items).toString())
            }) { Text("Sync list to glasses") }
            OutlinedButton(modifier = Modifier.testTag("action-tools-mock-show-quicklist"), enabled = session != null, onClick = {
                val text = dev.h82.evenrealities.bindings.mockQuicklistText(entries.map { dev.h82.evenrealities.bindings.MockQuickItem(it.text, it.checked) })
                val page = MockTools.clippedPage("Quicklist", text)
                session?.performAction("action.console.g2-even-hub-show", JSONObject().put("title", page.first).put("body", page.second).toString())
            }) { Text("Show quick list on glasses") }
            if (syncOnChange && session != null) {
                val features by session.glassFeatures.collectAsState()
                val snapshot by session.snapshot.collectAsState()
                QuicklistReport(features.status.quicklist, snapshot.action)
            }
            Text("Changes are saved on this phone. Sync sends the current list to the glasses.", style = MaterialTheme.typography.bodySmall)
        } else {
            Text("Note requests use your locally saved entries. Select a note for detail and page requests.", style = MaterialTheme.typography.bodySmall)
            entries.forEach { entry -> FilterChip(selected = selectedNote == entry.id, onClick = { selectedNote = entry.id }, label = { Text(entry.text.lineSequence().first().take(48)) }) }
            fun request(action: String, page: Int? = null) {
                if (session == null) return
                val notes = state.notes.payload()
                val body = JSONObject().put("notes", notes).put("requestId", 0)
                selectedNote?.let { body.put("noteId", it) }; page?.let { body.put("pageId", it) }
                noteScope.launch {
                    try { session.submitAction("action.glassapps.g2-note-$action", body.toString()); noteStatus = "Request queued; awaiting glasses events." }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { noteStatus = e.message ?: "Note request failed." }
                }
            }
            OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-note-simulate-draft-save"), enabled = draft.isNotBlank(), onClick = {
                val body = draft.trim()
                val saved = addNote(body)
                if (saved == null) {
                    noteStatus = ""
                    return@OutlinedButton
                }
                val id = saved.id
                selectedNote = id
                draft = ""
                noteStatus = "Draft saved on this phone."
                if (session != null) noteScope.launch {
                    try {
                        val notes = store.state.value.notes.payload()
                        session.submitAction("action.glassapps.g2-note-simulate-draft-save", JSONObject().put("notes", notes).put("noteId", id).put("text", body).toString()); noteStatus = "Draft saved; glasses refresh queued."
                    }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { noteStatus = "Draft saved; glasses request failed: ${e.message ?: "unknown error"}" }
                }
            }) { Text("Save draft on phone") }
            OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-note-simulate-list-request"), enabled = session != null, onClick = { request("simulate-list-request") }) { Text("Request note list") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-note-simulate-detail-request"), enabled = session != null && selectedNote != null, onClick = { request("simulate-detail-request") }) { Text("Note detail") }
                OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-note-simulate-page-request"), enabled = session != null && selectedNote != null, onClick = { request("simulate-page-request", 0) }) { Text("First page") }
                OutlinedButton(enabled = session != null && selectedNote != null, onClick = { request("simulate-page-request", 1) }) { Text("Second page") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-note-refresh"), enabled = session != null, onClick = { request("refresh") }) { Text("Refresh") }
                OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-note-close"), enabled = session != null, onClick = { request("close") }) { Text("Close note") }
            }
            if (noteStatus.isNotBlank()) Text(noteStatus)
        }
    }
}

internal data class TelepromptFile(val fileId: String, val filename: String, val text: String)
internal fun telepromptFiles(title: String, text: String, notes: List<Triple<String, String, String>>): List<TelepromptFile> {
    val files = mutableListOf<TelepromptFile>()
    if (text.isNotBlank() && title.isNotBlank()) files += TelepromptFile("custom", title.trim(), text)
    files += notes.map { (id, name, body) -> TelepromptFile(id, name, body) }
    if (files.isEmpty()) files += TelepromptFile("demo", "Demo teleprompt", "Hello. This is the EvenRealities teleprompt demo.\nThis text appears on the glasses screen.\nPlease read it slowly.")
    return files
}
internal fun telepromptPresentPayload(files: List<TelepromptFile>): JSONObject = files.first().let { first ->
    JSONObject().put("fileId", first.fileId).put("title", first.filename).put("text", first.text).put("files", telepromptFilesJson(files))
}
private fun telepromptFilesJson(files: List<TelepromptFile>) = JSONArray().apply {
    files.forEach { put(JSONObject().put("fileId", it.fileId).put("filename", it.filename).put("text", it.text)) }
}

@Composable
internal fun TelepromptPanel(session: EvenRealities?, notesStore: LocalDocumentStore) {
    val context = LocalContext.current
    val store = remember { LocalStore(context) }
    var text by remember { mutableStateOf(store.read("teleprompt")) }
    var title by remember { mutableStateOf(store.read("teleprompt_title").ifBlank { "Presentation script" }) }
    var saved by remember { mutableStateOf(false) }
    val notes by notesStore.state.collectAsState()
    val files = telepromptFiles(title, text, notes.notes.map { Triple(it.id, it.title, it.body) })
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Teleprompt", style = MaterialTheme.typography.titleLarge)
        session?.snapshot?.collectAsState()?.value?.telepromptPage?.let { Text("Current page: ${it + 1u}") }
        OutlinedTextField(value = title, onValueChange = { title = it; saved = false }, label = { Text("Script title") }, modifier = Modifier.fillMaxWidth().testTag("teleprompt-title"))
        OutlinedTextField(value = text, onValueChange = { text = it; saved = false }, label = { Text("Script body (4-line pages)") }, minLines = 6, modifier = Modifier.fillMaxWidth().testTag("teleprompt-body"))
        Button(enabled = title.isNotBlank(), onClick = { store.write("teleprompt", text); store.write("teleprompt_title", title.trim()); saved = true }) { Text("Save script") }
        if (saved) Text("Script saved on this phone.")
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-teleprompt-present"), enabled = session != null && title.isNotBlank() && text.isNotBlank(), onClick = {
            session?.performAction("action.glassapps.g2-teleprompt-present", telepromptPresentPayload(files).toString())
        }) { Text("Present script on glasses") }
        Text("Present requests a script transfer. Check device events for the result.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-teleprompt-request-file-list"), enabled = session != null, onClick = {
            session?.performAction("action.glassapps.g2-teleprompt-request-file-list", JSONObject().put("files", telepromptFilesJson(files)).toString())
        }) { Text("Send script list") }
        Text("${files.size} available scripts", style = MaterialTheme.typography.bodySmall)
        listOf(listOf("Start" to 1, "Pause" to 2), listOf("Resume" to 3, "Stop" to 4)).forEach { group ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                group.forEach { (label, command) ->
                    OutlinedButton(modifier = Modifier.testTag(if (command == 1) "action-glassapps-g2-teleprompt-control" else "action-glassapps-g2-teleprompt-control-$command"), enabled = session != null, onClick = {
                        // Starting always sends a script. The glasses have no separate start command.
                        if (command == 1) session?.performAction("action.glassapps.g2-teleprompt-present", telepromptPresentPayload(files).toString())
                        else session?.performAction("action.glassapps.g2-teleprompt-control", JSONObject().put("command", command).toString())
                    }) { Text(label) }
                }
            }
        }
    }
}

/** Native microphone and decoded glasses audio remain separate. */
@Composable
internal fun TalkPanel(session: EvenRealities?, emulatorSelected: Boolean, ai: AiQuestions) {
    val scope = rememberCoroutineScope()
    val permission = rememberMicPermissionGate()
    val context = LocalContext.current.applicationContext
    val microphone = remember {
        PhoneMicrophone(scope, { AndroidPhonePcmInput(context) }, permission = permission,
            supported = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_MICROPHONE))
    }
    val glassMic = remember(session) { GlassesMicCapture() }
    val snapshot = session?.snapshot?.collectAsState()?.value
    val audioUnavailable = glassesAudioUnavailable(snapshot, session?.glassesMicrophoneSupported != false, lc3DecoderSupported)
    DisposableEffect(microphone) { onDispose { microphone.close() } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PhoneMicPanel(microphone)
        HorizontalDivider()
        GlassesAudioPanel(session, glassMic, emulatorSelected, ai.monitor.view.active, audioUnavailable)
        HorizontalDivider()
        InferencePanel(session, emulatorSelected, microphone, ai, audioUnavailable)
    }
}

@Composable
internal fun PhoneMicPanel(microphone: PhoneMicrophone) {
    val context = LocalContext.current
    val state by microphone.state.collectAsState()
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var playing by remember { mutableStateOf(false) }
    Text("Phone audio", style = MaterialTheme.typography.titleLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(modifier = Modifier.testTag("phone-mic-record"), enabled = state.supported && !state.running && !state.starting, onClick = { error = null; microphone.start() }) { Text("Record") }
        OutlinedButton(modifier = Modifier.testTag("phone-mic-stop"), enabled = state.running || state.starting, onClick = { microphone.stop() }) { Text("Stop") }
        OutlinedButton(enabled = !state.running && !state.starting && !playing && state.retainedBytes > 0, onClick = {
            val data = microphone.pcm()
            scope.launch {
                playing = true
                try {
                    withContext(Dispatchers.IO) {
                        val min = AudioTrack.getMinBufferSize(16_000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                        check(min > 0) { "Audio playback is unavailable." }
                        val track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                            .setAudioFormat(AudioFormat.Builder().setSampleRate(16_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                            .setBufferSizeInBytes(maxOf(min, 6400)).setTransferMode(AudioTrack.MODE_STREAM).build()
                        try {
                            track.play(); val written = track.write(data, 0, data.size)
                            check(written == data.size) { "Audio playback stopped early." }
                            val deadline = System.nanoTime() + ((data.size / 2L * 1_000_000_000L) / 16_000L) + 5_000_000_000L
                            while (track.playbackHeadPosition.toLong() < data.size / 2 && System.nanoTime() < deadline) kotlinx.coroutines.delay(50)
                        } finally { runCatching { track.stop() }; track.release() }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { error = e.message ?: "Could not play recording." }
                finally { playing = false }
            }
        }) { Text("Play") }
    }
    if (!state.supported) Text(NO_PHONE_MICROPHONE, Modifier.testTag("phone-mic-unavailable"))
    if (state.starting) Text("Starting phone microphone…")
    Text("${state.chunks} chunks · ${state.totalBytes} bytes captured · ${state.retainedBytes} bytes retained · ${state.gaps} gaps", Modifier.testTag("phone-mic-counters"))
    (error ?: state.error)?.let { Text(it, Modifier.testTag("phone-mic-error").semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
    if (state.permission == MicPermission.DENIED) TextButton(modifier = Modifier.testTag("phone-mic-settings"), onClick = {
        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))) }
            .onFailure { error = "Could not open app settings." }
    }) { Text("Open app settings") }
}

@Composable
private fun GlassesAudioPanel(session: EvenRealities?, capture: GlassesMicCapture, emulator: Boolean, aiActive: Boolean, unavailable: String?) {
    var listening by remember(session) { mutableStateOf(false) }
    var suppressed by remember(session) { mutableStateOf(false) }
    // The SDK opens the microphone after a wake and closes it when the session ends.
    val receiving = listening || (aiActive && !suppressed)
    var stats by remember(session) { mutableStateOf(capture.snapshot()) }
    var decoderGeneration by remember(session) { mutableIntStateOf(0) }
    var error by remember(session) { mutableStateOf<String?>(null) }
    LaunchedEffect(session, receiving, decoderGeneration) {
        if (session == null || !receiving) return@LaunchedEffect
        var decoder: Lc3Decoder? = null
        var player: AudioTrack? = null
        try {
            decoder = Lc3Decoder()
            val minimum = AudioTrack.getMinBufferSize(16_000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            player = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(16_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(minimum, 6400)).setTransferMode(AudioTrack.MODE_STREAM).build()
            player.play()
            val activeDecoder = decoder
            val activePlayer = player
            session.events.collect { event ->
                if (event.role != DeviceRole.G2_LEFT || !event.characteristic.endsWith("6402")) return@collect
                try {
                    val pcm = withContext(Dispatchers.IO) { activeDecoder.decode(event.payload) }
                    stats = capture.record(event.payload, pcm, event.receivedAtMs)
                    withContext(Dispatchers.IO) { activePlayer.write(pcm, 0, pcm.size) }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { error = e.message ?: "Could not decode glasses audio"; stats = capture.record(event.payload, null, event.receivedAtMs, error) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Could not start glasses audio" }
        finally { runCatching { player?.stop() }; player?.release(); decoder?.close() }
    }
    DisposableEffect(session) { onDispose { if (listening && !emulator) session?.performAction("action.ai.g2-audio-stop") } }
    LaunchedEffect(session, aiActive) { if (!aiActive) suppressed = false }
    Text("Glasses audio", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(modifier = Modifier.testTag("action-ai-g2-audio-start"), enabled = unavailable == null && !receiving, onClick = {
            error = null; suppressed = false; listening = true
            if (!(emulator && aiActive)) session?.performAction("action.ai.g2-audio-start")
        }) { Text("Start glasses audio") }
        OutlinedButton(modifier = Modifier.testTag("action-ai-g2-audio-stop"), enabled = receiving, onClick = {
            if (!(emulator && aiActive)) session?.performAction("action.ai.g2-audio-stop")
            listening = false; suppressed = true
        }) { Text("Stop") }
        OutlinedButton(modifier = Modifier.testTag("action-ai-g2-reset-mic-pcm"), enabled = receiving || stats.pcmRingBytes > 0, onClick = { decoderGeneration++; stats = capture.reset(); error = null }) { Text("Reset audio decoder/PCM") }
    }
    unavailable?.let { Text(it, Modifier.testTag("glasses-audio-unavailable"), style = MaterialTheme.typography.bodySmall) }
    if (receiving) Text(if (stats.packets == 0L) "Waiting for audio from the glasses." else "Playing audio from the glasses.")
    Text("${stats.packets} packets · ${stats.bytes} bytes · ${stats.dropped} dropped · ${stats.resets} resyncs")
    Text("${stats.pcmBytes} decoded bytes · ${stats.pcmRingBytes} retained · last sequence ${stats.lastSeq ?: "—"}")
    stats.lastPacketHash?.let { Text("Last PCM SHA-256: $it", style = MaterialTheme.typography.bodySmall) }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
internal fun HealthPanel(session: EvenRealities?, health: GoMoreController?, storageUnavailable: Boolean = false) {
    val context = LocalContext.current
    val capture = health?.state?.collectAsState()?.value
    val operation = health?.outcome?.collectAsState()?.value.orEmpty()
    var clearConfirm by remember { mutableStateOf(false) }
    var demoSeed by rememberSaveable { mutableStateOf("offline-r1") }
    var demoNights by rememberSaveable(health) { mutableStateOf(emptyList<String>()) }
    fun write(uri: android.net.Uri, content: suspend GoMoreController.() -> String) {
        val files = context.applicationContext.contentResolver
        health?.start("Could not export health data.") {
            val text = content()
            withContext(Dispatchers.IO) { files.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: error("Could not open selected file") }
            "Exported to the selected file."
        }
    }
    val rawPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/tab-separated-values")) { it?.let { uri -> write(uri) { exportRaw() } } }
    val readyPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let { uri -> write(uri) { exportReady() } } }
    val demoPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let { uri -> val seed = demoSeed; write(uri) { exportSyntheticDemo(seed) } } }
    var summary by rememberSaveable(session) { mutableStateOf("No ring health data received.") }
    LaunchedEffect(session) {
        session?.events?.collect { event ->
            if (event.role == DeviceRole.R1) {
                try {
                    val health = decodeR1Health(event.payload, false)
                    if (health.metric != "unknown" && health.metric != "legacy") summary = health.summary
                } catch (_: Exception) { }
            }
        }
    }
    Text("Ring health", style = MaterialTheme.typography.titleLarge)
    if (storageUnavailable) Text("Local health storage is unavailable.", color = MaterialTheme.colorScheme.error)
    Text(summary)
    Text("Sport commands read ring firmware first. Versions 2.5.0.0005 and 2.5.1.0007 report this feature unsupported.", style = MaterialTheme.typography.bodySmall)
    Text("Observed RAW frames: ${capture?.count ?: 0u} · ${capture?.summary ?: "Connect a ring to capture data."}")
    capture?.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Text(if (capture?.exportReady == true) "RAW export ready" else "RAW export not prepared", style = MaterialTheme.typography.bodySmall)
    capture?.history?.let { history ->
        Text(history.vitals); Text(history.rawStats); Text(history.source)
        Text(history.pairing); Text(history.timeSync)
        Text("Heart rate: ${history.heartRate}"); Text("HRV: ${history.hrv}")
        Text("Skin temperature: ${history.skinTemperature}"); Text("Oxygen: ${history.oxygen}")
        ActivityReport(capture.sports)
        if (history.recentFrames.isNotEmpty()) {
            Text("Recent observed frames", style = MaterialTheme.typography.titleSmall)
            history.recentFrames.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-r1-health-analyze-raw"), enabled = health != null, onClick = { health?.start("Analysis failed") { analyze() } }) { Text("Analyze RAW") }
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-go-more-raw-export"), enabled = health != null, onClick = { rawPicker.launch("gomore-raw.tsv") }) { Text("Export RAW") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-go-more-ready-export"), enabled = health != null, onClick = { readyPicker.launch("health-ready.json") }) { Text("Export health JSON") }
        TextButton(modifier = Modifier.testTag("action-glassapps-go-more-raw-clear"), enabled = health != null, onClick = { clearConfirm = true }) { Text("Clear RAW") }
    }
    OutlinedTextField(value = demoSeed, onValueChange = { demoSeed = it }, label = { Text("Synthetic demo seed") }, modifier = Modifier.fillMaxWidth())
    OutlinedButton(enabled = health != null, onClick = { demoPicker.launch("synthetic-health-demo.json") }) { Text("Export synthetic health demo") }
    TextButton(modifier = Modifier.testTag("health-show-demo-nights"), enabled = health != null, onClick = {
        val seed = demoSeed
        health?.start("Could not make demo nights.") { demoNights = syntheticNights(seed); "Showing synthetic sleep nights." }
    }) { Text("Show synthetic sleep nights") }
    SyntheticNights(demoNights)
    Text("Synthetic demo data is not a health measurement. Export includes up to 200 observed RAW frames when available.", style = MaterialTheme.typography.bodySmall)
    if (operation.isNotBlank()) Text(operation, Modifier.testTag("health-operation"))
    if (clearConfirm) AlertDialog(onDismissRequest = { clearConfirm = false }, title = { Text("Clear stored ring health frames?") },
        text = { Text("This removes the locally stored RAW frames for the current transport.") },
        confirmButton = { TextButton(onClick = { clearConfirm = false; health?.start("Could not clear frames.") { clear(); summary = "No ring health data received."; "RAW cleared." } }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { clearConfirm = false }) { Text("Cancel") } })
}

@Composable
internal fun InfoPanel() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("EvenRealities", style = MaterialTheme.typography.titleLarge)
        Text("An independent, unofficial companion for Even Realities G2 and R1. This project is not affiliated with the manufacturer.")
        Text("Firmware is not bundled. The firmware emulator requires separate Renode and firmware inputs.")
        Text("Real-device compatibility has not been established for this build.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun DiagnosticsPanel(session: EvenRealities?) {
    val snapshot = session?.snapshot?.collectAsState()?.value
    var expanded by remember(session) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Connection diagnostics", style = MaterialTheme.typography.titleLarge)
        if (snapshot == null) Text("Choose a connection to see session state.")
        snapshot?.links?.forEach { link ->
            Text(link.role.name.replace('_', ' '), style = MaterialTheme.typography.titleMedium)
            Text("State ${link.phase.name.lowercase().replace('_', ' ')} · MTU ${link.mtu}")
            Text("Authenticated ${if (link.authenticated) "yes" else "no"} · Time synced ${if (link.timeSynced) "yes" else "no"}")
            link.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (link.phase.name == "FAILED") TextButton(onClick = { session.retry(link.role) }) { Text("Retry") }
        }
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier.testTag("device-toggle").semantics {
                stateDescription = if (expanded) "Expanded" else "Collapsed"
                if (expanded) collapse { expanded = false; true } else expand { expanded = true; true }
            }
        ) { Text(if (expanded) "Hide session events" else "Show session events") }
        if (expanded) {
            val entries = session?.sessionDiagnostics?.collectAsState()?.value.orEmpty()
            Column(Modifier.testTag("detail-body"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entries.isEmpty()) Text("No session events yet.")
                for (event in entries.asReversed()) {
                    Text(event.label, style = MaterialTheme.typography.labelLarge)
                    Text("${event.role.name.replace('_', ' ')} · ${event.byteCount} bytes · ${event.fragmentCount} fragments",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text("This view shows session state. It does not verify physical hardware.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun ConsolePanel(session: EvenRealities?) {
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf("EvenRealities") }
    var body by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(DeviceRole.G2_RIGHT) }
    var characteristic by remember { mutableStateOf("00002760-08c2-11e1-9073-0e8ac72e5401") }
    var hex by remember { mutableStateOf("") }
    var rawError by remember { mutableStateOf<String?>(null) }
    var rawStatus by remember { mutableStateOf<String?>(null) }
    var rawPending by remember { mutableStateOf(false) }
    val logs = session?.logs?.collectAsState()?.value.orEmpty()
    val authenticationLogs = session?.sessionDiagnostics?.collectAsState()?.value.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("EvenHub", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(title, { title = it }, label = { Text("Page title") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(body, { body = it }, label = { Text("Page text") }, modifier = Modifier.fillMaxWidth().testTag("console-page-text"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(modifier = Modifier.testTag("action-console-g2-even-hub-show"), enabled = session != null && title.isNotBlank() && body.isNotBlank(), onClick = {
                session?.performAction("action.console.g2-even-hub-show", JSONObject().put("title", title).put("body", body).toString())
            }) { Text("Show") }
            OutlinedButton(modifier = Modifier.testTag("action-console-g2-even-hub-update"), enabled = session != null && body.isNotBlank(), onClick = {
                session?.performAction("action.console.g2-even-hub-update", JSONObject().put("body", body).toString())
            }) { Text("Update") }
            OutlinedButton(modifier = Modifier.testTag("action-console-g2-even-hub-close"), enabled = session != null, onClick = { session?.performAction("action.console.g2-even-hub-close") }) { Text("Close") }
        }
        HorizontalDivider()
        Text("Raw GATT write", style = MaterialTheme.typography.titleMedium)
        Text("Send only values you understand to a device you own.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(DeviceRole.G2_RIGHT, DeviceRole.G2_LEFT, DeviceRole.R1).forEach { candidate ->
                FilterChip(selected = role == candidate, onClick = {
                    characteristic = consoleCharacteristicForRoleChange(role, candidate, characteristic)
                    role = candidate
                    rawError = null; rawStatus = null
                }, label = { Text(candidate.name.replace("G2_", "")) })
            }
        }
        OutlinedTextField(characteristic, { characteristic = it }, label = { Text("Characteristic UUID") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(hex, { hex = it; rawError = null }, label = { Text("Bytes in hexadecimal") }, modifier = Modifier.fillMaxWidth().testTag("console-raw-hex-input"))
        OutlinedButton(
            modifier = Modifier.testTag(if (role == DeviceRole.R1) "action-console-ring-send-raw" else "action-console-g2-send-raw"),
            enabled = session != null && hex.isNotBlank() && !rawPending, onClick = {
            val selectedSession = session ?: return@OutlinedButton
            val bytes = try { parseConsoleHex(hex) } catch (e: SdkException.InvalidInput) { rawError = e.detail; return@OutlinedButton }
            val selectedRole = role; val selectedCharacteristic = characteristic
            rawError = null; rawStatus = null; rawPending = true
            scope.launch {
                try {
                    selectedSession.sendRawConfirmed(selectedRole, selectedCharacteristic, bytes)
                    rawStatus = "Write confirmed by the transport."
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: dev.h82.evenrealities.GattOperationException) { rawError = consoleWriteError(e.code) }
                catch (_: Exception) { rawError = "Could not send the write." }
                finally { rawPending = false }
            }
        }) { Text("Send") }
        rawError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        rawStatus?.let { Text(it, Modifier.testTag("console-raw-status")) }
        HorizontalDivider()
        ConsoleLog(logs, authenticationLogs)
        TextButton(modifier = Modifier.testTag("action-console-clear-logs"), enabled = logs.isNotEmpty() || authenticationLogs.isNotEmpty(), onClick = { session?.clearLogs() }) { Text("Clear logs") }
    }
}
