package dev.h82.evenrealities.example

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.h82.evenrealities.bindings.ConnectionTarget
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** The production Scan button, the Activity Result permission request and the platform scanner. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class MountedPermissionTest {
    @get:Rule val app = createAndroidComposeRule<ComponentActivity>()
    private val adapter get() = app.activity.getSystemService(BluetoothManager::class.java).adapter
    private val activeScans get() = shadowOf(adapter.bluetoothLeScanner).activeScans

    private fun openDevices() {
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        val coordinator = ConnectionCoordinatorTest.Fixture(ConnectionTarget.Hardware).coordinator()
        val activity = app.activity
        app.setContent { MaterialTheme { activity.ExampleApp(coordinator) } }
        app.waitUntil(10_000) { coordinator.state.value.loaded && LocalBridgeRegistry.active != null }
        app.onNodeWithTag("open-/connection").performClick()
        app.onNodeWithTag("connection-use-hardware").performClick()
        // The app opens Devices once the target is saved.
        app.waitUntil(10_000) { app.onAllNodesWithTag("connection-kind").fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithTag("connection-kind").assertTextEquals("Bluetooth")
    }

    /** Taps Scan, checks the system request and answers it. */
    private fun scanAndAnswer(expected: Array<String>, vararg answers: Int) {
        app.onNodeWithTag("action-devices-start-scan").performScrollTo().performClick()
        app.waitForIdle()
        val shadow = shadowOf(app.activity)
        val request = shadow.lastRequestedPermission
        assertArrayEquals(expected, request.requestedPermissions)
        assertTrue(activeScans.isEmpty())
        expected.zip(answers.toList()).filter { it.second == PackageManager.PERMISSION_GRANTED }
            .forEach { shadowOf(app.activity.application).grantPermissions(it.first) }
        app.runOnUiThread {
            // Activity.dispatchRequestPermissionsResult clears this before it calls the public callback.
            ReflectionHelpers.setField(Activity::class.java, app.activity, "mHasCurrentPermissionsRequest", false)
            app.activity.onRequestPermissionsResult(request.requestCode, expected.copyOf(answers.size).requireNoNulls(), answers)
        }
        app.waitForIdle()
        assertSame("the answer must not trigger another request", request, shadow.lastRequestedPermission)
    }

    private fun denyThenGrant(permissions: Array<String>, vararg denial: Int) {
        openDevices()
        // Android answers an interrupted request with no permissions at all.
        for (answers in listOf(denial, IntArray(0))) {
            scanAndAnswer(permissions, *answers)
            app.onNodeWithText(DENIED).performScrollTo().assertIsDisplayed()
            assertTrue(activeScans.isEmpty())
        }

        scanAndAnswer(permissions, *IntArray(permissions.size) { PackageManager.PERMISSION_GRANTED })
        app.waitUntil(5_000) { activeScans.size == 1 }
        app.onNodeWithText(DENIED).assertDoesNotExist()
    }

    @Test fun scanRequestsBothNearbyDevicePermissionsAndStartsAfterTheGrant() = denyThenGrant(
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT),
        PackageManager.PERMISSION_GRANTED, PackageManager.PERMISSION_DENIED,
    )

    @Test
    @Config(sdk = [30])
    fun scanRequestsFineLocationBeforeAndroid12AndStartsAfterTheGrant() = denyThenGrant(
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
        PackageManager.PERMISSION_DENIED,
    )

    private companion object {
        const val DENIED = "Bluetooth permission is needed to scan. Allow it in Android settings."
    }
}
