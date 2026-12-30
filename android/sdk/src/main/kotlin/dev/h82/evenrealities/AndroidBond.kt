package dev.h82.evenrealities

import android.bluetooth.BluetoothDevice
import android.content.Context
import java.util.Locale

private val bluetoothAddress = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")

internal fun normalizeBluetoothAddress(value: String): String? {
    val address = value.trim().uppercase(Locale.ROOT)
    return address.takeIf(bluetoothAddress::matches)
}

internal const val DEFAULT_BOND_TIMEOUT_MS = 25_000L

/** The operating system owns the pairing dialog and persists bonds. */
class AndroidBond internal constructor(private val platform: AndroidBondPlatform) : AutoCloseable {
    constructor(context: Context) : this(SystemBondPlatform(context.applicationContext))

    private class Pending(val completion: (String?) -> Unit) {
        var stopObserving: (() -> Unit)? = null
        var cancelTimeout: (() -> Unit)? = null

        fun cancelWait() {
            cancelTimeout?.invoke()
            stopObserving?.invoke()
        }
    }

    private val pending = mutableMapOf<String, Pending>()
    private var closed = false

    @Synchronized fun state(address: String): Int {
        check(!closed) { "Pairing manager is closed" }
        val normalized = normalizeBluetoothAddress(address)
            ?: throw IllegalArgumentException("Invalid Bluetooth address")
        return platform.device(normalized).state()
    }

    /** Starts an OS pairing operation and reports its final state or timeout. */
    fun ensure(address: String, completion: (String?) -> Unit) = ensure(address, DEFAULT_BOND_TIMEOUT_MS, completion)

    @Synchronized fun ensure(address: String, timeoutMs: Long, completion: (String?) -> Unit) {
        if (closed) return completion("Pairing manager is closed")
        val normalized = normalizeBluetoothAddress(address) ?: return completion("Invalid Bluetooth address")
        if (timeoutMs <= 0) return completion("Invalid pairing timeout")

        val device: AndroidBondDevice
        val initialState: Int
        try {
            device = platform.device(normalized)
            initialState = device.state()
        } catch (e: RuntimeException) {
            return completion(e.pairingError())
        }
        if (initialState == BluetoothDevice.BOND_BONDED) return completion(null)
        if (normalized in pending) return completion("Pairing is already in progress")

        val operation = Pending(completion)
        pending[normalized] = operation
        val startError = try {
            operation.stopObserving = platform.observe { changedAddress, previous ->
                if (changedAddress == normalized) handleStateChange(normalized, operation, device, previous)
            }
            var current = device.state()
            var requested = false
            if (current == BluetoothDevice.BOND_NONE) {
                requested = device.createBond()
                current = device.state()
            }
            when {
                current == BluetoothDevice.BOND_BONDED -> null
                current == BluetoothDevice.BOND_BONDING || requested -> {
                    operation.cancelTimeout = platform.after(timeoutMs) { onTimeout(normalized, operation) }
                    return
                }
                else -> "Pairing could not start"
            }
        } catch (e: RuntimeException) {
            e.pairingError()
        }
        finish(normalized, operation, startError)
    }

    @Synchronized private fun handleStateChange(
        address: String,
        operation: Pending,
        device: AndroidBondDevice,
        previous: Int,
    ) {
        if (pending[address] !== operation) return
        val current = try {
            device.state()
        } catch (e: RuntimeException) {
            return finish(address, operation, e.pairingError())
        }
        when {
            current == BluetoothDevice.BOND_BONDED -> finish(address, operation, null)
            current == BluetoothDevice.BOND_NONE && previous == BluetoothDevice.BOND_BONDING ->
                finish(address, operation, "Pairing was declined or failed")
        }
    }

    @Synchronized private fun onTimeout(address: String, operation: Pending) {
        finish(address, operation, "Pairing timed out")
    }

    private fun finish(address: String, operation: Pending, error: String?) {
        if (pending[address] !== operation) return
        pending.remove(address)
        operation.cancelWait()
        operation.completion(error)
    }

    /** Succeeds if the OS already reports no bond. Existing bonds are managed in Bluetooth settings. */
    @Synchronized fun removeAndWait(address: String, completion: (String?) -> Unit) {
        if (closed) return completion("Pairing manager is closed")
        val normalized = normalizeBluetoothAddress(address) ?: return completion("Invalid Bluetooth address")
        val current = try {
            platform.device(normalized).state()
        } catch (e: RuntimeException) {
            return completion(e.pairingError())
        }
        completion(when {
            normalized in pending -> "Pairing is already in progress"
            current == BluetoothDevice.BOND_NONE -> null
            else -> "Bond removal is unavailable"
        })
    }

    /** Returns whether the SDK started an OS bond removal. Use Bluetooth settings to remove an existing bond. */
    @Suppress("UNUSED_PARAMETER")
    fun remove(address: String): Boolean = false

    override fun close() {
        val cancelled = synchronized(this) {
            if (closed) return
            closed = true
            pending.values.toList().also { pending.clear() }
        }
        cancelled.forEach { it.cancelWait() }
        cancelled.forEach { it.completion("Pairing cancelled") }
    }

    private fun RuntimeException.pairingError(): String = when (this) {
        is SecurityException -> message ?: "Bluetooth permission denied"
        is IllegalArgumentException -> message ?: "Invalid Bluetooth address"
        else -> message ?: "Pairing could not start"
    }
}
