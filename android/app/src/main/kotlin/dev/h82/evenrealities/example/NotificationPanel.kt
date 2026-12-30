package dev.h82.evenrealities.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.h82.evenrealities.EvenRealities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class SampleNotification(val tag: String, val app: String, val title: String, val message: String)
private val samples = listOf(
    SampleNotification("tools-quick-notif-delivery", "Delivery", "Shipment started", "Your order has started shipping."),
    SampleNotification("tools-quick-notif-kakao", "KakaoTalk", "Alex Kim", "Are you free this evening?"),
    SampleNotification("tools-quick-notif-calendar", "Calendar", "Design review 10:00", "Starts at 10:00 in meeting room A."),
    SampleNotification("tools-quick-notif-weather", "Weather", "Clear today 22°C", "It will be cool this evening."),
)

internal fun NotificationPrefs.json(emulator: Boolean) = JSONObject().put("enabled", enabled).put("forwardIncoming", forwardIncoming)
    .put("autoDisplay", autoDisplay).put("durationSec", durationSec).put("avoidDisturb", avoidDisturb).put("emulator", emulator)

internal fun dndText(filter: Int?) = "Do not disturb filter: " + when (filter) {
    null -> "unavailable"; 0 -> "unknown"; 1 -> "all notifications"; 2 -> "priority only"; 3 -> "none"; 4 -> "alarms only"; else -> "code $filter"
}
internal fun queueText(state: JSONObject) = (state.optJSONObject("notificationQueue") ?: JSONObject()).let {
    "Capture queue: ${it.optLong("pending")} pending · ${it.optLong("processed")} processed · ${it.optLong("dropped")} dropped"
}

/** What a new session takes over from this phone: records, preferences, and the allowed apps, which would start as the default list. */
internal fun sessionStart(records: JSONObject, saved: ToolsValues, packageName: String, acknowledged: Long, emulator: Boolean): JSONObject =
    records.put("ownPackageId", packageName).put("acknowledgedSequence", acknowledged).put("preferences", saved.prefs.json(emulator))
        .put("whitelistApps", JSONArray(saved.whitelist.map { (id, name) -> JSONObject().put("id", id).put("name", name) }))
        .put("whitelistDisabled", saved.whitelistDisabled)

private suspend fun refreshNotificationAccess(session: EvenRealities, context: Context, owner: Long, operation: String = "access") {
    val granted = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    val status = JSONObject().put("supported", true).put("available", true).put("accessGranted", granted)
        .put("permissionGranted", NotificationManagerCompat.from(context).areNotificationsEnabled())
        .put("reason", JSONObject.NULL)
    session.notificationHostEvent(operation, JSONObject().put("owner", owner).put("status", status)
        .put("dndFilter", NotificationPolicy.interruptionFilter(context) ?: JSONObject.NULL).toString())
}

