package dev.h82.evenrealities.example

import org.junit.Assert.*
import org.junit.Test

class TranscribeControlsTest {
    @Test fun failedCloseKeepsControlsUntilMatchingAcknowledgement() {
        val pending = transcribeControls(ready = true, active = true, closePhase = "PENDING")
        assertTrue(pending.canStop); assertFalse(pending.canPauseResume)
        val failed = transcribeControls(ready = true, active = true, closePhase = "FAILED")
        assertTrue(failed.canStop); assertTrue(failed.canPauseResume); assertTrue(failed.status.contains("Retry"))
        val confirmed = transcribeControls(ready = true, active = false, closePhase = "CONFIRMED")
        assertFalse(confirmed.canStop); assertFalse(confirmed.canPauseResume)
        assertTrue(confirmed.status.contains("closed"))
    }
    @Test fun disconnectedDeviceCannotUseControls() {
        val state = transcribeControls(ready = false, active = true, closePhase = "FAILED")
        assertFalse(state.canStop); assertFalse(state.canPauseResume)
    }
}
