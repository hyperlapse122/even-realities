package dev.h82.evenrealities.example

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.h82.evenrealities.bindings.mockConversateSummary
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class GlassesSpeechPanelTest {
    @get:Rule val app = createAndroidComposeRule<ComponentActivity>()
    private val server = MockWebServer()
    private val sent = CopyOnWriteArrayList<Pair<String, JSONObject>>()
    private var captures = 0
    private var captureFailure: String? = null
    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()
    private fun reply(text: String) { server.enqueue(MockResponse().setBody(JSONObject().put("text", text).toString())) }
    private fun unavailable() { server.enqueue(MockResponse().setResponseCode(503).setBody("""{"code":"ERR_MODEL_UNAVAILABLE"}""")) }
    private fun mount(mode: SpeechMode, unavailable: String? = null, host: Boolean = true) = app.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
        GlassesSpeechPanel(mode, true, transcribeControls(true, false, "IDLE"), unavailable, { if (host) HostInference(server.url("/").toString()) else null }, {
            captures++; captureFailure?.let { throw IllegalStateException(it) }; byteArrayOf(captures.toByte(), 0)
        }) { action, body -> sent += action to body }
    } } }
    private fun press(tag: String) = app.onNodeWithTag(tag).performScrollTo().performClick()
    private fun status(text: String) = app.waitUntil(5_000) { app.onAllNodes(hasTestTag("speech-status") and hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun request() = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).let { it.path to JSONObject(it.body.readUtf8()) }

    @Test fun failedRecognitionNamesTheCauseThenOffersTheDemoAndRetry() {
        mount(SpeechMode.TRANSCRIBE)
        captureFailure = "Recognizer unavailable."
        press("speech-capture"); status("Recognizer unavailable."); assertTrue(sent.isEmpty())
        press("speech-demo"); status("demo"); press("action-glassapps-g2-transcribe-start"); app.waitUntil(5_000) { sent.size == 1 }
        assertEquals(SPEECH_DEMO[SpeechMode.TRANSCRIBE], sent[0].second.getString("text"))
        assertEquals(1, captures); assertEquals(0, server.requestCount)
        captureFailure = null; reply("Recognized speech"); press("speech-capture"); status("Host result queued")
        assertEquals("Recognized speech", sent[1].second.getString("text")); assertEquals(2, captures)
    }

    @Test fun conversationSendsDecodedAudioThenTheHostSummary() {
        reply("Local speech"); reply("Real summary"); mount(SpeechMode.CONVERSATE)
        press("speech-capture"); status("Host result queued")
        assertEquals("/transcribe" to "AQA=", request().let { it.first to it.second.getString("pcm") })
        assertEquals("/generate" to "Local speech", request().let { it.first to it.second.getString("text") })
        val (action, body) = sent.single()
        assertEquals("g2-conversate-start", action); assertEquals("Local speech", body.getString("text")); assertEquals("Real summary", body.getString("summary"))
    }

    @Test fun theConversationDemoAsksTheSdkForItsTaggedSample() {
        mount(SpeechMode.CONVERSATE)
        press("conversate-demo-recovery"); app.waitUntil(5_000) { sent.size == 1 }
        val (action, body) = sent.single()
        assertEquals("g2-conversate-start", action); assertTrue(body.getBoolean("demo")); assertFalse(body.has("text"))
        assertEquals(0, captures); assertEquals(0, server.requestCount)
    }

    @Test fun anUnavailableModelKeepsTheSuppliedTranscriptAndLabelsTheMockSummary() {
        unavailable(); mount(SpeechMode.CONVERSATE)
        app.onNodeWithTag("speech-transcript").performScrollTo().performTextInput("Meet at the station")
        press("speech-summarize"); status("Mock summary")
        val body = sent.single().second
        assertEquals("Meet at the station", body.getString("text")); assertEquals(mockConversateSummary(listOf("Meet at the station")), body.getString("summary"))
        app.onNodeWithTag("speech-transcript").assertTextContains("Meet at the station"); assertEquals(0, captures)
    }

    @Test fun otherSummaryFailuresSendNothingAndKeepTheDraft() {
        server.enqueue(MockResponse().setResponseCode(503)); mount(SpeechMode.CONVERSATE)
        app.onNodeWithTag("speech-transcript").performScrollTo().performTextInput("Meet at the station")
        press("speech-summarize"); status("503"); assertTrue(sent.isEmpty())
        app.onNodeWithTag("speech-transcript").assertTextContains("Meet at the station")
    }

    @Test fun missingCaptureOrHostIsExplainedBeforeAnyAudioIsTaken() {
        mount(SpeechMode.TRANSCRIBE, host = false)
        press("speech-capture"); status("Enable the host inference bridge"); assertEquals(0, captures)
    }

    @Test fun unavailableGlassesAudioDisablesCaptureWithTheReason() {
        mount(SpeechMode.TRANSCRIBE, "Connect the left lens to use the glasses microphone.")
        app.onNodeWithTag("speech-capture").assertIsNotEnabled(); app.onNodeWithTag("speech-unavailable").assertTextContains("left lens", substring = true)
        app.onNodeWithTag("speech-demo").assertIsEnabled()
    }
}
