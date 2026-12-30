package dev.h82.evenrealities.example

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** Questions spoken to real G2 firmware in Renode. Only the host inference server is a stand-in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class MountedGlassesQuestionTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val requests = CopyOnWriteArrayList<Pair<String, JSONObject>>()
    private val transcriptions get() = requests.filter { it.first == "/transcribe" }.map { Base64.getDecoder().decode(it.second.getString("pcm")) }

    private fun press(tag: String) {
        app.onNodeWithTag("screen-/ai").performScrollToNode(hasTestTag(tag)); app.onNodeWithTag(tag).performClick()
    }
    private fun status(text: String) = app.waitUntil(60_000) {
        runCatching { app.onNodeWithTag("screen-/ai").performScrollToNode(hasTestTag("ai-request-status")) }
        app.onAllNodes(hasTestTag("ai-request-status") and hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }
    private fun listen(test: (RenodeGlasses) -> Unit) {
        val glasses = RenodeGlasses.required(app)
        MockWebServer().use { host ->
            host.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request.path.orEmpty() to JSONObject(request.body.readUtf8())
                    return MockResponse().setBody(if (request.path == "/transcribe") """{"text":"What time is it?"}""" else """{"text":"It is noon."}""")
                }
            }
            host.start()
            app.activity.getSharedPreferences("inference", Context.MODE_PRIVATE).edit().putString("endpoint", host.url("/").toString()).commit()
            glasses.connect()
            app.onNodeWithTag("tab-/ai").performClick(); glasses.waitTag("ai-host-enabled")
            press("ai-host-enabled")
            val since = glasses.lastEvent()
            press("action-ai-g2-even-ai-set-voice-wake")
            app.waitUntil(60_000) { glasses.questionSettings(since) > 0 }
            test(glasses)
        }
    }
    /** The left microphone sends packets all the time while Even AI listens. */
    private fun hear(glasses: RenodeGlasses, packets: Int) {
        val since = glasses.lastEvent()
        app.waitUntil(20_000) { glasses.microphonePackets(since) >= packets }
    }

    /** Says "Hey Even" until the glasses listen. They ignore it while they close a session left by an earlier app run. */
    private fun wake(glasses: RenodeGlasses) {
        val since = glasses.lastEvent(); var said = 1
        glasses.sayHeyEven()
        app.waitUntil(30_000) {
            if (glasses.ignoredWakes(since) >= said) { said++; glasses.sayHeyEven() }
            glasses.microphonePackets(since) >= 30
        }
    }

    @Test fun oneSpokenQuestionIsSentAfterSilenceOnAnyScreen() = listen { glasses ->
        app.onNodeWithTag("tab-/").performClick()
        wake(glasses)
        assertTrue("silence was submitted", requests.isEmpty())
        glasses.speak(400)
        app.waitUntil(60_000) { requests.size == 2 }
        assertTrue(transcriptions.single().any { it.toInt() != 0 })
        assertEquals("/generate", requests[1].first); assertEquals("What time is it?", requests[1].second.getString("text"))
        hear(glasses, 30)
        assertEquals("one question was submitted more than once", 2, requests.size)
        app.onNodeWithTag("tab-/ai").performClick(); status("queued for glasses")
        app.onNodeWithTag("ai-last-answer").assertTextEquals("It is noon.")
    }

    @Test fun recentGlassesAudioIsAskedOnRequestAndQuietAudioIsRefused() = listen { glasses ->
        wake(glasses)
        press("ai-ask-glasses"); status("too quiet")
        assertTrue("quiet audio was submitted", requests.isEmpty())
        glasses.speak(5_000); hear(glasses, 10)
        press("ai-ask-glasses"); status("queued for glasses")
        assertEquals(listOf("/transcribe", "/generate"), requests.map { it.first })
        assertTrue(transcriptions.single().size >= 16_000)
    }
}
