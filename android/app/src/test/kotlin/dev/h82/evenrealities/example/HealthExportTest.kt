package dev.h82.evenrealities.example

import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import dev.h82.evenrealities.bindings.AppStorage
import dev.h82.evenrealities.bindings.GoMoreFrame
import dev.h82.evenrealities.bindings.GoMoreValue
import dev.h82.evenrealities.bindings.HealthSource
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class HealthExportTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    private var opened = 0
    private lateinit var registry: ActivityResultRegistry
    private val chosen = Uri.parse("content://documents/gomore-raw.tsv")

    /** Shows [content] with a file picker that answers only when the test tells it to. */
    private fun mount(file: ByteArrayOutputStream, content: @Composable () -> Unit) {
        shadowOf(ApplicationProvider.getApplicationContext<Context>().contentResolver).registerOutputStream(chosen, file)
        registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                opened = requestCode
            }
        }
        val picker = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        compose.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker, content = content) }
    }

    private fun choose() = compose.runOnIdle { registry.dispatchResult(opened, chosen) }
    private fun export() = compose.onNodeWithTag("action-glassapps-go-more-raw-export").performScrollTo().performClick()

    private fun withHealth(use: (GoMoreController) -> Unit) = AppStorage(folder.root.absolutePath).use { storage ->
        storage.initializeHealth(HealthSource.RENODE)
        storage.appendHealth(HealthSource.RENODE, GoMoreFrame(1_700_000_000_000L, 2, 1, 2, 0, "heartRate", "12:34", "bpm=77", listOf(GoMoreValue("bpm", 77)), "AABB"))
        GoMoreController(storage, folder.root, null, true).use(use)
    }

    private fun reported() = compose.waitUntil(10_000) {
        compose.onAllNodesWithText("Exported to the selected file.").fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun anExportFinishesAndReportsAfterItsPageClosed() = withHealth { health ->
        val closed = CountDownLatch(1)
        val file = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray) {
                check(closed.await(10, TimeUnit.SECONDS))
                super.write(bytes)
            }
        }
        var visible by mutableStateOf(true)
        mount(file) { if (visible) Column(Modifier.verticalScroll(rememberScrollState())) { HealthPanel(null, health) } }
        export()
        choose()
        visible = false
        compose.waitForIdle()
        closed.countDown()
        compose.waitUntil(10_000) { file.size() > 0 }
        visible = true
        reported()
        assertTrue(file.toString(Charsets.UTF_8.name()).contains("bpm=77"))
    }

    @Test fun aFileChosenWhileThePanelIsOffScreenIsWritten() = withHealth { health ->
        val file = ByteArrayOutputStream()
        val list = LazyListState()
        mount(file) {
            LazyColumn(Modifier.fillMaxSize().testTag("page"), list) {
                panel { HealthPanel(null, health) }
                items(3) { Spacer(Modifier.height(2_000.dp)) }
            }
        }
        compose.onNodeWithTag("page").performScrollToNode(hasTestTag("action-glassapps-go-more-raw-export"))
        compose.onNodeWithTag("action-glassapps-go-more-raw-export").performClick()
        compose.runOnIdle { runBlocking { list.scrollToItem(3) } }
        choose()
        compose.waitUntil(10_000) { file.size() > 0 }
        compose.runOnIdle { runBlocking { list.scrollToItem(0) } }
        reported()
    }
}
