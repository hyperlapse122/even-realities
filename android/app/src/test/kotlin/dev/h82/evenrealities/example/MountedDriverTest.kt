package dev.h82.evenrealities.example

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.Base64
import java.util.concurrent.TimeUnit
import android.graphics.Bitmap
import androidx.core.view.drawToBitmap
import org.json.JSONObject
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** JVM test process only. The application contains no driver server or remote input channel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MountedDriverTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun request(endpoint: URI, result: JSONObject? = null): JSONObject? {
        val connection = endpoint.toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 15_000
            connection.instanceFollowRedirects = false
            if (result != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(result.toString().toByteArray()) }
            }
            if (result == null && connection.responseCode == 204) return null
            check(connection.responseCode == 200) { "Driver channel refused the request" }
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

    private fun perform(command: JSONObject): JSONObject {
        val result = JSONObject().put("seq", command.getLong("seq")).put("ok", true)
        val op = command.getString("op")
        if (op == "done") return result
        if (op == "screenshot") {
            // No capture of the pairing form, even when the password is visually masked.
            check(app.onAllNodesWithTag("screen-/connection").fetchSemanticsNodes().isEmpty())
            val pixels = app.runOnIdle { app.activity.window.decorView.drawToBitmap() }
            val bytes = ByteArrayOutputStream()
            check(pixels.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            return result.put("png", Base64.getEncoder().encodeToString(bytes.toByteArray()))
        }
        if (op == "tree") {
            check(app.onAllNodesWithTag("screen-/connection").fetchSemanticsNodes().isEmpty())
            return result.put("tree", app.onRoot().printToString())
        }
        require(op in setOf("read", "tap", "type"))
        val id = command.getString("target")
        val nodes = app.onAllNodesWithTag(id)
        if (nodes.fetchSemanticsNodes().isEmpty() && command.has("screen")) {
            try {
                app.onNodeWithTag("screen-" + command.getString("screen")).performScrollToNode(hasTestTag(id))
            } catch (_: AssertionError) {
                // A missing target is nullable for a read, an error for input.
            }
        }
        val matches = nodes.fetchSemanticsNodes()
        if (op == "read" && matches.isEmpty()) return result.put("text", JSONObject.NULL)
        require(matches.size == 1) { "Expected one element" }
        val semantics = matches.single().config
        val enabled = !semantics.contains(SemanticsProperties.Disabled)
        if (op == "read") {
            val text = when {
                semantics.contains(SemanticsProperties.Password) -> null
                else -> semantics.getOrNull(SemanticsProperties.EditableText)?.text
                    ?: semantics.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
                    ?: semantics.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
            }
            return result.put("enabled", enabled).put("text", text ?: JSONObject.NULL)
                .put("unixSec", java.time.Instant.now().epochSecond)
        }
        check(enabled) { "Disabled element" }
        val node = app.onNodeWithTag(id)
        // One lazy item may contain a whole form. Its children can already be
        // composed while the requested control is outside the viewport.
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed()
        if (op == "type") node.performTextReplacement(command.optString("text"))
        else node.performClick()
        app.waitForIdle()
        return result
    }

    @Test fun runsUntilDone() {
        val address = System.getenv("EVEN_MATRIX_DRIVER")
        assumeNotNull(address)
        val base = URI(requireNotNull(address))
        require(base.scheme == "http" && base.host == "127.0.0.1" && base.port in 1..65535 &&
            base.rawQuery == null && base.userInfo == null && base.rawFragment == null &&
            base.rawPath.matches(Regex("/[a-zA-Z0-9_-]{32}")))
        var last = 0L
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(15)
        while (System.nanoTime() < deadline) {
            val command = request(URI("$base/next")) ?: continue
            val seq = command.getLong("seq")
            check(seq > last)
            last = seq
            val response = try {
                perform(command)
            } catch (error: Throwable) {
                if (error !is Exception && error !is AssertionError) throw error
                // Compose assertion messages can include arbitrary screen content.
                JSONObject().put("seq", seq).put("ok", false).put("error", error.javaClass.simpleName)
            }
            request(URI("$base/result"), response)
            if (command.getString("op") == "done") return
        }
        error("Driver deadline expired")
    }
}
