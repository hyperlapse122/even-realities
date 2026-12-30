package dev.h82.evenrealities.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Intent
import android.os.Looper
import dev.h82.evenrealities.AndroidBleTransport
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.GattTransport
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.DiscoveredDevice
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBluetoothGatt
import org.robolectric.shadows.ShadowBluetoothLeScanner
import org.robolectric.shadow.api.Shadow
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SuppressLint("MissingPermission")
class AndroidBleFrameworkTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val adapter get() = context.getSystemService(BluetoothManager::class.java).adapter
    private val mainLooper get() = shadowOf(Looper.getMainLooper())

    @Before fun enableBluetooth() {
        shadowOf(context).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
    }

    @Test
    @Config(sdk = [30])
    @Suppress("DEPRECATION")
    fun legacyNullNotificationIsIgnoredAndPresentBytesAreCopied() {
        AndroidBleTransport(context).use { transport ->
            val listener = RecordingListener()
            val (gatt, notify) = readyGatt(transport, listener)
            assertEquals(listOf(247), listener.readyMtus)
            transport.subscribe(RIGHT, G2_NOTIFY.toString())
            mainLooper.idle()
            assertEquals(listOf<String?>(null), listener.subscriptionErrors)

            val callback = shadowOf(gatt).gattCallback
            assertNull(notify.value)
            callback.onCharacteristicChanged(gatt, notify)
            mainLooper.idle()
            assertTrue(listener.notifications.isEmpty())

            val bytes = byteArrayOf(0, 0x80.toByte(), 0xff.toByte())
            notify.value = bytes
            callback.onCharacteristicChanged(gatt, notify)
            bytes.fill(0)
            mainLooper.idle()
            assertEquals(G2_NOTIFY.toString(), listener.notifications.single().first)
            assertArrayEquals(byteArrayOf(0, 0x80.toByte(), 0xff.toByte()), listener.notifications.single().second)
        }
    }

    @Test
    @Config(sdk = [30], shadows = [RejectingDescriptorWrite::class])
    @Suppress("DEPRECATION")
    fun rejectedDescriptorWriteDisablesLocalNotificationsAndAllowsRetry() {
        AndroidBleTransport(context).use { transport ->
            val listener = RecordingListener()
            val (gatt, notify) = readyGatt(transport, listener)
            val state = Shadow.extract<RejectingDescriptorWrite>(gatt)
            state.rejectWrite = true
            transport.subscribe(RIGHT, G2_NOTIFY.toString())
            assertEquals(listOf("Subscribe could not start"), listener.subscriptionErrors)
            assertEquals(listOf(true, false), state.localNotificationChanges)
            notify.value = byteArrayOf(1)
            state.gattCallback.onCharacteristicChanged(gatt, notify)
            mainLooper.idle()
            assertTrue(listener.notifications.isEmpty())

            state.rejectWrite = false
            transport.subscribe(RIGHT, G2_NOTIFY.toString())
            mainLooper.idle()
            assertEquals(listOf("Subscribe could not start", null), listener.subscriptionErrors)
            assertEquals(listOf(true, false, true), state.localNotificationChanges)
            state.gattCallback.onCharacteristicChanged(gatt, notify)
            mainLooper.idle()
            assertArrayEquals(byteArrayOf(1), listener.notifications.single().second)
        }
    }

    @Test fun publicTransportControlsTheOsBondByMacAddress() {
        AndroidBleTransport(context).use { transport ->
            assertTrue(transport.supportsBond)
            val ring = shadowOf(adapter.getRemoteDevice(RING))
            val results = mutableListOf<String?>()
            transport.bond("6F1A2B3C-4D5E-4F60-9A8B-0C1D2E3F4A5B", results::add)
            transport.bond(RING, results::add)
            assertEquals(listOf("Invalid Bluetooth address", "Pairing could not start"), results)

            ring.setBondState(BluetoothDevice.BOND_BONDING)
            transport.bond(RING.lowercase(), results::add)
            assertEquals(2, results.size)
            ring.setBondState(BluetoothDevice.BOND_BONDED)
            context.sendBroadcast(
                Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                    .putExtra(BluetoothDevice.EXTRA_DEVICE, adapter.getRemoteDevice(RING))
                    .putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_BONDING),
            )
            mainLooper.idle()
            assertEquals(listOf<String?>(null), results.drop(2))

            ring.setCreatedBond(true) // The shadow accepts one removal and clears the bond at once.
            transport.unbond(RING, results::add)
            assertEquals(listOf<String?>(null, null), results.drop(2))
            assertEquals(BluetoothDevice.BOND_NONE, adapter.getRemoteDevice(RING).bondState)

            ring.setBondState(BluetoothDevice.BOND_BONDED)
            transport.unbond(RING, results::add)
            assertEquals("Bond removal could not start", results.last())
        }
    }

    @Test fun unfilteredLowLatencyScanUsesNameFallbackAndPublishesAllThreeRoles() = runBlocking {
        val scanner = shadowOf(adapter.bluetoothLeScanner)
        EvenRealities(AndroidBleTransport(context)).use { sdk ->
            sdk.startScan()
            withTimeout(5_000) { sdk.snapshot.first { it.scanning } }
            val scan = scanner.activeScans.single()
            assertTrue(scan.scanFilters().isEmpty())
            assertEquals(ScanSettings.SCAN_MODE_LOW_LATENCY, requireNotNull(scan.scanSettings()).scanMode)

            val callback = requireNotNull(scan.scanCallback())
            callback.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, scanResult(RIGHT, "Conflicting cached name", -40, "Even G2_PAIR_R"))
            callback.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, scanResult(RIGHT, "Conflicting cached name", -41, "Even G2_PAIR_R"))
            callback.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, scanResult(LEFT, "Even G2_PAIR_L", -45, "  "))
            callback.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, scanResult(RING, "B210_RING_DEMO", -50))
            callback.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, scanResult("AA:BB:CC:DD:EE:04", "Random Speaker", -20))
            callback.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, scanResult("AA:BB:CC:DD:EE:05", null, -20, "  "))
            sdk.stopScan()
            val stopped = withTimeout(5_000) { sdk.snapshot.first { !it.scanning } }
            assertEquals(
                setOf(
                    DiscoveredDevice(DeviceRole.G2_RIGHT, RIGHT, "Even G2_PAIR_R", -40),
                    DiscoveredDevice(DeviceRole.G2_LEFT, LEFT, "Even G2_PAIR_L", -45),
                    DiscoveredDevice(DeviceRole.R1, RING, "B210_RING_DEMO", -50),
                ),
                stopped.devices.toSet(),
            )
            assertEquals(3, stopped.devices.size)
            assertTrue(scanner.activeScans.isEmpty())
        }
    }

    @Test
    @Config(shadows = [FailingScanStart::class])
    fun scanStartFailureStopsPartiallyRegisteredCallbackAndAllowsRetry() {
        val scanner = Shadow.extract<FailingScanStart>(adapter.bluetoothLeScanner)
        AndroidBleTransport(context).use { transport ->
            val listener = RecordingListener()
            scanner.rejectStart = true
            transport.startScan(listener)
            assertEquals(listOf("Scanner rejected registration"), listener.failures)
            assertTrue(scanner.activeScans.isEmpty())
            assertEquals(listOf(scanner.rejectedCallback), scanner.stoppedCallbacks)

            scanner.rejectStart = false
            transport.startScan(listener)
            val replacement = scanner.scanCallbacks.single()
            transport.stopScan()
            assertEquals(listOf(scanner.rejectedCallback, replacement), scanner.stoppedCallbacks)
            assertTrue(scanner.activeScans.isEmpty())
        }
    }

    @Implements(BluetoothLeScanner::class)
    class FailingScanStart : ShadowBluetoothLeScanner() {
        var rejectStart = false
        var rejectedCallback: ScanCallback? = null
        val stoppedCallbacks = mutableListOf<ScanCallback>()

        @Implementation
        override fun startScan(filters: MutableList<ScanFilter>?, settings: ScanSettings, callback: ScanCallback) {
            super.startScan(filters, settings, callback)
            if (rejectStart) {
                rejectedCallback = callback
                throw IllegalStateException("Scanner rejected registration")
            }
        }

        @Implementation
        override fun stopScan(callback: ScanCallback) {
            stoppedCallbacks.add(callback)
            super.stopScan(callback)
        }
    }

    @Implements(BluetoothGatt::class)
    class RejectingDescriptorWrite : ShadowBluetoothGatt() {
        var rejectWrite = false
        val localNotificationChanges = mutableListOf<Boolean>()

        @Implementation
        override fun setCharacteristicNotification(characteristic: BluetoothGattCharacteristic, enable: Boolean): Boolean {
            localNotificationChanges.add(enable)
            return super.setCharacteristicNotification(characteristic, enable)
        }

        @Implementation
        override fun writeDescriptor(descriptor: BluetoothGattDescriptor): Boolean =
            !rejectWrite && super.writeDescriptor(descriptor)
    }

    private fun readyGatt(
        transport: AndroidBleTransport,
        listener: RecordingListener,
    ): Pair<BluetoothGatt, BluetoothGattCharacteristic> {
        val device = adapter.getRemoteDevice(RIGHT)
        shadowOf(device).setName("Even G2_PAIR_R")
        transport.connect(RIGHT, 1u, listener)

        val gatt = shadowOf(device).bluetoothGatts.single()
        val state = shadowOf(gatt)
        val service = BluetoothGattService(G2_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val notify = BluetoothGattCharacteristic(G2_NOTIFY, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        notify.addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_WRITE))
        service.addCharacteristic(notify)
        service.addCharacteristic(BluetoothGattCharacteristic(G2_WRITE, BluetoothGattCharacteristic.PROPERTY_WRITE, 0))
        state.addDiscoverableService(service)
        state.allowCharacteristicNotification(notify)
        state.notifyConnection(RIGHT)
        mainLooper.idle()
        return gatt to notify
    }

    @Suppress("DEPRECATION")
    private fun scanResult(address: String, cachedName: String?, rssi: Int, advertisedName: String? = null): ScanResult {
        val device = adapter.getRemoteDevice(address)
        shadowOf(device).setName(cachedName)
        val record = advertisedName?.let {
            val name = it.toByteArray(Charsets.UTF_8)
            val packet = byteArrayOf((name.size + 1).toByte(), 0x09) + name + byteArrayOf(0)
            ScanRecord::class.java.getMethod("parseFromBytes", ByteArray::class.java).invoke(null, packet) as ScanRecord
        }
        return ScanResult(device, record, rssi, 0L)
    }

    private class RecordingListener : GattTransport.Listener {
        val readyMtus = mutableListOf<Int>()
        val subscriptionErrors = mutableListOf<String?>()
        val notifications = mutableListOf<Pair<String, ByteArray>>()
        val failures = mutableListOf<String>()

        override fun connected(id: String, generation: ULong, mtu: Int) { readyMtus += mtu }
        override fun subscribed(id: String, generation: ULong, error: String?) { subscriptionErrors += error }
        override fun notification(id: String, generation: ULong, characteristic: String, data: ByteArray) { notifications += characteristic to data }
        override fun failure(message: String) { failures += message }
        override fun discovered(id: String, name: String, rssi: Int) = Unit
        override fun disconnected(id: String, generation: ULong, error: String?) = Unit
        override fun wrote(id: String, generation: ULong, error: String?) = Unit
    }

    private companion object {
        const val RIGHT = "AA:BB:CC:DD:EE:01"
        const val LEFT = "AA:BB:CC:DD:EE:02"
        const val RING = "AA:BB:CC:DD:EE:03"
        val G2_SERVICE: UUID = UUID.fromString("00002760-08c2-11e1-9073-0e8ac72e5450")
        val G2_NOTIFY: UUID = UUID.fromString("00002760-08c2-11e1-9073-0e8ac72e5402")
        val G2_WRITE: UUID = UUID.fromString("00002760-08c2-11e1-9073-0e8ac72e5401")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
