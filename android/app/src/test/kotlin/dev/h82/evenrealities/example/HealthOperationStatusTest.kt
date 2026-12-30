package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.R1ActionPhase
import dev.h82.evenrealities.bindings.R1ActionErrorCode
import org.junit.Assert.assertEquals
import org.junit.Test

class HealthOperationStatusTest {
    @Test fun typedErrorsRemainDistinct() {
        assertEquals("Ring operation timed out waiting for confirmation.", healthOperationLabel(R1ActionPhase.FAILED, null, R1ActionErrorCode.ACK_TIMEOUT))
        assertEquals("Ring rejected the operation.", healthOperationLabel(R1ActionPhase.FAILED, null, R1ActionErrorCode.ACK_REJECTED))
        assertEquals("This ring firmware does not support the operation.", healthOperationLabel(R1ActionPhase.FAILED, null, R1ActionErrorCode.UNSUPPORTED))
    }
    @Test fun submittedIsNotPresentedAsConfirmed() {
        val submitted = R1ActionPhase.valueOf("SUBMITTED")
        assertEquals("Ring write submitted; awaiting device confirmation", healthOperationLabel(submitted, null))
    }
    @Test fun disconnectedPendingOperationIsShownAsFailed() {
        assertEquals("Ring operation failed: R1 disconnected", healthOperationLabel(R1ActionPhase.CANCELLED, "R1 disconnected"))
        assertEquals("Ring operation cancelled", healthOperationLabel(R1ActionPhase.CANCELLED, null))
    }
}
