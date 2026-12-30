package dev.h82.evenrealities.example

import org.junit.Assert.*
import org.junit.Test

class QuicklistPayloadTest {
    @Test fun cacheDistinguishesMissingOrFailedStorageFromAnExplicitEmptyList() {
        for (state in listOf(DocumentStatus.MISSING, DocumentStatus.ERROR, DocumentStatus.CORRUPT)) {
            assertNull(quicklistCachePayload(LocalDocumentState(status = state)))
        }
        val empty = LocalDocumentState(status = DocumentStatus.LOADED)
        assertEquals(0, org.json.JSONObject(quicklistCachePayload(empty)!!).getJSONArray("items").length())
        val saved = empty.copy(items = listOf(LocalQuickItem("some-uuid", "산책 ✓", true)))
        val row = org.json.JSONObject(quicklistCachePayload(saved)!!).getJSONArray("items").getJSONObject(0)
        assertEquals("산책 ✓", row.getString("title"))
        assertTrue(row.getBoolean("completed"))
        assertEquals(quicklistItemPayload("some-uuid", "산책 ✓", true, 0L).getLong("uid"), row.getLong("uid"))
        assertFalse(row.has("timestamp"))
        assertNull(quicklistCachePayload(saved.copy(error = "unavailable")))
    }

    @Test fun toggleCarriesStableUidStateIndexAndMillisecondTimestamp() {
        val timestamp = 1_700_000_000_123L
        val first = quicklistItemPayload("some-uuid", "Milk", false, timestamp)
        val toggled = quicklistItemPayload("some-uuid", "Milk", true, timestamp).put("index", 2)
        assertEquals(first.getLong("uid"), toggled.getLong("uid"))
        assertTrue(toggled.getLong("uid") in 0L..0xffff_ffffL)
        assertTrue(toggled.getBoolean("completed"))
        assertEquals(2, toggled.getInt("index"))
        assertEquals(timestamp, toggled.getLong("timestamp"))
        assertEquals("Milk", toggled.getString("title"))
    }
}
