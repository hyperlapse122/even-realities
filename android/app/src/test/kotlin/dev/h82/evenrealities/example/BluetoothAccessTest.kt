package dev.h82.evenrealities.example
import org.junit.Assert.assertEquals
import org.junit.Test
class BluetoothAccessTest {
    @Test fun permissionAndAdapterStatesAreNotConfused() {
        assertEquals(BluetoothAccess.PERMISSION_REQUIRED, bluetoothAccess(false, false, false))
        assertEquals(BluetoothAccess.UNAVAILABLE, bluetoothAccess(true, false, false))
        assertEquals(BluetoothAccess.OFF, bluetoothAccess(true, true, false))
        assertEquals(BluetoothAccess.READY, bluetoothAccess(true, true, true))
    }
    @Test fun permissionSetMatchesAndroidVersion() {
        assertEquals(listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT"), bluetoothPermissionsForSdk(31).toList())
        assertEquals(listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT"), bluetoothPermissionsForSdk(36).toList())
        assertEquals(listOf("android.permission.ACCESS_FINE_LOCATION"), bluetoothPermissionsForSdk(30).toList())
    }
}