@Composable
internal fun NotificationForwarder(session: EvenRealities?, store: LocalDocumentStore) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(session, lifecycle) {
        NotificationCapture.initialize(context)
        val controller = NotificationCapture.claimController()
        if (session == null) { NotificationCapture.setCaptureEnabled(context, controller, false); return@LaunchedEffect }
        val begin = try {
            JSONObject(session.notificationHostEvent("begin", sessionStart(NotificationCapture.restorationJson(), store.state.value.tools,
                context.packageName, NotificationCapture.acknowledgedSequence(), session.isEmulator).toString()))
        }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { NotificationCapture.setCaptureEnabled(context, controller, false); return@LaunchedEffect }
        val owner = begin.getLong("owner")
        suspend fun access() = refreshNotificationAccess(session, context, owner)
        // The session response may resume on its executor. Lifecycle observers
        // must be registered and removed on Android's main thread.
        withContext(Dispatchers.Main.immediate) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) launch { runCatching { access() } }
            }
            lifecycle.addObserver(observer)
            val live = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                NotificationCapture.events.collect {
                    val batch = JSONArray().apply { NotificationCapture.pendingEvents().forEach { put(it) } }
                    try { access(); session.notificationHostEvent("live", JSONObject().put("owner", owner).put("events", batch).toString()) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Events remain queued for the next drain. */ }
                }
            }
            val state = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                session.notificationState.collect { raw ->
                    val data = JSONObject(raw)
                    if (data.optLong("owner") == owner) {
                        NotificationCapture.setCaptureEnabled(context, controller, data.optBoolean("captureEnabled"))
                        NotificationCapture.acknowledge(data.optLong("captureCursor"))
                        NotificationCapture.syncSdkRecords(NotificationRecords.sdkRecords(data), data.optLong("lastNotificationId"))
                    }
                }
            }
            try {
                access()
                val pending = JSONArray().apply { NotificationCapture.pendingEvents().forEach { put(it) } }
                session.notificationHostEvent("drained", JSONObject().put("owner", owner).put("events", pending).toString())
                kotlinx.coroutines.awaitCancellation()
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { /* The SDK exposes errors; durable events remain queued. */ }
            finally {
                lifecycle.removeObserver(observer); live.cancel(); state.cancel(); NotificationCapture.setCaptureEnabled(context, controller, false)
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { session.notificationHostEvent("dispose", JSONObject().put("owner", owner).toString()) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NotificationPanel(session: EvenRealities?, store: LocalDocumentStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val document by store.state.collectAsState()
    val prefs = document.tools.prefs
    val sdkSnapshot = session?.snapshot?.collectAsState()?.value
    val sdkState = session?.notificationState?.collectAsState()?.value
    var delivery by remember(session) { mutableStateOf("") }
    LaunchedEffect(context) { NotificationCapture.initialize(context) }
    fun change(next: (NotificationPrefs) -> NotificationPrefs) {
        store.updateTools { it.copy(prefs = next(it.prefs)) }
        session?.performAction("action.tools.update-notification-prefs", store.state.value.tools.prefs.json(session.isEmulator).toString())
    }
    var sampleApp by remember { mutableStateOf("Messages") }
    var sampleTitle by remember { mutableStateOf("Sample notification") }
    var sampleBody by remember { mutableStateOf("This is a sample notification from Even Companion.") }
    val notifications by NotificationCapture.notifications.collectAsState()
    var listenerEnabled by remember { mutableStateOf(false) }
    var mayPost by remember { mutableStateOf(false) }
    var postDenied by remember { mutableStateOf(false) }
    var dnd by remember { mutableStateOf<Int?>(null) }
    fun refresh() {
        listenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        mayPost = NotificationManagerCompat.from(context).areNotificationsEnabled()
        dnd = NotificationPolicy.interruptionFilter(context)
        if (mayPost) postDenied = false
    }
    LifecycleResumeEffect(context) { refresh(); onPauseOrDispose { } }
    /** The SDK records the answer, so Rust and this screen agree about access. */
    fun report(operation: String) {
        if (session != null) scope.launch {
            try {
                val owner = JSONObject(session.notificationState.value).optLong("owner")
                if (owner > 0) refreshNotificationAccess(session, context, owner, operation)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { delivery = "Could not report notification access." }
        }
    }
    val askToPost = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> postDenied = !granted; refresh(); report("permission") }
    fun send(app: String, title: String, body: String) {
        val id = NotificationCapture.nextId()
        val sample = PhoneNotification("sample-$id", app.trim().ifEmpty { "Messages" }, title.trim(), body.trim(), context.packageName, id, System.currentTimeMillis())
        NotificationCapture.add(sample, forward = false)
        delivery = "Saved on this phone."
        if (session != null) scope.launch {
            try {
                val owner = JSONObject(session.notificationState.value).optLong("owner")
                if (owner > 0) refreshNotificationAccess(session, context, owner)
                session.submitAction("action.tools.send-sample-notification", NotificationRecords.payload(sample, session.isEmulator, prefs.autoDisplay, prefs.durationSec, store.state.value.tools.whitelist))
                delivery = "Saved; see SDK delivery status."
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { delivery = "Saved; delivery failed: ${e.message ?: "unknown error"}" }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Phone notifications", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(sampleApp, { sampleApp = it }, label = { Text("App name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("tools-notif-app"))
        OutlinedTextField(sampleTitle, { sampleTitle = it }, label = { Text("Sample title") }, modifier = Modifier.fillMaxWidth().testTag("tools-notif-title"))
        OutlinedTextField(sampleBody, { sampleBody = it }, label = { Text("Sample message") }, modifier = Modifier.fillMaxWidth().testTag("tools-notif-message"))
        OutlinedButton(modifier = Modifier.testTag("action-tools-send-sample-notification"), enabled = sampleTitle.isNotBlank() || sampleBody.isNotBlank(),
            onClick = { send(sampleApp, sampleTitle, sampleBody) }) { Text("Send sample notification") }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            samples.forEach { sample ->
                TextButton({ send(sample.app, sample.title, sample.message) }, Modifier.testTag(sample.tag)) { Text("${sample.app} sample") }
            }
        }
        if (delivery.isNotBlank()) Text(delivery, Modifier.testTag("tools-notif-delivery").semantics { liveRegion = LiveRegionMode.Polite })
        if (sdkSnapshot?.notificationId != null) Text("Notification ${sdkSnapshot.notificationId}: ${sdkSnapshot.notificationStatus}", Modifier.testTag("tools-notif-status"), style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        PreferenceSwitch("Send notifications to glasses", prefs.enabled, "action-tools-update-notification-prefs") { on -> change { it.copy(enabled = on) } }
        PreferenceSwitch("Forward notifications from other apps", prefs.forwardIncoming, "tools-pref-forward-incoming") { on -> change { it.copy(forwardIncoming = on) } }
        PreferenceSwitch("Show on the glasses right away", prefs.autoDisplay, "tools-pref-auto-display") { on -> change { it.copy(autoDisplay = on) } }
        PreferenceSwitch("Follow Do not disturb", prefs.avoidDisturb, "tools-pref-avoid-disturb") { on -> change { it.copy(avoidDisturb = on) } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ change { it.copy(durationSec = it.durationSec - 1) } }, Modifier.testTag("tools-pref-duration-minus"), enabled = prefs.durationSec > 3) { Text("−") }
            Text("Display time: ${prefs.durationSec} s", Modifier.testTag("tools-pref-duration"))
            TextButton({ change { it.copy(durationSec = it.durationSec + 1) } }, Modifier.testTag("tools-pref-duration-plus"), enabled = prefs.durationSec < 30) { Text("+") }
        }
        LocalDocumentError(document, store.canWrite)
        HorizontalDivider()
        Text(if (listenerEnabled) "Notification listener enabled." else "Notification listener is not enabled.", Modifier.testTag("tools-notification-listener"))
        Text("Permission to post notifications: ${if (mayPost) "granted" else "not granted"}", Modifier.testTag("tools-notification-permission"))
        Text(dndText(dnd), Modifier.testTag("tools-dnd-state"), style = MaterialTheme.typography.bodySmall)
        if (sdkState != null) Text(queueText(JSONObject(sdkState)), Modifier.testTag("tools-notification-queue"), style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(modifier = Modifier.testTag("action-tools-is-notification-listener-enabled"), onClick = {
                val result = runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                if (result.isFailure) delivery = "Could not open notification access settings."
                if (session != null) scope.launch {
                    try {
                        val owner = JSONObject(session.notificationState.value).optLong("owner")
                        if (owner > 0) session.notificationHostEvent("settings", JSONObject().put("owner", owner).put("ok", result.isSuccess)
                            .put("reason", if (result.isFailure) "settings_unavailable" else JSONObject.NULL).toString())
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { delivery = "Could not report notification settings status." }
                }
            }) { Text("Open notification access") }
            if (!mayPost && Build.VERSION.SDK_INT >= 33) OutlinedButton({ askToPost.launch(Manifest.permission.POST_NOTIFICATIONS) },
                Modifier.testTag("tools-request-notification-permission")) { Text("Allow posting") }
            if (postDenied || (!mayPost && Build.VERSION.SDK_INT < 33)) TextButton({ openAppSettings(context) }, Modifier.testTag("tools-notification-app-settings")) { Text("Open app settings") }
            TextButton({ refresh(); report("access") }, Modifier.testTag("tools-refresh-notification-access")) { Text("Refresh access") }
        }
        HorizontalDivider()
        if (notifications.isEmpty()) Text("No captured notifications.")
        notifications.forEach { notification ->
            ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                Text(notification.app, style = MaterialTheme.typography.labelMedium)
                Text(notification.title, style = MaterialTheme.typography.titleSmall)
                Text(notification.message)
                TextButton(modifier = Modifier.testTag("action-tools-dismiss-notification"), onClick = {
                    NotificationCapture.removeId(notification.id)
                    session?.performAction("action.tools.dismiss-notification", JSONObject().put("id", notification.id).toString())
                }) { Text("Dismiss") }
            } }
        }
        if (notifications.isNotEmpty()) TextButton(modifier = Modifier.testTag("action-tools-clear-recent-notifications"), onClick = { NotificationCapture.clear(); session?.performAction("action.tools.clear-recent-notifications") }) { Text("Clear captured notifications") }
        Text("The 12 most recent notifications are saved privately on this phone. Delivery status comes from the shared SDK.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PreferenceSwitch(title: String, checked: Boolean, tag: String, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag).toggleable(checked, role = Role.Switch, onValueChange = change),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f)); Switch(checked, onCheckedChange = null)
    }
}
