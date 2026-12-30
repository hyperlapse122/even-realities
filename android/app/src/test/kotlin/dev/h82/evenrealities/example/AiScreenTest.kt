package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import dev.h82.evenrealities.bindings.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The original action inventory. Gradle runs tests from the module directory. */
internal fun originalActions(tab: String): List<String> {
    val actions = JSONObject(File("../../docs/migration/parity/actions.json").readText()).getJSONArray("actions")
    return (0 until actions.length()).map(actions::getJSONObject).filter { it.getString("tab") == tab }.map { it.getString("id") }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class AiScreenTest {
    @get:Rule val app = createAndroidComposeRule<ComponentActivity>()
    private fun mount(content: @Composable () -> Unit) = app.setContent {
        MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } }
    }
    private fun questions() = AiQuestions(AiMonitor(ConversationHistory({})), CoroutineScope(Dispatchers.Main), null,
        InferencePreferences(app.activity.getSharedPreferences("inference", android.content.Context.MODE_PRIVATE)))
    private fun snapshot(vararg ready: DeviceRole) = CompanionSession().use { it.snapshot() }.let { value ->
        value.copy(links = value.links.map { if (it.role in ready) it.copy(phase = LinkPhase.READY) else it })
    }

    @Test fun theTalkScreenShowsEveryAiAction() {
        val questions = questions()
        mount { TalkPanel(null, false, questions) }
        // A skill is needed for its own controls, and the demo skills keep one tag each.
        val tags = originalActions("ai").map { it.replace('.', '-') }
        assertEquals(18, tags.size)
        for (tag in tags) {
            val nodes = app.onAllNodes(SemanticsMatcher("tag starts with $tag") {
                it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }.let { value -> value == tag || value?.matches(Regex("$tag-\\d+")) == true }
            }).fetchSemanticsNodes()
            assertTrue("missing $tag", nodes.isNotEmpty())
        }
    }

    @Test fun aDisconnectedScreenExplainsWhyAudioIsOff() {
        val questions = questions()
        mount { TalkPanel(null, false, questions) }
        app.onNodeWithTag("glasses-audio-unavailable").assertTextContains("right lens", substring = true)
        app.onNodeWithTag("action-ai-g2-audio-start").assertIsNotEnabled()
        app.onNodeWithTag("ai-ask-glasses").assertIsNotEnabled()
        app.onNodeWithTag("ai-ask-glasses-reason").assertTextContains("right lens", substring = true)
        app.onNodeWithTag("ai-host-enabled").assertIsOff()
    }

    @Test fun unavailableGlassesAudioHasAReasonForEveryCause() {
        fun reason(value: SessionSnapshot?, transport: Boolean = true, decoder: Boolean = true) = glassesAudioUnavailable(value, transport, decoder)
        val both = snapshot(DeviceRole.G2_RIGHT, DeviceRole.G2_LEFT)
        assertTrue("right lens" in reason(null).orEmpty())
        assertTrue("left lens" in reason(snapshot(DeviceRole.G2_RIGHT)).orEmpty())
        assertTrue("does not support" in reason(both, transport = false).orEmpty())
        assertTrue("decoder is unavailable" in reason(both, decoder = false).orEmpty())
        assertNull(reason(both))
        assertTrue(lc3DecoderSupported)
    }

    @Test fun phoneMicrophoneIsOfferedOnlyWhenThePhoneHasOne() {
        val gate = object : MicPermissionGate {
            override suspend fun current() = MicPermission.DENIED
            override suspend fun request() = error("A final denial must not prompt again")
        }
        val scope = CoroutineScope(Dispatchers.Main)
        val missing = PhoneMicrophone(scope, { error("unused") }, permission = gate, supported = false)
        val present = PhoneMicrophone(scope, { error("unused") }, permission = gate)
        var shown by androidx.compose.runtime.mutableStateOf(missing)
        mount { androidx.compose.runtime.key(shown) { PhoneMicPanel(shown) } }
        app.onNodeWithTag("phone-mic-record").assertIsNotEnabled()
        app.onNodeWithTag("phone-mic-unavailable").assertTextContains("no recorded sample", substring = true)
        shown = present; app.waitForIdle()
        app.onNodeWithTag("phone-mic-unavailable").assertDoesNotExist()
        app.onNodeWithTag("phone-mic-record").assertIsEnabled().performClick()
        app.waitUntil(5_000) { app.onAllNodesWithTag("phone-mic-settings").fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithTag("phone-mic-error").assertTextContains("permission was denied", substring = true)
    }

    @Test fun historySelectionKeepsNeighbouring64BitIdentifiersApart() {
        fun record(id: Long, text: String) = """{"direction":1,"record":{"createdAtUtcS":1700000000,"ask":{"id":9007199254740993,"text":"$text"},"reply":{"id":$id,"text":"Answer"}}}"""
        val items = listOf(record(9007199254740995, "Question"), record(9007199254740996, "Neighbour"))
        assertEquals(setOf(9007199254740995, 9007199254740996), aiHistoryRecords(items).map { it.stableId }.toSet())
        mount { AiHistory(items) }
        app.onNodeWithTag("ai-history-select-hint").assertExists(); app.onNodeWithTag("ai-history-selected").assertDoesNotExist()
        app.onNodeWithTag("ai-history-record-9007199254740995").performScrollTo().performClick()
        app.onNodeWithTag("ai-history-selected").assert(hasAnyDescendant(hasText("9007199254740995", substring = true)))
            .assert(hasAnyDescendant(hasText("Question"))).assert(hasAnyDescendant(hasText("Neighbour")).not())
    }

    @Test fun idleStateHasNoWorkAndNoInventedAudio() {
        val mic = JSONObject(CompanionSession().use { it.evenAiSnapshot() }).getJSONObject("mic")
        for (key in listOf("armed", "streaming", "pending", "capturing", "captureReady")) assertFalse(key, mic.getBoolean(key))
        assertTrue(mic.isNull("captureSource"))
        assertEquals(MicStats(), GlassesMicCapture().snapshot())
        assertEquals(PhoneMicState(), PhoneMicState(supported = true, permission = null, running = false, starting = false, chunks = 0, totalBytes = 0, retainedBytes = 0))
        val questions = questions()
        assertFalse(questions.running); assertEquals("", questions.answer); assertFalse(questions.monitor.view.active)
    }
}
