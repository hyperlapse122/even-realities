package dev.h82.evenrealities.example

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Explicit opt-in: real mounted Activity and Renode G2, with a test inference provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class MountedGlassesSpeechTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun mountedActivityCapturesFirmwarePcmAndCallsConfiguredProvider() {
        val glasses = RenodeGlasses.required(app)
        MockWebServer().use { provider ->
            provider.enqueue(MockResponse().setBody("{\"text\":\"recognized firmware speech\"}")); provider.start()
            app.activity.getSharedPreferences("inference", android.content.Context.MODE_PRIVATE).edit()
                .putBoolean("hostEnabled", true).putString("endpoint", provider.url("/").toString()).commit()
            glasses.connect()
            app.onNodeWithTag("tab-/").performClick(); glasses.waitTag("home-transcribe"); app.onNodeWithTag("home-transcribe").performClick()
            val lastSeq = glasses.lastEvent()
            val running = AtomicBoolean(true); val executor = Executors.newSingleThreadScheduledExecutor()
            try {
                app.onNodeWithTag("screen-/apps/transcribe").performScrollToNode(hasText("Capture glasses speech and start"))
                app.onNodeWithText("Capture glasses speech and start").performClick()
                executor.scheduleWithFixedDelay({
                    if (running.get()) runCatching { glasses.speak(200) }
                }, 0, 1, TimeUnit.SECONDS)
                app.waitUntil(timeoutMillis = 90_000) { provider.requestCount > 0 }
                val request = provider.takeRequest(1, TimeUnit.SECONDS)
                assertNotNull("Host provider did not receive firmware audio", request)
                assertEquals("/transcribe", request!!.path)
                assertTrue(JSONObject(request.body.readUtf8()).getString("pcm").isNotBlank())
                app.waitUntil(timeoutMillis = 90_000) { app.onAllNodesWithText("Host result queued. Await device events.").fetchSemanticsNodes().isNotEmpty() }
                assertTrue("No firmware microphone notification", glasses.microphonePackets(lastSeq) > 0)
            } finally { running.set(false); executor.shutdownNow() }
        }
    }
}
