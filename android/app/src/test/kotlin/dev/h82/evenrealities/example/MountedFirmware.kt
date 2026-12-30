package dev.h82.evenrealities.example

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real activity, SDK and form against the original firmware. No reply is made up. Each class has its own firmware. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
abstract class MountedFirmware {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    protected val devices = "/more/devices"
    protected val roles = mapOf("g2" to "G2_RIGHT", "g2-left" to "G2_LEFT", "ring" to "R1")

    protected fun find(screen: String, tag: String): Boolean {
        try {
            app.onNodeWithTag("screen-$screen").performScrollToNode(hasTestTag(tag))
        } catch (_: AssertionError) {
            return false
        }
        return app.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }
    protected fun text(screen: String, tag: String): String {
        if (!find(screen, tag)) return ""
        return app.onAllNodesWithTag(tag).fetchSemanticsNodes().firstOrNull()?.let { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
        }.orEmpty()
    }
    protected fun until(what: String, seconds: Long = 60, condition: () -> Boolean) {
        try { app.waitUntil(seconds * 1000, condition) } catch (e: ComposeTimeoutException) { throw AssertionError("Timed out: $what. On screen: ${visible()}", e) }
    }
    protected fun visible() = app.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
        .fetchSemanticsNodes().flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }
    protected fun press(screen: String, tag: String) {
        until("$tag is enabled") {
            find(screen, tag) && app.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull()
                ?.config?.contains(SemanticsProperties.Disabled) == false
        }
        val node = app.onNodeWithTag(tag)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
        app.waitForIdle()
    }
    /** Connected glasses keep adding events, so an empty log may never be seen. */
    protected fun clearConsole() {
        val console = "/more/console"
        fun lines() = if (find(console, "console-log-query")) app.onAllNodesWithTag("console-log-line").fetchSemanticsNodes().size else -1
        until("connection events") { lines() >= 10 }
        press(console, "action-console-clear-logs")
        until("earlier events are gone") { lines() in 0..<10 }
    }
    protected fun open(vararg tags: Pair<String, String>) = tags.forEach { (screen, tag) -> press(screen, tag) }
    protected fun gear(vararg tags: Pair<String, String>) {
        app.onNodeWithTag("tab-/more").performClick()
        open(*tags)
    }
    protected fun showDevices() = gear("/more" to "tab-devices")
    protected fun phase(role: String) = text(devices, "phase-$role")

    protected fun useEmulator() {
        app.onNodeWithTag("open-/connection").performClick()
        app.onNodeWithTag("bridge-url").performTextReplacement(host.url)
        app.onNodeWithTag("bridge-token").performTextReplacement(host.pairingCode)
        app.onNodeWithTag("use-emulator").performClick()
        // Robolectric has no Android Keystore, so the form stays open to show that the choice was not saved.
        until("emulator accepted") { app.onAllNodesWithTag("connection-probe-status").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(text("/connection", "connection-probe-status").startsWith("Connection changed for this session only."))
        showDevices()
        until("emulator selected") { text(devices, "connection-kind") == "Firmware emulator" }
    }
    protected fun connect(vararg names: String) {
        press(devices, "action-devices-start-scan")
        link(*names)
    }
    protected fun link(vararg names: String) {
        for (name in names) press(devices, "action-devices-connect-$name")
        // Firmware time runs slower than the clock on a busy host, so a link can hit the SDK's own time limit. Press again, as a user would.
        for (name in names) until("$name ready", 300) {
            val phase = phase(roles.getValue(name))
            if (phase == "FAILED") press(devices, "action-devices-connect-$name")
            phase == "READY"
        }
    }
    protected fun bridge(command: String): JSONObject = kotlinx.coroutines.runBlocking {
        JSONObject(checkNotNull(LocalBridgeRegistry.active).handle(command))
    }

    @After fun releaseLinks() {
        app.activityRule.scenario.close()
    }

    protected fun go(path: String) {
        val top = "/" + path.removePrefix("/").substringBefore("/")
        app.onNodeWithTag("tab-$top").performClick()
        var current = top
        for (child in path.removePrefix(top).split('/').filter(String::isNotBlank)) {
            val tag = when (current) {
                "/apps" -> "apps-section-tab-$child"
                "/more" -> "tab-$child"
                "/more/settings" -> "settings-$child-toggle"
                else -> "tools-$child-card-toggle"
            }
            press(current, tag)
            current += "/$child"
        }
        app.onNodeWithTag("screen-$path").assertIsDisplayed()
    }

    /** Presses until the ring takes the request: one that starts while another runs is refused with a visible reason. */
    protected fun request(screen: String, tag: String, name: String) {
        until("$name is accepted", 60) {
            press(screen, tag)
            until("$name has an answer", 40) { visible().any { it.startsWith("$name: ") && !it.endsWith("waiting for the device") } }
            visible().none { it.startsWith("$name: ") && it.contains("another request is pending") }
        }
    }

    companion object {
        internal lateinit var host: FirmwareHost
        @BeforeClass @JvmStatic fun startFirmware() { host = FirmwareHost.start() }
        @AfterClass @JvmStatic fun stopFirmware() { if (::host.isInitialized) host.close() }
    }
}
