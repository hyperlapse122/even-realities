package dev.h82.evenrealities.example

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WhitelistDraftTest {
    @Test fun addTrimsAndDefaultsNameAndIgnoresDuplicates() {
        val values = WhitelistDraft.add(emptyList(), "  app.id  ", "  ")
        assertEquals(listOf("app.id" to "app.id"), values)
        assertEquals(values, WhitelistDraft.add(values, "app.id", "different"))
        assertThrows(IllegalArgumentException::class.java) { WhitelistDraft.add(values, " ", "App") }
        assertThrows(IllegalArgumentException::class.java) { WhitelistDraft.add((0..59).map { "$it" to "$it" }, "new", "New") }
    }
    @Test fun requestPreservesSelectionAndOptionsForSharedSdk() {
        val json = JSONObject(WhitelistDraft.request(listOf("app.id" to "App")))
        assertEquals("app.id", json.getJSONArray("apps").getJSONObject(0).getString("id"))
        assertEquals("App", json.getJSONArray("apps").getJSONObject(0).getString("name"))
        listOf("calendar", "call", "message", "iosMail", "enabled").forEach { assertTrue(json.getBoolean(it)) }
        assertEquals(6, WhitelistDraft.defaults.size)
    }
}
