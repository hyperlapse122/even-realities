package dev.h82.evenrealities.example

import android.app.Notification
import android.content.Context
import android.os.Process
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationListenerTest {
    private lateinit var listener: EvenNotificationListener

    @Before fun start() {
        // Each Robolectric test has its own preferences, but this object lives as long as the JVM.
        ReflectionHelpers.setField(NotificationCapture, "storage", null)
        listener = Robolectric.setupService(EvenNotificationListener::class.java)
        NotificationCapture.setCaptureEnabled(listener, NotificationCapture.claimController(), true)
    }

    @Suppress("DEPRECATION")
    private fun posted(id: Int, build: Notification.Builder.() -> Unit): StatusBarNotification {
        val notification = Notification.Builder(listener, "channel").setSmallIcon(1).apply(build).build()
        return StatusBarNotification("com.example.chat", "com.example.chat", id, null, 10_001, 1, 0, notification, Process.myUserHandle(), 1_700_000_000_000)
    }
    private fun events(): List<JSONObject> = NotificationCapture.pendingEvents()

    @Test fun capturesTheSubtitleAndThePostTime() {
        val sbn = posted(1) { setContentTitle(" Alex "); setContentText(" Short "); setSubText("Family") }
        listener.onNotificationPosted(sbn)
        val event = events().single()
        assertEquals(listOf("posted", sbn.key, "com.example.chat", "Alex", "Family", "Short"),
            listOf("type", "key", "packageName", "title", "subtitle", "message").map(event::getString))
        assertEquals(1_700_000_000_000, event.getLong("timeMs"))
    }

    @Test fun prefersExpandedTextThenInboxLinesThenShortText() {
        listener.onNotificationPosted(posted(1) { setContentTitle("A"); setContentText("short"); setStyle(Notification.BigTextStyle().bigText("expanded")) })
        listener.onNotificationPosted(posted(2) { setContentTitle("B"); setContentText("2 new"); setStyle(Notification.InboxStyle().addLine("first").addLine("second")) })
        listener.onNotificationPosted(posted(3) { setContentTitle("C"); setContentText("short") })
        assertEquals(listOf("expanded", "first\nsecond", "short"), events().map { it.getString("message") })
    }

    @Test fun ignoresGroupSummariesAndEmptyNotifications() {
        listener.onNotificationPosted(posted(1) { setContentTitle("Group"); setGroup("g"); setGroupSummary(true) })
        listener.onNotificationPosted(posted(2) { })
        listener.onNotificationPosted(null)
        assertTrue(events().isEmpty())
    }

    @Test fun reportsRemovalWithTheSameKeyAndStopsWhenCaptureIsOff() {
        val sbn = posted(1) { setContentTitle("A") }
        listener.onNotificationPosted(sbn); listener.onNotificationRemoved(sbn)
        val removed = events().last()
        assertEquals("removed", removed.getString("type")); assertEquals(sbn.key, removed.getString("key")); assertEquals("com.example.chat", removed.getString("packageName"))
        NotificationCapture.enabled = false
        listener.onNotificationPosted(sbn); listener.onNotificationRemoved(sbn)
        assertEquals(2, events().size)
    }

    @Test fun acknowledgedEventsLeaveTheQueueAndUnacknowledgedOnesStay() {
        repeat(3) { index -> listener.onNotificationPosted(posted(index) { setContentTitle("N$index") }) }
        NotificationCapture.acknowledge(events()[1].getLong("sequence"))
        assertEquals(listOf("N2"), events().map { it.getString("title") })
        assertNotNull(listener.getSharedPreferences("notification-records", Context.MODE_PRIVATE).getString("capture_events", null))
    }
}
