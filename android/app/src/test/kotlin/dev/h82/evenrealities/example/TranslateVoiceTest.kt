package dev.h82.evenrealities.example

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class TranslateVoiceTest {
    @get:Rule val app = createAndroidComposeRule<ComponentActivity>()

    @Test fun glassesAudioIsRecognizedInTheSourceLanguageThenTranslated() = MockWebServer().use { server ->
        server.enqueue(MockResponse().setBody("""{"text":"Local speech"}"""))
        server.enqueue(MockResponse().setBody("""{"text":"Local speech in ja"}"""))
        server.start()
        val sent = CopyOnWriteArrayList<Pair<String, JSONObject>>()
        app.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
            TranslateContent(true, null, { HostInference(server.url("/").toString()) }, { byteArrayOf(1, 0) }) { action, body -> sent += action to body }
        } } }
        app.onNodeWithTag("action-glassapps-g2-translate-control").performScrollTo().performClick()
        app.waitUntil(5_000) { sent.size == 2 }
        val speech = server.takeRequest(); val translation = server.takeRequest()
        assertEquals("/transcribe", speech.path)
        JSONObject(speech.body.readUtf8()).let { assertEquals("AQA=", it.getString("pcm")); assertEquals("en", it.getString("language")) }
        assertEquals("/generate", translation.path)
        assertEquals("g2-translate-control", sent[0].first)
        assertEquals("g2-translate-send-result", sent[1].first)
        assertEquals("Local speech", sent[1].second.getString("source"))
        assertEquals("Local speech in ja", sent[1].second.getString("target"))
    }
}
