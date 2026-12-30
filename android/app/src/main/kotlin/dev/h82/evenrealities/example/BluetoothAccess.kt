package dev.h82.evenrealities.example

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

internal enum class BluetoothAccess(val text: String) {
    PERMISSION_REQUIRED("Bluetooth blocked: permission is needed"),
    UNAVAILABLE("Bluetooth blocked: this phone has no Bluetooth"),
    OFF("Bluetooth blocked: Bluetooth is turned off"),
    READY("Bluetooth ready"),
}
internal fun bluetoothAccess(hasPermission: Boolean, hasAdapter: Boolean, enabled: Boolean): BluetoothAccess = when {
    !hasPermission -> BluetoothAccess.PERMISSION_REQUIRED
    !hasAdapter -> BluetoothAccess.UNAVAILABLE
    !enabled -> BluetoothAccess.OFF
    else -> BluetoothAccess.READY
}
internal fun bluetoothPermissions(): Array<String> = bluetoothPermissionsForSdk(Build.VERSION.SDK_INT)
internal fun bluetoothPermissionsForSdk(sdk: Int): Array<String> = if (sdk >= 31)
    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
internal fun checkBluetoothAccess(context: Context): BluetoothAccess {
    val permission = bluetoothPermissions().all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    if (!permission) return BluetoothAccess.PERMISSION_REQUIRED
    return try {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        bluetoothAccess(true, adapter != null, adapter?.isEnabled == true)
    } catch (_: SecurityException) { BluetoothAccess.PERMISSION_REQUIRED }
}
