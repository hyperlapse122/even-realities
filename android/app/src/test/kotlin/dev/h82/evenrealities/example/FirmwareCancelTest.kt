package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Cancelling on the firmware screen stops the download itself, not only its progress text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class FirmwareCancelTest {
    @get:Rule val app = createComposeRule()

    @Test fun cancelButtonStopsTheStalledDownloadOfEachDevice() {
        val release = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { release.await(20, TimeUnit.SECONDS); throw IOException("stopped") }.build()
        app.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { FirmwarePanel(null, FirmwareDownload(client)) } } }
        try {
            for ((index, device) in listOf("g2", "r1").withIndex()) {
                app.onNodeWithTag("$device-firmware-get").performScrollTo().performClick()
                app.waitUntil(5_000) { client.dispatcher.runningCallsCount() == index + 1 }
                assertFalse(client.dispatcher.runningCalls().last().isCanceled())
                app.onNodeWithText("Cancel file preparation").performScrollTo().performClick()
                app.waitUntil(5_000) { client.dispatcher.runningCalls().all { it.isCanceled() } }
                app.onNodeWithTag("$device-firmware-status").assertTextEquals("Firmware preparation cancelled.")
                app.onNodeWithTag("$device-firmware-get").assertIsEnabled()
            }
        } finally { release.countDown() }
    }
}
