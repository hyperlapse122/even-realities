package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import dev.h82.evenrealities.bindings.*
import kotlinx.coroutines.CompletableDeferred
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class GlassFeatureUiTest {
    @get:Rule val app = createComposeRule()
    private val sent = mutableListOf<Pair<String, JSONObject>>()
    private fun mount(content: @Composable () -> Unit) = app.setContent {
        MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } }
    }
    private fun shows(tag: String, value: String) = app.onNodeWithTag(tag).assert(hasText(value, substring = true))
    private fun press(tag: String) = app.onNodeWithTag(tag).performScrollTo().performClick()
    private fun <T> session(read: (CompanionSession) -> T): T = CompanionSession().use(read)

    @Test fun conversationShowsTheNewestTurnsTagsAndSummary() {
        val state = session { it.conversateSnapshot() }.copy(active = true, paused = true, turns = (1..7).map { "turn $it" },
            tags = (1..6).map { "tag$it" }, summary = "Agreed on Friday", summaryIsPreview = false)
        mount { ConversationReport(state) }
        shows("conversate-status", "Paused"); shows("conversate-turn-count", "7 turns")
        app.onNodeWithText("turn 1").assertDoesNotExist(); app.onNodeWithText("turn 2").assertExists(); app.onNodeWithText("turn 7").assertExists()
        shows("conversate-tags", "tag2, tag3, tag4, tag5, tag6"); shows("apps-conversate-summary", "Agreed on Friday")
    }

    @Test fun dashboardShowsGlassesStateAndUpload() {
        val status = session { it.glassesStatus() }.copy(dashboardState = "Notifications 3", dashboardAtMs = 1_700_000_000_000L,
            menuResponse = 7L, backgroundAppId = 4, foregroundAppId = 9, onboarding = "Event 2 param=1", onboardingError = 5)
        val layout = session { it.snapshot() }.dashboard.copy(progress = 40u, fileExists = true, fileSize = 4095u, hash = "abcdef", widgets = byteArrayOf(2, 0))
        mount { DashboardPanel(true, layout, status) { _, _ -> } }
        shows("dashboard-glasses-state", "Notifications 3"); shows("dashboard-last-sync", reportTime(1_700_000_000_000L))
        shows("dashboard-menu-response", "7"); shows("dashboard-sync-apps", "4 / 9")
        shows("dashboard-onboarding", "Event 2 param=1"); shows("dashboard-onboarding-error", "5")
        shows("dashboard-upload", "40%"); shows("dashboard-file-exists", "Present"); shows("dashboard-last-file", "4095 bytes · 2 fragments")
        shows("dashboard-hash", "abcdef"); shows("dashboard-order", "Schedule → News")
    }

    @Test fun dashboardSendsTheOriginalSetupAndWidgetRequests() {
        val layout = session { it.snapshot() }.dashboard.copy(widgets = byteArrayOf(2, 0))
        mount { DashboardPanel(true, layout, null) { action, body -> sent += action to body } }
        press("action-glassapps-g2-send-onboarding-touch")
        press("action-glassapps-g2-dashboard-ext-set-pos-right")
        press("action-glassapps-g2-dashboard-ext-toggle-widget-widget-7")
        press("dashboard-move-select-0"); press("action-glassapps-g2-dashboard-ext-move-widget-backward")
        press("action-glassapps-g2-dashboard-ext-set-user-ext-toggle-mini"); press("action-glassapps-g2-upload-dashboard-ext-layout")
        assertEquals(listOf("g2-send-onboarding", "g2-dashboard-ext-set-pos", "g2-dashboard-ext-toggle-widget", "g2-dashboard-ext-move-widget",
            "g2-dashboard-ext-set-user-ext", "g2-upload-dashboard-ext-layout"), sent.map { it.first })
        assertEquals(2, sent[0].second.getInt("processId")); assertEquals(5, sent[0].second.getInt("subProcessId"))
        assertEquals(2, sent[1].second.getInt("pos")); assertEquals(7, sent[2].second.getInt("seq"))
        assertEquals(0, sent[3].second.getInt("seq")); assertFalse(sent[3].second.getBoolean("forward"))
        assertEquals(false, sent[4].second.get("mini")); assertEquals(144, sent[4].second.getInt("layoutLength"))
        app.onNodeWithTag("apps-dashboard-user-ext-height").performScrollTo().performTextReplacement("145")
        app.onNodeWithTag("action-glassapps-g2-dashboard-ext-set-user-ext").assertIsNotEnabled()
    }

    @Test fun healthDeviceShowsCaseHealthFilesAndKeyWithoutInventingValues() {
        val case = GlassesCaseReport(battery = 81, chargeStatus = 1, lidStatus = 2, inCaseStatus = null, errorCode = null, atMs = 1_700_000_000_000L)
        val health = session { it.glassesStatus() }.health.copy(single = GlassesHealthMetric("Heart rate", "72", "70", null),
            sleepSegments = listOf(GlassesSleepSegment("Deep", 3661)), ringRelay = "steps 12")
        val setup = session { it.gomoreSetup() }.copy(phase = GoMoreSetupPhase.WAITING_FOR_KEY, keyStatus = 1u, keySource = GoMoreKeySource.LOCAL,
            keyPreview = "abcd…wxyz", systemSettings = "sw_type=2")
        mount {
            GlassesCaseStatus(case); GlassesHealthValues(health); GoMoreReport(setup)
            FileServiceStatus("""{"fileService":{"status":"Sent","lastFileName":"a.json","lastSize":12},"whitelistCrc":255,"whitelistStatus":"Same","whitelistDisabled":true}""")
        }
        shows("glasses-case-battery", "81%"); shows("glasses-case-lid", "2"); shows("glasses-case-in-case", NOT_REPORTED)
        app.onNodeWithText("72 · average 70").assertExists(); shows("sleep-segment-0", "1 h 1 min 1 s"); shows("glasses-ring-relay", "steps 12")
        shows("gomore-state", "The ring needs a key"); shows("gomore-key-report", "Key missing"); shows("gomore-key-preview", "abcd…wxyz")
        shows("gomore-active", "Not confirmed"); shows("ring-system-settings", "sw_type=2"); shows("ring-health-settings", "Not read")
        shows("file-service-status", "Sent"); shows("file-service-file", "a.json (12 bytes)"); shows("whitelist-crc", "0xff")
        shows("whitelist-status", "Same"); shows("whitelist-filter", "Off")
    }

    @Test fun missingCaseIsNotShownAsZero() {
        mount { GlassesCaseStatus(null); ActivityReport(emptyList()); SyntheticNights(listOf("2026-01-01 · score 80")) }
        app.onNodeWithTag("glasses-case-empty").assertExists()
        shows("health-latest-sport", NOT_REPORTED); shows("health-sleep-nights", "Not reported"); shows("health-demo-nights", "not measured")
    }

    @Test fun imageHubShowsMotionMenuReplyAndEvent() {
        val live = session { it.hubLiveReport() }.copy(motionEnabled = true, motion = HubMotion(0.5, -1.0, 9.8125, 1_700_000_000_000L),
            menu = HubMenu("Main", listOf("Note", "Quicklist")), lastEvent = "tap 1")
        val image = session { it.hubImageReport() }.copy(status = "Sent", lastAckField = 6u, lastAckCode = 0u)
        mount { HubReport(live, image) }
        shows("hub-image-status", "Sent"); shows("hub-last-ack", "field 6 · code 0"); shows("hub-motion", "On")
        shows("hub-motion-latest", "0.500, -1.000, 9.813"); shows("hub-motion-time", reportTime(1_700_000_000_000L))
        shows("hub-menu", "Open · Main"); shows("hub-menu-items", "Note, Quicklist"); shows("hub-last-event", "tap 1")
    }

    @Test fun quicklistShowsWhatTheGlassesSent() {
        val report = session { it.glassesStatus() }.quicklist.copy(status = "2 items", lastEvent = "Toggled 1", speech = "Buy milk", error = "Code 4")
        mount { QuicklistReport(report, session { it.snapshot() }.action) }
        shows("quicklist-result", "No list request yet"); shows("quicklist-status", "2 items"); shows("quicklist-event", "Toggled 1")
        shows("quicklist-speech", "Buy milk"); shows("quicklist-error", "Code 4")
    }

    @Test fun navigationSendsTheFirstInstruction() {
        mount { NavigationContent(true, null) { action, body -> sent += action to body } }
        app.onNodeWithTag("navigation-destination").performTextInput("Station")
        app.onNodeWithTag("apps-navigation-instruction-input").performTextReplacement("Turn left")
        press("action-glassapps-g2-navigation-start")
        assertEquals("Turn left", sent.single().second.getString("instruction")); assertEquals("Station", sent.single().second.getString("destination"))
    }

    private fun mountTranslate(host: HostInference?, capture: suspend () -> ByteArray = { error("No capture expected") }) =
        mount { TranslateContent(true, null, { host }, capture) { action, body -> sent += action to JSONObject(body.toString()) } }

    @Test fun translateControlsUseTheGlassesCodes() {
        mountTranslate(null)
        listOf("", "-3", "-4", "-2").forEach { press("action-glassapps-g2-translate-control$it"); app.waitForIdle() }
        press("action-glassapps-g2-translate-mode-switch-mode-1"); app.waitForIdle()
        assertEquals(listOf(1, 3, 4, 2), sent.take(4).map { it.second.getInt("command") })
        assertTrue(sent[0].second.getBoolean("demo")); assertEquals(1, sent.last().second.getInt("mode"))
    }

    @Test fun blankTranslationUsesTheHostWhenItIsOn() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"text":"こんにちは"}""")); server.start()
            mountTranslate(HostInference(server.url("/").toString()))
            app.onNodeWithTag("translate-source").performScrollTo().performTextInput("Hello")
            press("action-glassapps-g2-translate-send-result")
            app.waitUntil(5_000) { sent.isNotEmpty() }
            assertEquals("こんにちは", sent.single().second.getString("target"))
            assertTrue(JSONObject(server.takeRequest().body.readUtf8()).getString("instruction").contains("ja"))
        }
    }

    @Test fun hostFailureSendsNothingAndAnUnavailableModelIsLabelledAsASample() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(500))
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"code":"ERR_MODEL_UNAVAILABLE"}""")); server.start()
            mountTranslate(HostInference(server.url("/").toString()))
            app.onNodeWithTag("translate-source").performScrollTo().performTextInput("Hello")
            press("action-glassapps-g2-translate-send-result")
            app.waitUntil(5_000) { app.onAllNodes(hasText("HTTP 500", substring = true)).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(sent.isEmpty())
            press("action-glassapps-g2-translate-send-result")
            app.waitUntil(5_000) { sent.isNotEmpty() }; app.waitForIdle()
            shows("translate-status", "A sample translation was sent.")
            assertEquals(localHubTranslate("Hello", "ja").dst, sent.single().second.getString("target"))
        }
    }

    @Test fun startTranslatesGlassesSpeechWithTheHost() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"text":"Good morning"}""")); server.enqueue(MockResponse().setBody("""{"text":"早上好"}""")); server.start()
            mountTranslate(HostInference(server.url("/").toString())) { byteArrayOf(1, 2) }
            press("translate-pair-en-zh"); app.waitForIdle()
            press("action-glassapps-g2-translate-control")
            app.waitUntil(5_000) { sent.size == 3 }
            assertFalse(sent[1].second.has("demo")); assertEquals("en-zh", sent[1].second.getString("languagePair"))
            assertEquals("Good morning", sent[2].second.getString("source")); assertEquals("早上好", sent[2].second.getString("target"))
            assertEquals("en", JSONObject(server.takeRequest().body.readUtf8()).getString("language"))
        }
    }

    @Test fun stopEndsAListeningTranslation() {
        val never = CompletableDeferred<ByteArray>(); var cancelled = false
        mountTranslate(HostInference("http://127.0.0.1:9")) { try { never.await() } finally { cancelled = true } }
        press("action-glassapps-g2-translate-control"); app.waitForIdle()
        shows("translate-status", "Listening")
        press("action-glassapps-g2-translate-control-2"); app.waitForIdle()
        assertTrue(cancelled); assertEquals(listOf(1, 2), sent.map { it.second.getInt("command") })
    }

    private fun page(reply: Int, created: Long, text: String) =
        """{"requestId":1,"direction":2,"topic":{"topicId":5,"anchorId":6,"title":"$text"},"record":{"createdAtUtcS":$created,"ask":{"id":${reply - 1},"text":"Q$reply"},"reply":{"id":$reply,"text":"A$reply"},"skill":{"skillId":7,"skillInstanceId":3},"agentSwitchInfo":{"primaryText":"Helper"}}}"""

    @Test fun historyListsNewestFirstAndShowsTheSelectedRecord() {
        val items = (1..9).map { page(it * 2, 100L + it, "Topic $it") } + page(18, 109, "Topic 9 again")
        assertEquals(listOf(18L, 16L), aiHistoryRecords(items).take(2).map { it.stableId })
        mount { AiHistory(items) }
        shows("ai-history-count", "9 records"); app.onNodeWithTag("ai-history-select-hint").assertExists()
        app.onNodeWithTag("ai-history-record-2").assertDoesNotExist()
        app.onNodeWithText("Topic 9 again").assertExists()
        press("ai-history-record-18")
        app.onNodeWithTag("ai-history-select-hint").assertDoesNotExist()
        for (value in listOf("Quicklist", "Helper", "Older", "5 / 6", "Q18", "A18"))
            app.onNode(hasText(value) and hasAnyAncestor(hasTestTag("ai-history-selected"))).assertExists()
    }

    @Test fun aiSessionShowsTriggerCountersAndSkills() {
        mount { AiSessionDetails("""{"triggerSource":"Voice","sessionId":7,"turnId":null,"heartbeatCount":4,"skillEvent":"Confirm #3","skills":[{"instanceId":3,"skillName":"Note","active":true,"selectedActionIds":[1,2]}]}""") }
        shows("ai-trigger", "Voice"); shows("ai-session-counters", "7 / - / 4"); shows("ai-skill-event", "Confirm #3")
        shows("ai-skills", "Note #3 · active · choice 1, 2")
    }

    @Test fun aiRefusalNamesTheErrorNumber() {
        assertEquals("The glasses rejected the last Even AI request (error 7).", aiRefusal("""{"error":"evenai_response_error: 7"}"""))
        assertEquals("The glasses rejected the last Even AI request (error 9).", aiRefusal("""{"error":"g2_result_code: 9"}"""))
        assertEquals("Microphone unavailable", aiRefusal("""{"error":"Microphone unavailable"}"""))
        assertEquals(null, aiRefusal("""{"error":null}""")); assertEquals(null, aiRefusal(null))
    }
}
