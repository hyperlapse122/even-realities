package dev.h82.evenrealities.example

import android.content.Context
import dev.h82.evenrealities.bindings.AppDocument
import dev.h82.evenrealities.bindings.AppStorage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolsValuesTest {
    @get:Rule val folder = TemporaryFolder()
    private val choices = ToolsValues(NotificationPrefs(false, false, 12, true, true), listOf("app.id" to "App"), true,
        MockWeather("Busan", -3, "Snow", 7), listOf(MockEvent("Review", "09:00", "Room")), Translation("ko", "안녕"))

    private fun <T> open(directory: File, legacy: () -> ToolsValues? = { null }, use: (LocalDocumentStore) -> T): T =
        AppStorage(directory.absolutePath).use { use(LocalDocumentStore(Result.success(it), AppDocument.TOOLS_SETTINGS, legacyTools = legacy)) }

    @Test fun everyToolChoiceSurvivesAReopenBesideTheNotes() {
        val directory = folder.newFolder()
        open(directory) { assertEquals("Saved tools: nothing saved yet, showing defaults", storageText(it.state.value))
            assertNotNull(it.addNote("Kept", "body")); assertTrue(it.updateTools { choices }) }
        open(directory) {
            assertEquals(choices, it.state.value.tools); assertEquals("Kept", it.state.value.notes.single().title)
            assertEquals("Saved tools: loaded", storageText(it.state.value))
        }
        assertEquals(1, JSONObject(directory.resolve("tools_settings.json").readText()).getInt("version"))
    }

    @Test fun damagedStorageShowsDefaultsReportsItAndStaysOnDisk() {
        val directory = folder.newFolder(); val file = directory.resolve("tools_settings.json")
        for (raw in listOf("{broken", """{"version":2}""")) {
            file.writeText(raw)
            open(directory) {
                assertEquals(DocumentStatus.CORRUPT, it.state.value.status); assertEquals(ToolsValues(), it.state.value.tools)
                assertTrue(storageText(it.state.value).contains("damaged"))
                assertFalse(it.updateTools { choices }); assertEquals("applies until the app closes", choices, it.state.value.tools)
                assertEquals(raw, file.readText())
            }
        }
    }

    @Test fun aFailedReadOrWriteIsReportedWithItsCause() {
        val unreadable = folder.newFolder()
        assertTrue(unreadable.resolve("tools_settings.json").mkdir())
        open(unreadable) {
            assertEquals(DocumentStatus.ERROR, it.state.value.status)
            assertTrue(it.state.value.error.orEmpty().startsWith("Reading tools_settings.json failed: "))
        }
        val readOnly = folder.newFolder()
        open(readOnly) {
            assertTrue(readOnly.setWritable(false))
            try {
                assertNull(it.addNote("Note", "Body"))
                assertFalse(it.updateTools { choices })
            } finally { readOnly.setWritable(true) }
            assertEquals(DocumentStatus.ERROR, it.state.value.status)
            assertTrue(it.state.value.error.orEmpty().startsWith("Writing tools_settings.json failed: "))
            assertEquals("applies until the app closes", choices, it.state.value.tools)
            assertNotNull("a later write works again", it.addNote("Note", "Body"))
            assertEquals(DocumentStatus.LOADED, it.state.value.status)
        }
    }

    @Test fun aBadSectionFallsBackAlone() {
        val json = JSONObject("""{"notificationPrefs":{"enabled":false,"durationSec":99,"autoDisplay":"yes"},"weather":{"city":3},
            "whitelistApps":[{"id":" a ","name":" "},{"name":"no id"},7],"events":[{"title":"T","time":"1","location":"L"},{"title":"T"}],"lastTranslation":{"target":"ko"}}""")
        val value = decodeTools(json, ToolsValues())
        assertEquals(NotificationPrefs(enabled = false, durationSec = 30), value.prefs); assertEquals(MockTools.weather(), value.weather)
        assertEquals(listOf("a" to "a"), value.whitelist); assertEquals(listOf(MockEvent("T", "1", "L")), value.events); assertNull(value.translation)
    }

    @Test fun earlierPreferencesMoveIntoTheDocumentOnce() {
        val context = RuntimeEnvironment.getApplication()
        assertNull(legacyToolsValues(context))
        context.getSharedPreferences("notifications", Context.MODE_PRIVATE).edit().putBoolean("sendEnabled", false).putInt("duration", 20).commit()
        context.getSharedPreferences("mock_tools", Context.MODE_PRIVATE).edit().putString("whitelist", """[{"id":"app.id","name":"App"}]""")
            .putString("weather", "not json").putString("language", "ja").putString("translation", "こんにちは").commit()
        val directory = folder.newFolder(); val legacy = { legacyToolsValues(context) }
        open(directory, legacy) {
            val tools = it.state.value.tools
            assertEquals(NotificationPrefs(enabled = false, durationSec = 20), tools.prefs); assertEquals(listOf("app.id" to "App"), tools.whitelist)
            assertEquals(MockTools.weather(), tools.weather); assertEquals(Translation("ja", "こんにちは"), tools.translation)
            assertTrue(it.updateTools { value -> value.copy(whitelist = emptyList(), translation = null) })
        }
        open(directory, legacy) { assertEquals(emptyList<Pair<String, String>>(), it.state.value.tools.whitelist); assertNull(it.state.value.tools.translation) }
    }
}
