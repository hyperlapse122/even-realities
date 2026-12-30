package dev.h82.evenrealities.example

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the installed app through the accessibility tree and real touches for `tools/parity/live.py`.
 *
 * A target is a test tag, or what a person reads, such as a button's words or a field's label:
 * `text=…` for all of it, `has=…` for a part, `desc=…` for the start of a spoken description.
 * Only the emulator's host alias is accepted, so a physical device cannot be driven by mistake.
 */
@RunWith(AndroidJUnit4::class)
class MatrixDriverTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = instrumentation.targetContext.packageName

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

    private fun selector(target: String): BySelector = when {
        target.startsWith("text=") -> By.text(target.removePrefix("text="))
        target.startsWith("has=") -> By.textContains(target.removePrefix("has="))
        target.startsWith("desc=") -> By.descStartsWith(target.removePrefix("desc="))
        else -> By.res(target)
    }

    private fun find(target: String): UiObject2? = device.findObjects(selector(target))
        .firstOrNull { runCatching { it.visibleBounds.run { width() > 0 && height() > 0 } }.getOrDefault(false) }

    /** Looks at the current viewport, on to the end of the page, then through it from its top. */
    private fun locate(target: String, screen: String?): UiObject2? {
        find(target)?.let { return it }
        if (screen == null) return null
        val page = By.res("screen-$screen")
        while (scroll(page, AccessibilityAction.ACTION_SCROLL_FORWARD)) find(target)?.let { return it }
        while (scroll(page, AccessibilityAction.ACTION_SCROLL_BACKWARD)) find(target)?.let { return it }
        return find(target)
    }

    /**
     * Moves by one viewport with the page's own accessibility action, the one a switch or voice user has.
     * False at the end of the page.
     */
    private fun scroll(page: BySelector, action: AccessibilityAction): Boolean {
        val node = device.findObject(page)?.accessibilityNodeInfo ?: return false
        val before = layout(page)
        if (action !in node.actionList || !node.performAction(action.id)) return false
        val began = SystemClock.uptimeMillis()
        // The page starts to move a few frames after the action.
        while (layout(page) == before && SystemClock.uptimeMillis() - began < 500) SystemClock.sleep(20)
        return settled { layout(page) } != before
    }

    /** Lets the app draw. While it is busy, a page that is about to move looks like one at rest. */
    private fun frame() {
        val drawn = CountDownLatch(1)
        instrumentation.runOnMainSync { Choreographer.getInstance().postFrameCallback { drawn.countDown() } }
        drawn.await(500, TimeUnit.MILLISECONDS)
    }

    /** Waits for something on screen to rest. A touch on a page that still moves only stops it. */
    private fun <T> settled(look: () -> T): T {
        var last = look()
        var since = SystemClock.uptimeMillis()
        val deadline = since + 2_000
        while (SystemClock.uptimeMillis() < deadline && SystemClock.uptimeMillis() - since < 300) {
            SystemClock.sleep(30)
            frame()
            val now = look()
            if (now != last) { last = now; since = SystemClock.uptimeMillis() }
        }
        return last
    }

    /** Read as plain nodes, because rows come and go while the page is measured. */
    private fun layout(page: BySelector): List<Rect>? = device.findObject(page)?.accessibilityNodeInfo?.let { node ->
        (0 until node.childCount).mapNotNull { row -> node.getChild(row)?.let { Rect().apply(it::getBoundsInScreen) } }
    }

    private fun words(node: UiObject2): String =
        (listOfNotNull(node.text, node.contentDescription) + node.children.map(::words))
            .filter { it.isNotBlank() }.distinct().joinToString(" ")

    /** The clickable ancestor carries the enabled state of a button found by its words. */
    private fun control(node: UiObject2): UiObject2 = generateSequence(node) { it.parent }
        .take(4).firstOrNull { it.isClickable || it.isCheckable } ?: node

    /** A field found by its label or tag. */
    private fun field(node: UiObject2): UiObject2 = generateSequence(node) { it.parent }.take(3)
        .firstNotNullOfOrNull { candidate ->
            if (candidate.className == "android.widget.EditText") candidate
            else candidate.findObject(By.clazz("android.widget.EditText"))
        } ?: error("Not a text field")

    private fun perform(command: JSONObject): JSONObject {
        val result = JSONObject().put("seq", command.getLong("seq")).put("ok", true)
        val op = command.getString("op")
        if (op == "done") return result
        if (op == "back") { device.pressBack(); return result }
        if (op == "screenshot") {
            // No capture of the pairing form, even when the password is visually masked.
            check(!device.hasObject(By.res("screen-/connection")))
            val pixels = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            val bytes = ByteArrayOutputStream()
            check(pixels.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            return result.put("png", Base64.getEncoder().encodeToString(bytes.toByteArray()))
        }
        if (op == "tree") {
            check(!device.hasObject(By.res("screen-/connection")))
            val bytes = ByteArrayOutputStream()
            device.dumpWindowHierarchy(bytes)
            return result.put("tree", bytes.toString())
        }
        val target = command.getString("target")
        val screen = command.optString("screen").ifEmpty { null }
        val node = locate(target, screen)
        if (op == "read") {
            if (node == null) return result.put("text", JSONObject.NULL)
            val control = control(node)
            result.put("enabled", control.isEnabled)
            val state = if (control.isCheckable) listOf(if (control.isChecked) "[on]" else "[off]") else emptyList()
            return result.put("text", if (node.accessibilityNodeInfo.isPassword) JSONObject.NULL
                else (listOf(words(node)) + state).filter { it.isNotEmpty() }.joinToString(" "))
        }
        checkNotNull(node) { "Missing element" }
        when (op) {
            "tap" -> control(node).let {
                check(it.isEnabled) { "Disabled element" }
                // Only the edge of a button may show, with its middle under the bar above the page.
                it.accessibilityNodeInfo.performAction(AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                settled { it.visibleBounds }
                it.click()
            }
            "type" -> field(node).let {
                check(it.isEnabled) { "Disabled element" }
                it.text = command.getString("text")
            }
            "slide" -> {
                // The slider's own accessibility action, the one a switch or voice user has.
                val value = Bundle().apply {
                    putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, command.getDouble("value").toFloat())
                }
                check(node.accessibilityNodeInfo.performAction(AccessibilityAction.ACTION_SET_PROGRESS.id, value))
            }
            else -> error("Unknown operation")
        }
        return result
    }

    @Test fun runsUntilDone() {
        val address = InstrumentationRegistry.getArguments().getString("matrixDriver")
        assumeNotNull(address)
        val base = URI(requireNotNull(address))
        require(base.scheme == "http" && base.host == "10.0.2.2" && base.port in 1..65535 &&
            base.rawQuery == null && base.userInfo == null && base.rawFragment == null &&
            base.rawPath.matches(Regex("/[a-zA-Z0-9_-]{32}")))
        // The app animates while it waits, so an idle screen is not a useful condition here.
        Configurator.getInstance().waitForIdleTimeout = 100
        Configurator.getInstance().waitForSelectorTimeout = 0
        val context = instrumentation.targetContext
        context.startActivity(checkNotNull(context.packageManager.getLaunchIntentForPackage(app))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val launched = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (find("tab-/") == null) assertTrue("The app did not open", System.nanoTime() < launched)
        var last = 0L
        val deadline = System.nanoTime() + TimeUnit.HOURS.toNanos(2)
        while (System.nanoTime() < deadline) {
            val command = request(URI("$base/next")) ?: continue
            val seq = command.getLong("seq")
            check(seq > last)
            last = seq
            val response = attempt(command, seq)
            request(URI("$base/result"), response)
            if (command.getString("op") == "done") return
        }
        error("Driver deadline expired")
    }

    private fun attempt(command: JSONObject, seq: Long): JSONObject {
        var failure: Exception? = null
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        val missing = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        do {
            try {
                return perform(command)
            } catch (error: StaleObjectException) {
                // The page redrew between finding the node and using it. Nothing was touched.
                failure = error
            } catch (error: Exception) {
                // A page that redraws all the time, such as one that shows live audio, can hide a visible node for a moment.
                if (error.message == "Missing element" && System.nanoTime() < missing) continue
                val reason = error.message?.takeIf { it in setOf("Missing element", "Disabled element", "Not a text field") }
                return JSONObject().put("seq", seq).put("ok", false).put("error", reason ?: error.javaClass.simpleName)
            }
        } while (System.nanoTime() < deadline)
        return JSONObject().put("seq", seq).put("ok", false).put("error", "StaleObjectException at line " +
            failure?.stackTrace?.firstOrNull { "MatrixDriverTest" in it.className }?.lineNumber)
    }
}
