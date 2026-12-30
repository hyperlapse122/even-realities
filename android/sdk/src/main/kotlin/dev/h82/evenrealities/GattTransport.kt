package dev.h82.evenrealities

class GattOperationException(val code: String, message: String) : Exception(message)

internal fun fitsGattWrite(size: Int, mtu: Int): Boolean = size >= 0 && mtu in 23..517 && size <= mtu - 3

internal const val DEVICE_NAME_CHARACTERISTIC = "00002a00-0000-1000-8000-00805f9b34fb"

data class G2OtaCapabilities(val supported: Boolean = false, val batch: Boolean = false)

enum class CharacteristicPresence { PRESENT, ABSENT, UNKNOWN }

/** Raw, asynchronous GATT operations consumed by a session. */
interface GattTransport : AutoCloseable {
    interface Listener {
        fun discovered(id: String, name: String, rssi: Int)
        /** Address is optional; an opaque transport peer ID is not necessarily a MAC address. */
        fun discoveredAddress(id: String, address: String) {}
        /** Supported only when verified by the current transport's peer metadata. */
        fun modeledRingBindingSupported(supported: Boolean) {}
        fun connected(id: String, generation: ULong, mtu: Int)
        fun disconnected(id: String, generation: ULong, error: String?)
        fun transportLost(id: String, generation: ULong, detail: String, retryable: Boolean) = disconnected(id, generation, detail)
        fun subscribed(id: String, generation: ULong, error: String?)
        fun wrote(id: String, generation: ULong, error: String?)
        fun notification(id: String, generation: ULong, characteristic: String, data: ByteArray)
        fun notification(id: String, generation: ULong, characteristic: String, data: ByteArray, sequence: ULong?) = notification(id, generation, characteristic, data)
        fun failure(message: String)
        /** Non-fatal malformed or unexpected transport input. */
        fun diagnostic(message: String) {}
    }
    val supportsBond: Boolean get() = false
    fun bond(id: String, completion: (String?) -> Unit) = completion("Bonding is unavailable")
    fun unbond(id: String, completion: (String?) -> Unit) = completion("Bond removal is unavailable")
    fun nowMillis(): Long = System.currentTimeMillis()
    fun negotiatedMtu(id: String): Int? = null
    /** Discovered service and characteristic UUIDs for the current link, if available. */
    fun discoveredGatt(id: String): Map<java.util.UUID, Set<java.util.UUID>>? = null
    /** Request an MTU; implementations report the negotiated value through the callback. */
    fun requestMtu(id: String, mtu: Int, completion: (Int?, GattOperationException?) -> Unit) =
        completion(null, GattOperationException("unsupported", "MTU requests are unavailable"))
    /** Reports discovered characteristics after connected; UNKNOWN is not proof of absence. */
    fun characteristicPresence(id: String, characteristic: String): CharacteristicPresence = CharacteristicPresence.UNKNOWN
    fun startScan(listener: Listener)
    fun stopScan()
    fun connect(id: String, generation: ULong, listener: Listener)
    fun connectFirmware(id: String, generation: ULong, listener: Listener) = connect(id, generation, listener)
    fun g2OtaCapabilities(id: String): G2OtaCapabilities = G2OtaCapabilities()
    fun supportsG2LeftMic(id: String): Boolean = false
    fun disconnect(id: String)
    fun subscribe(id: String, characteristic: String)
    fun read(id: String, characteristic: String, completion: (ByteArray?, GattOperationException?) -> Unit) =
        completion(null, GattOperationException("characteristic_not_readable", "Characteristic is not readable"))
    fun write(id: String, characteristic: String, value: ByteArray, withResponse: Boolean)
    fun writeOtaBlock(id: String, characteristic: String, value: ByteArray) = write(id, characteristic, value, false)
}
