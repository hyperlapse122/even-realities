package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.CompanionSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The saved allowed apps reach a new session with its first event, and nothing is sent to the glasses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationRestoreTest {
    private fun begin(session: CompanionSession, saved: ToolsValues) =
        JSONObject(session.notificationHostEvent("begin", sessionStart(JSONObject(), saved, "dev.h82.example", 3, false).toString()))
    private fun apps(state: JSONObject) = state.getJSONArray("whitelistApps").let { list ->
        (0 until list.length()).map { list.getJSONObject(it).run { getString("id") to getString("name") } }
    }

    @Test fun savedAppsAndTheDisabledSwitchStartTheSession() = CompanionSession().use { session ->
        val apps = listOf("com.kakao.talk" to "Renamed", "dev.notes" to "Notes")
        val state = begin(session, ToolsValues(whitelist = apps, whitelistDisabled = true))
        assertEquals(apps, apps(state)); assertTrue(state.getBoolean("whitelistDisabled"))
        assertTrue(session.drainEffects().isEmpty())
        val saved = begin(session, ToolsValues())
        assertEquals(ToolsValues().whitelist, apps(saved)); assertFalse(saved.getBoolean("whitelistDisabled"))
        assertEquals(emptyList<Pair<String, String>>(), apps(begin(session, ToolsValues(whitelist = emptyList()))))
    }
}
