package dev.h82.evenrealities.example

import org.junit.Assert.*
import org.junit.Test

class MicCaptureTest {
    @Test fun ringRetainsNewestBytesAcrossWrapAndOversizedPackets() {
        val ring = PcmRing(4)
        ring.append(byteArrayOf(1, 2, 3)); ring.append(byteArrayOf(4, 5))
        assertArrayEquals(byteArrayOf(2, 3, 4, 5), ring.snapshot())
        ring.append(byteArrayOf(6, 7, 8, 9, 10)); assertArrayEquals(byteArrayOf(7, 8, 9, 10), ring.snapshot())
        ring.clear(); assertEquals(0, ring.snapshot().size)
    }
    @Test fun tracksSequenceAndResyncWithoutCreatingPcm() {
        val capture = GlassesMicCapture(4)
        capture.record(byteArrayOf(0xcc.toByte(), 10), null, 1000, "invalid_length")
        capture.record(byteArrayOf(0xcc.toByte(), 12), null, 1010, "invalid_length")
        capture.record(byteArrayOf(0xcd.toByte(), 40), null, 1020, "invalid_length")
        val state = capture.record(byteArrayOf(0xcc.toByte(), 42), null, 1030, "invalid_length")
        assertEquals(4L, state.packets); assertEquals(2L, state.dropped); assertEquals(1L, state.resets)
        assertEquals(0L, state.pcmBytes); assertNull(state.lastPacketHash); assertTrue(state.waveform.isEmpty())
        capture.record(byteArrayOf(1, 2), byteArrayOf(0, 0, 0, -128), 1040)
        assertEquals(listOf(0.0, 1.0), capture.snapshot().waveform)
        val reset = capture.reset(); assertEquals(5L, reset.packets); assertEquals(0L, reset.pcmBytes)
        assertEquals(0, capture.pcm().size)
    }
    @Test fun vadSegmentContainsOnlyAudioBetweenStartAndEnd() {
        val segment = SpeechSegment(4)
        segment.append(byteArrayOf(9)); assertNull(segment.finish())
        segment.begin(); segment.append(byteArrayOf(1, 2, 3)); segment.append(byteArrayOf(4, 5))
        assertArrayEquals(byteArrayOf(2, 3, 4, 5), segment.finish())
        segment.begin(); segment.append(byteArrayOf(7)); segment.cancel(); assertNull(segment.finish())
    }
    @Test fun rawPacketsAreBoundedCopiedAndClearedOnReset() {
        val capture = GlassesMicCapture()
        val packet = byteArrayOf(0xcc.toByte(), 1)
        repeat(70) { packet[1] = it.toByte(); capture.record(packet, null, it.toLong()) }
        packet[1] = 99
        val raw = capture.rawPackets()
        assertEquals(64, raw.size); assertEquals(6, raw.first()[1].toInt()); assertEquals(69, raw.last()[1].toInt())
        raw.first()[1] = 88; assertEquals(6, capture.rawPackets().first()[1].toInt())
        capture.reset(); assertTrue(capture.rawPackets().isEmpty()); assertEquals(70L, capture.snapshot().packets)
    }
}
