package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.DeviceRole

internal fun consoleDefaultCharacteristic(role: DeviceRole): String = when (role) {
    DeviceRole.R1 -> "bae80012-4f05-4503-8e65-3af1f7329d1f"
    else -> "00002760-08c2-11e1-9073-0e8ac72e5401"
}

internal fun consoleCharacteristicForRoleChange(old: DeviceRole, new: DeviceRole, current: String): String =
    if (current.equals(consoleDefaultCharacteristic(old), ignoreCase = true)) consoleDefaultCharacteristic(new) else current

internal fun consoleWriteError(code: String): String = when (code) {
    "unknown_characteristic" -> "Choose a known characteristic for this device."
    "write_too_large" -> "The write exceeds the connection MTU."
    "queue_overflow" -> "The device is busy. Wait for pending writes and retry."
    "not_connected", "disconnected", "stale_connection" -> "Connect the selected device and retry."
    "transport_disposed" -> "The session is closed. Reconnect and retry."
    else -> "The write failed. Check the connection and retry."
}
