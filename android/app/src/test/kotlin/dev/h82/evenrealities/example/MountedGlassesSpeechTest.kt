package dev.h82.evenrealities.example

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Explicit opt-in: real mounted Activity and Renode G2, with a test inference provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class MountedGlassesSpeechTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun control(url: String, token: String, method: String, params: JSONObject = JSONObject()): String {
        val connection = URL(url.trimEnd('/') + "/command").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"; connection.connectTimeout = 10_000; connection.readTimeout = 60_000; connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $token"); connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(JSONObject().put("method", method).put("params", params).toString().toByteArray()) }
            check(connection.responseCode in 200..299) { "Firmware control failed" }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally { connection.disconnect() }
    }
    private fun waitTag(tag: String, text: String? = null) {
        app.waitUntil(timeoutMillis = 120_000) {
            if (tag.startsWith("action-devices-") || tag.startsWith("phase-")) {
                try { app.onNodeWithTag("screen-/more/devices").performScrollToNode(hasTestTag(tag)) } catch (_: AssertionError) { }
            }
            val nodes = app.onAllNodesWithTag(tag).fetchSemanticsNodes()
            nodes.size == 1 && !nodes.single().config.contains(SemanticsProperties.Disabled) &&
                (text == null || nodes.single().config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true)
        }
    }
    @Test fun mountedActivityCapturesFirmwarePcmAndCallsConfiguredProvider() {
        val bridge = System.getenv("EVEN_EMULATOR_WS_URL"); val bridgeToken = System.getenv("EVEN_EMULATOR_TOKEN")
        val controlUrl = System.getenv("EVEN_TEST_PRIVATE_CONTROL_URL"); val controlToken = System.getenv("EVEN_TEST_PRIVATE_CONTROL_TOKEN")
        assumeTrue("Explicit private Renode fixture not configured", listOf(bridge, bridgeToken, controlUrl, controlToken).all { !it.isNullOrBlank() })
        MockWebServer().use { provider ->
            provider.enqueue(MockResponse().setBody("{\"text\":\"recognized firmware speech\"}")); provider.start()
            app.activity.getSharedPreferences("inference", android.content.Context.MODE_PRIVATE).edit()
                .putBoolean("hostEnabled", true).putString("endpoint", provider.url("/").toString()).commit()
            waitTag("home-devices"); app.onNodeWithTag("home-devices").performClick()
            waitTag("connection-kind", "Firmware emulator")
            app.onNodeWithTag("action-devices-start-scan").performClick()
            for (suffix in listOf("g2", "g2-left")) {
                val tag = "action-devices-connect-$suffix"
                waitTag(tag); app.onNodeWithTag("screen-/more/devices").performScrollToNode(hasTestTag(tag)); app.onNodeWithTag(tag).performClick()
            }
            waitTag("phase-G2_RIGHT", "READY"); waitTag("phase-G2_LEFT", "READY")
            app.onNodeWithTag("tab-/").performClick(); waitTag("home-transcribe"); app.onNodeWithTag("home-transcribe").performClick()
            val before = JSONArray(control(requireNotNull(controlUrl), requireNotNull(controlToken), "events", JSONObject().put("limit", 100000)))
            val lastSeq = (0 until before.length()).maxOfOrNull { before.getJSONObject(it).optLong("seq") } ?: 0L
            val running = AtomicBoolean(true); val executor = Executors.newSingleThreadScheduledExecutor()
            val samples = JSONArray(); repeat(800) { samples.put(0).put(36).put(0).put(220) }
            val payload = JSONObject().put("lens", "left").put("path", "i2s0").put("format", "pcm16le").put("clear", true).put("data", samples)
            try {
                app.onNodeWithTag("screen-/apps/transcribe").performScrollToNode(hasText("Capture glasses speech and start"))
                app.onNodeWithText("Capture glasses speech and start").performClick()
                executor.scheduleWithFixedDelay({
                    if (running.get()) runCatching { control(requireNotNull(controlUrl), requireNotNull(controlToken), "inject", JSONObject().put("device", "g2").put("kind", "mic_pcm").put("payload", payload)) }
                }, 0, 1, TimeUnit.SECONDS)
                app.waitUntil(timeoutMillis = 90_000) { provider.requestCount > 0 }
                val request = provider.takeRequest(1, TimeUnit.SECONDS)
                assertNotNull("Host provider did not receive firmware audio", request)
                assertEquals("/transcribe", request!!.path)
                assertTrue(JSONObject(request.body.readUtf8()).getString("pcm").isNotBlank())
                app.waitUntil(timeoutMillis = 90_000) { app.onAllNodesWithText("Recognized by the host provider; request queued. Await device events.").fetchSemanticsNodes().isNotEmpty() }
                val events = JSONArray(control(requireNotNull(controlUrl), requireNotNull(controlToken), "events", JSONObject().put("since", lastSeq).put("limit", 100000)))
                assertTrue("No firmware microphone notification", (0 until events.length()).any { index ->
                    val event = events.getJSONObject(index); val data = event.optJSONObject("data")
                    event.optString("kind") == "wire_out" && data?.optString("peer") == "g2_l" && data.optString("characteristic").endsWith("6402", true)
                })
            } finally { running.set(false); executor.shutdownNow() }
        }
    }
}
