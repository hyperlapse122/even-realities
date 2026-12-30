package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.RingOwnership
import org.junit.Assert.*
import org.junit.Test

class OwnershipStoreTest {
    @Test fun ownershipRoundTripsAndPreservesUnsignedRevision() {
        val input = RingOwnership(ULong.MAX_VALUE, "02:45:76:00:01:01", "R1", true, "02:45:76:00:02:01", "G2")
        assertEquals(input, OwnershipStore.decode(OwnershipStore.encode(input)))
    }
    @Test fun malformedSavedOwnershipIsNotInvented() {
        assertNull(OwnershipStore.decode("{bad")); assertNull(OwnershipStore.decode("{\"revision\":\"-1\"}"))
        val input = RingOwnership(0u, null, null, false, null, null)
        assertEquals(input, OwnershipStore.decode(OwnershipStore.encode(input)))
    }
}
