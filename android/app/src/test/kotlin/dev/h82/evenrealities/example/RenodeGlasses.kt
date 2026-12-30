package dev.h82.evenrealities.example

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import java.net.HttpURLConnection
import java.net.URL

/** Real G2 firmware in a private Renode session, seen from a mounted Activity and from outside the app. */
internal class RenodeGlasses private constructor(private val app: ComposeTestRule, private val url: String, private val token: String) {
    private fun control(method: String, params: JSONObject = JSONObject()): String {
        val connection = URL(url.trimEnd('/') + "/command").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"; connection.connectTimeout = 10_000; connection.readTimeout = 60_000; connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $token"); connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(JSONObject().put("method", method).put("params", params).toString().toByteArray()) }
            check(connection.responseCode in 200..299) { "Firmware control failed" }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally { connection.disconnect() }
    }

    private fun inject(kind: String, payload: JSONObject) {
        control("inject", JSONObject().put("device", "g2").put("kind", kind).put("payload", payload))
    }

    private fun events(since: Long): List<JSONObject> =
        JSONArray(control("events", JSONObject().put("since", since).put("limit", 100_000))).let { all -> (0 until all.length()).map(all::getJSONObject) }

    fun lastEvent(): Long = events(0).maxOfOrNull { it.optLong("seq") } ?: 0
    fun sayHeyEven() = inject("hey_even", JSONObject())

    /** Queues a tone on the left microphone. The microphone reads silence when the queue is empty. */
    fun speak(milliseconds: Int) {
        val samples = JSONArray(); repeat(milliseconds * 4) { samples.put(0).put(36).put(0).put(220) }
        inject("mic_pcm", JSONObject().put("lens", "left").put("path", "i2s0").put("format", "pcm16le").put("clear", true).put("data", samples))
    }

    fun microphonePackets(since: Long): Int = events(since).count { event ->
        val data = event.optJSONObject("data")
        event.optString("kind") == "wire_out" && data?.optString("peer") == "g2_l" && data.optString("characteristic").endsWith("6402", true)
    }

    /** How many wakes the firmware refused, as it does while it still closes an earlier Even AI page. */
    fun ignoredWakes(since: Long): Int =
        events(since).count { it.optJSONObject("data")?.optString("line").orEmpty().contains("ignore EvenAI wakeup") }

    /** How many Even AI settings the firmware has applied. */
    fun questionSettings(since: Long): Int =
        events(since).count { it.optJSONObject("data")?.optString("line").orEmpty().contains("app rx cmd=10 ") }

    fun waitTag(tag: String, text: String? = null) {
        app.waitUntil(timeoutMillis = 120_000) {
            if (tag.startsWith("action-devices-") || tag.startsWith("phase-")) {
                try { app.onNodeWithTag("screen-/more/devices").performScrollToNode(hasTestTag(tag)) } catch (_: AssertionError) { }
            }
            val nodes = app.onAllNodesWithTag(tag).fetchSemanticsNodes()
            nodes.size == 1 && !nodes.single().config.contains(SemanticsProperties.Disabled) &&
                (text == null || nodes.single().config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true)
        }
    }

    fun connect() {
        waitTag("home-devices"); app.onNodeWithTag("home-devices").performClick()
        waitTag("connection-kind", "Firmware emulator")
        app.onNodeWithTag("action-devices-start-scan").performClick()
        for (suffix in listOf("g2", "g2-left")) {
            val tag = "action-devices-connect-$suffix"
            waitTag(tag); app.onNodeWithTag("screen-/more/devices").performScrollToNode(hasTestTag(tag)); app.onNodeWithTag(tag).performClick()
        }
        waitTag("phase-G2_RIGHT", "READY"); waitTag("phase-G2_LEFT", "READY")
    }

    companion object {
        /** Skips the test unless even-test-host runs and its addresses are in the environment. */
        fun required(app: ComposeTestRule): RenodeGlasses {
            val values = listOf("EVEN_EMULATOR_WS_URL", "EVEN_EMULATOR_TOKEN", "EVEN_TEST_PRIVATE_CONTROL_URL", "EVEN_TEST_PRIVATE_CONTROL_TOKEN").map { System.getenv(it).orEmpty() }
            assumeTrue("Explicit private Renode fixture not configured", values.all { it.isNotBlank() })
            return RenodeGlasses(app, values[2], values[3])
        }
    }
}
