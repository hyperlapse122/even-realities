package dev.h82.evenrealities.example

import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.round

/** Bounded snapshots of 16 kHz mono signed 16-bit little-endian PCM. */
internal class PcmRing(capacity: Int = 256 * 1024) {
    private val bytes = ByteArray(capacity.also { require(it >= 0) })
    private var start = 0
    private var length = 0
    @Synchronized fun clear() { start = 0; length = 0 }
    @Synchronized fun append(data: ByteArray) {
        if (bytes.isEmpty() || data.isEmpty()) return
        if (data.size >= bytes.size) {
            data.copyInto(bytes, 0, data.size - bytes.size); start = 0; length = bytes.size; return
        }
        for (byte in data) {
            if (length == bytes.size) { bytes[start] = byte; start = (start + 1) % bytes.size }
            else { bytes[(start + length) % bytes.size] = byte; length++ }
        }
    }
    @Synchronized fun size(): Int = length
    @Synchronized fun snapshot(): ByteArray = ByteArray(length) { bytes[(start + it) % bytes.size] }
}
internal fun pcmWaveform(pcm: ByteArray, buckets: Int = 32): List<Double> {
    if (pcm.size < 2 || buckets <= 0) return emptyList()
    val samples = pcm.size / 2
    val perBucket = maxOf(1, samples / buckets)
    return (0 until buckets).mapNotNull { bucket ->
        val start = bucket * perBucket
        if (start >= samples) null else {
            val peak = (start until minOf(samples, start + perBucket)).maxOf { i ->
                val value = ((pcm[i * 2].toInt() and 255) or (pcm[i * 2 + 1].toInt() shl 8)).toShort().toInt()
                abs(value) / 32768.0
            }
            round(peak * 1000) / 1000
        }
    }
}
internal data class MicStats(val packets: Long = 0, val bytes: Long = 0, val lastSeq: Int? = null,
    val dropped: Long = 0, val resets: Long = 0, val pcmBytes: Long = 0, val pcmRingBytes: Int = 0,
    val lastAtMs: Long? = null, val lastPacketHash: String? = null, val waveform: List<Double> = emptyList(), val error: String? = null)
internal class GlassesMicCapture(capacity: Int = 256 * 1024) {
    private val ring = PcmRing(capacity)
    private var stats = MicStats()
    private val mutableStats = kotlinx.coroutines.flow.MutableStateFlow(stats)
    val states: kotlinx.coroutines.flow.StateFlow<MicStats> = mutableStats
    private val raw = ArrayDeque<ByteArray>()
    @Synchronized fun rawPackets(): List<ByteArray> = raw.map { it.copyOf() }
    @Synchronized fun snapshot(): MicStats = stats
    @Synchronized fun pcm(): ByteArray = ring.snapshot()
    @Synchronized fun record(packet: ByteArray, pcm: ByteArray?, now: Long, error: String? = null): MicStats {
        if (packet.size < 2) return stats
        raw.addLast(packet.copyOf())
        if (raw.size > 64) raw.removeFirst()
        val marker = packet[0].toInt() and 255
        val resync = packet.size != 205 && marker == 0xcd
        val seq = if (packet.size == 205) packet[204].toInt() and 255 else if (marker == 0xcc || resync) packet[1].toInt() and 255 else null
        var last = stats.lastSeq
        var dropped = stats.dropped
        if (!resync && seq != null && last != null) {
            val gap = (seq - last - 1) and 255
            if (gap <= 127) { dropped += gap; last = seq }
        } else if (seq != null) last = seq
        if (pcm != null) ring.append(pcm)
        val hash = pcm?.let { MessageDigest.getInstance("SHA-256").digest(it).joinToString("") { byte -> "%02x".format(byte.toInt() and 255) } }
        stats = stats.copy(packets = stats.packets + 1, bytes = stats.bytes + packet.size, lastSeq = last,
            dropped = dropped, resets = stats.resets + if (resync) 1 else 0,
            pcmBytes = stats.pcmBytes + (pcm?.size ?: 0), pcmRingBytes = ring.size(),
            lastAtMs = now, lastPacketHash = hash, waveform = pcm?.let { pcmWaveform(it) }.orEmpty(), error = error)
        mutableStats.value = stats
        return stats
    }
    @Synchronized fun reset(): MicStats {
        ring.clear(); raw.clear()
        stats = stats.copy(pcmBytes = 0, pcmRingBytes = 0, lastPacketHash = null, waveform = emptyList(), error = null)
        mutableStats.value = stats
        return stats
    }
}

/** Captures only PCM between firmware VAD start and end events. */
internal class SpeechSegment(capacity: Int = 256 * 1024) {
    private val ring = PcmRing(capacity)
    private var active = false
    @Synchronized fun begin() { ring.clear(); active = true }
    @Synchronized fun append(pcm: ByteArray) { if (active) ring.append(pcm) }
    @Synchronized fun finish(): ByteArray? { if (!active) return null; active = false; return ring.snapshot() }
    @Synchronized fun cancel() { active = false; ring.clear() }
}
internal data class VadCapture(val sequence: Long, val pcm: ByteArray)
