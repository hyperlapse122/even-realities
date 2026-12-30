package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.G2Installation
import dev.h82.evenrealities.bindings.G2InstallationStatus
import org.junit.Assert.*
import org.junit.Test

class G2InstallationStatusTest {
    @Test fun acceptedAndUnknownAreNotPresentedAsConfirmed() {
        val accepted = installationLabel(G2Installation(G2InstallationStatus.ACCEPTED, "2.5.1.12", null))
        val unknown = installationLabel(G2Installation(G2InstallationStatus.UNAVAILABLE, "2.5.1.12", null))
        assertTrue(accepted.contains("not yet confirmed")); assertTrue(unknown.contains("could not be confirmed"))
    }
    @Test fun mismatchAndConfirmedShowReadback() {
        assertTrue(installationLabel(G2Installation(G2InstallationStatus.MISMATCH, "2.5.1.12", "2.5.0.1")).contains("2.5.0.1"))
        assertTrue(installationLabel(G2Installation(G2InstallationStatus.CONFIRMED, "2.5.1.12", "2.5.1.12")).contains("confirmed by device"))
    }
}
