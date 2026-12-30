package dev.h82.evenrealities.example

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NotificationRecordsTest {
    @Test fun persistsAtMostTwelveAndPreservesIdsWithoutInventingRecords() {
        val records = (1L..15L).map { PhoneNotification("key-$it", "App", "Title $it", "Body", "example.app", it, it + 100) }
        val restored = NotificationRecords.decode(NotificationRecords.encode(records))
        assertEquals(records.take(12), restored); assertTrue(NotificationRecords.decode("invalid").isEmpty())
    }
    @Test fun payloadPreservesSelectedAppAndDisplayPreferences() {
        val record = PhoneNotification("key", "Message", "Hi", "Body", "app.id", 4, 1000)
        val json = JSONObject(NotificationRecords.payload(record, true, false, 100, listOf("app.id" to "Message")))
        assertEquals("Sub", JSONObject(NotificationRecords.payload(record.copy(subtitle = "Sub"), true, false, 8)).getString("subtitle"))
        assertEquals(4L, json.getLong("id")); assertEquals("app.id", json.getString("appId")); assertTrue(json.getBoolean("emulator"))
        assertFalse(json.getBoolean("autoDisplay")); assertEquals(30, json.getInt("durationSec")); assertEquals("app.id", json.getJSONArray("apps").getJSONObject(0).getString("id"))
    }
}
