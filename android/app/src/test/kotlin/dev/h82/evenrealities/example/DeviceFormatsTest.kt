package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class DeviceFormatsTest {
    @get:Rule val app = createComposeRule()
    private val reported = mutableStateOf<Map<String, ULong?>>(emptyMap())
    private val acknowledged = mutableStateOf(false)
    private val ready = mutableStateOf(true)
    private val writes = mutableListOf<Pair<String, JSONObject>>()

    private fun mount() {
        app.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    FormatEditor(ready.value, reported.value, null, null, acknowledged.value) { action, payload ->
                        writes += action to payload
                    }
                }
            }
        }
    }

    private fun control(id: String) = app.onNodeWithTag("action-settings-g2-$id")
    private fun choose(name: String, code: Int, label: String) {
        app.onNodeWithTag("settings-$name").performScrollTo().performClick()
        app.onNodeWithTag("settings-$name-$code").assertTextEquals(label).performClick()
    }

    @Test fun noWriteUntilAnExplicitConfirmationAndNoDefaultForMissingFormats() {
        mount()
        control("apply-language").assertIsNotEnabled()
        control("set-universe").assertIsNotEnabled()
        choose("language", 8, "한국어")
        choose("dashboard-autoclose", 65365, "Never")
        choose("unit", 1, "Imperial")
        choose("distance", 1, "Miles")
        choose("time", 1, "12-hour")
        choose("date", 2, "DD/MM/YYYY")
        control("set-universe").assertIsNotEnabled()
        choose("temperature", 2, "Fahrenheit (°F)")
        assertTrue(writes.isEmpty())
        control("apply-language").performScrollTo().performClick()
        control("set-dashboard-auto-close").performScrollTo().performClick()
        control("set-universe").performScrollTo().performClick()
        assertEquals(listOf("action.glassapps.g2-set-language-index",
            "action.glassapps.g2-set-dashboard-auto-close", "action.settings.g2-set-universe"), writes.map { it.first })
        assertEquals(8, writes[0].second.getInt("index"))
        assertEquals(65365, writes[1].second.getInt("value"))
        assertEquals(listOf(1, 1, 1, 2, 2), codes(writes[2].second))
        control("apply-language").assertIsNotEnabled()
        control("set-dashboard-auto-close").assertIsNotEnabled()
    }

    private fun codes(payload: JSONObject) = listOf("unitFormat", "distanceUnit", "timeFormat", "dateFormat",
        "temperatureUnit").map { payload.getInt(it) }

    @Test fun partialDraftTracksAcknowledgedFieldsAndPreservesOtherFirmwareCodes() {
        reported.value = mapOf("unit" to 44uL, "distance" to 45uL, "time" to 1uL, "date" to 46uL, "temperature" to 2uL)
        mount()
        app.onNodeWithText("Firmware code 44").assertExists()
        choose("time", 0, "24-hour")
        control("set-universe").performScrollTo().performClick()
        assertEquals(listOf(44, 45, 0, 46, 2), codes(writes.single().second))
        choose("unit", 1, "Imperial")
        app.runOnIdle { acknowledged.value = true; reported.value = reported.value + ("time" to 0uL) }
        app.waitForIdle()
        app.runOnIdle { reported.value = reported.value + ("time" to 1uL) }
        control("set-universe").performClick()
        assertEquals(listOf(1, 45, 1, 46, 2), codes(writes.last().second))
    }

    @Test fun manualCodesRequireIntegerBytesAndAnActiveRightLens() {
        mount()
        for (text in listOf("", "1.5", "-1", "256", "abc", " 1", "０", "0", "255")) {
            app.onNodeWithTag("settings-language-input").performScrollTo().performTextReplacement(text)
            if (text in setOf("0", "255")) control("set-language-index").assertIsEnabled()
            else control("set-language-index").assertIsNotEnabled()
        }
        assertTrue(writes.isEmpty())
        app.runOnIdle { ready.value = false }
        control("set-language-index").assertIsNotEnabled()
        app.runOnIdle { ready.value = true }
        control("set-language-index").performScrollTo().performClick()
        assertEquals(255, writes.single().second.getInt("index"))
        control("set-language-index").assertIsNotEnabled()
    }
}
