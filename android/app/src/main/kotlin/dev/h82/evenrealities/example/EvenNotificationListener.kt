package dev.h82.evenrealities.example

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

internal data class PhoneNotification(val key: String, val app: String, val title: String, val message: String, val appId: String = "dev.h82.evenrealities.example", val id: Long = 0, val timeMs: Long = 0, val subtitle: String = "")
internal object NotificationPolicy {
    fun interruptionFilter(context: Context): Int? = try {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager)?.currentInterruptionFilter
    } catch (_: Exception) { null }
}
internal object NotificationRecords {
    fun encode(records: List<PhoneNotification>): String = JSONArray().apply { records.take(12).forEach {
        put(JSONObject().put("key", it.key).put("app", it.app).put("title", it.title).put("message", it.message).put("appId", it.appId).put("id", it.id).put("timeMs", it.timeMs).put("subtitle", it.subtitle))
    } }.toString()
    fun payload(value: PhoneNotification, emulator: Boolean, autoDisplay: Boolean, durationSec: Int, apps: List<Pair<String, String>> = emptyList()): String = JSONObject()
        .put("id", value.id).put("timeMs", value.timeMs).put("appId", value.appId).put("appName", value.app)
        .put("title", value.title).put("subtitle", value.subtitle).put("message", value.message).put("emulator", emulator)
        .put("autoDisplay", autoDisplay).put("durationSec", durationSec.coerceIn(3, 30))
        .put("apps", JSONArray().apply { apps.forEach { put(JSONObject().put("id", it.first).put("name", it.second)) } }).toString()
    fun sdkRecords(snapshot: JSONObject): List<PhoneNotification> {
        val items = snapshot.optJSONArray("recentNotifications") ?: return emptyList()
        return (0 until items.length()).mapNotNull { index ->
            val value = items.optJSONObject(index) ?: return@mapNotNull null
            val id = value.optLong("id"); val time = value.optLong("timeMs")
            if (id <= 0 || time <= 0) return@mapNotNull null
            PhoneNotification("sdk-$id", value.optString("appName"), value.optString("title"), value.optString("message"), "", id, time)
        }
    }
    fun decode(value: String): List<PhoneNotification> = try {
        val data = JSONArray(value)
        (0 until minOf(data.length(), 12)).map { data.getJSONObject(it) }.map {
            PhoneNotification(it.getString("key"), it.getString("app"), it.getString("title"), it.getString("message"), it.getString("appId"), it.getLong("id"), it.getLong("timeMs"), it.optString("subtitle"))
        }.filter { it.id > 0 && it.timeMs > 0 }
    } catch (_: Exception) { emptyList() }
}
internal object NotificationCapture {
    @Volatile var enabled = false
    private var controllerEpoch = 0L
    @Synchronized fun claimController(): Long { controllerEpoch += 1; return controllerEpoch }
    @Synchronized fun setCaptureEnabled(context: Context, controller: Long, value: Boolean) {
        if (controller != controllerEpoch) return
        val prefs = context.applicationContext.getSharedPreferences("notifications", Context.MODE_PRIVATE)
        enabled = value
        if (prefs.getBoolean("native_capture_enabled", false) != value) prefs.edit().putBoolean("native_capture_enabled", value).apply()
    }
    private val ids = AtomicLong(System.currentTimeMillis())
    private var storage: android.content.SharedPreferences? = null
    private val pendingLocalIds = mutableSetOf<Long>()
    private val mutable = MutableStateFlow<List<PhoneNotification>>(emptyList())
    private val nativeEvents = MutableSharedFlow<JSONObject>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notifications = mutable.asStateFlow()
    val events = nativeEvents.asSharedFlow()
    @Synchronized fun initialize(context: Context) {
        if (storage != null) return
        storage = context.applicationContext.getSharedPreferences("notification-records", Context.MODE_PRIVATE)
        mutable.value = NotificationRecords.decode(storage?.getString("recent", "[]").orEmpty())
        pendingLocalIds.addAll(storage?.getStringSet("pending_local_ids", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() })
        ids.updateAndGet { maxOf(it, mutable.value.maxOfOrNull(PhoneNotification::id) ?: 0L, storage?.getLong("last_notification_id", 0L) ?: 0L) }
    }
    fun nextId(): Long = ids.updateAndGet { maxOf(it + 1, System.currentTimeMillis()).coerceAtLeast(1) }
    private fun persist() { storage?.edit()?.putString("recent", NotificationRecords.encode(mutable.value))?.putLong("last_notification_id", ids.get())?.putStringSet("pending_local_ids", pendingLocalIds.map { it.toString() }.toSet())?.apply() }
    private fun readEvents(): JSONArray = try { JSONArray(storage?.getString("capture_events", "[]").orEmpty()) } catch (_: Exception) { JSONArray() }
    @Synchronized fun acknowledgedSequence(): Long = storage?.getLong("capture_ack", 0L) ?: 0L
    @Synchronized fun pendingEvents(): List<JSONObject> {
        val a = readEvents()
        return (0 until a.length()).map { a.getJSONObject(it) }
    }
    @Synchronized fun acknowledge(sequence: Long) {
        val prefs = storage ?: return
        val previous = prefs.getLong("capture_ack", 0L)
        if (sequence <= previous) return
        val ack = sequence
        val retained = JSONArray().apply { pendingEvents().filter { it.getLong("sequence") > ack }.forEach { put(it) } }
        prefs.edit().putLong("capture_ack", ack).putString("capture_events", retained.toString()).commit()
    }
    @Synchronized private fun recordNativeEvent(event: JSONObject) {
        val prefs = storage ?: return
        val next = prefs.getLong("capture_sequence", 0L) + 1
        event.put("sequence", next)
        val all = readEvents().put(event)
        if (prefs.edit().putLong("capture_sequence", next).putString("capture_events", all.toString()).commit()) nativeEvents.tryEmit(event)
    }
    @Synchronized fun add(value: PhoneNotification, forward: Boolean = true) {
        if (forward) {
            recordNativeEvent(JSONObject().put("type", "posted").put("key", value.key).put("packageName", value.appId)
                .put("appName", value.app).put("title", value.title).put("subtitle", value.subtitle).put("message", value.message).put("timeMs", value.timeMs))
        } else {
            pendingLocalIds.add(value.id)
            mutable.value = (listOf(value) + mutable.value.filterNot { it.id == value.id }).take(12)
            pendingLocalIds.retainAll(mutable.value.map { it.id }.toSet()); persist()
        }
    }
    @Synchronized fun removedBySystem(key: String, packageName: String) { recordNativeEvent(JSONObject().put("type", "removed").put("key", key)
        .put("packageName", packageName).put("appName", packageName).put("title", "").put("subtitle", "").put("message", "").put("timeMs", System.currentTimeMillis())) }
    @Synchronized fun remove(key: String) { mutable.value = mutable.value.filterNot { it.key == key }; persist() }
    @Synchronized fun removeId(id: Long) { pendingLocalIds.remove(id); mutable.value = mutable.value.filterNot { it.id == id }; persist() }
    @Synchronized fun restorationJson(): JSONObject = JSONObject().put("lastNotificationId", ids.get()).put("recentNotifications", JSONArray().apply {
        mutable.value.forEach { put(JSONObject().put("id", it.id).put("timeMs", it.timeMs).put("appName", it.app).put("title", it.title).put("subtitle", it.subtitle).put("message", it.message)) }
    })
    @Synchronized fun syncSdkRecords(records: List<PhoneNotification>, lastId: Long) {
        val seen = records.map { it.id }.toSet()
        val changedPending = pendingLocalIds.removeAll(seen)
        val updated = (records + mutable.value.filter { it.id in pendingLocalIds && it.id !in seen }).take(12)
        val beforeId = ids.get()
        ids.updateAndGet { maxOf(it, lastId) }
        if (updated != mutable.value) { mutable.value = updated; persist() }
        else if (changedPending || ids.get() != beforeId) persist()
    }
    @Synchronized fun clear() { pendingLocalIds.clear(); mutable.value = emptyList(); persist() }
}
private fun eventKey(sbn: StatusBarNotification) = sbn.key ?: "${sbn.packageName}:${sbn.id}"

class EvenNotificationListener : NotificationListenerService() {
    override fun onCreate() {
        super.onCreate(); NotificationCapture.initialize(this)
        NotificationCapture.enabled = getSharedPreferences("notifications", MODE_PRIVATE).getBoolean("native_capture_enabled", false)
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (NotificationCapture.enabled && sbn != null) NotificationCapture.removedBySystem(eventKey(sbn), sbn.packageName)
    }
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (!NotificationCapture.enabled || sbn == null) return
        val notification = sbn.notification ?: return
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = notification.extras ?: return
        val title = (extras.getCharSequence(Notification.EXTRA_TITLE_BIG) ?: extras.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty().trim()
        // An inbox notification keeps its messages only in the lines.
        val text = listOf(
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n"),
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        ).firstOrNull { !it.isNullOrBlank() }.orEmpty().trim()
        if (title.isBlank() && text.isBlank()) return
        val subtitle = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty().trim()
        val app = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() } catch (_: Exception) { sbn.packageName }
        NotificationCapture.add(PhoneNotification(eventKey(sbn), app, title, text, sbn.packageName, NotificationCapture.nextId(), sbn.postTime, subtitle))
    }
}
