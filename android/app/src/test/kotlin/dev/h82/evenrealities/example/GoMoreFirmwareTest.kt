package dev.h82.evenrealities.example

import android.os.Looper
import dev.h82.evenrealities.EmulatorGattTransport
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.LinkPhase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap

/** The ring key through the real session and the original ring firmware. Only the encrypted file is replaced. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoMoreFirmwareTest {
    private val saved = ConcurrentHashMap<String, String>()
    private val store = object : GoMoreSecretStore {
        override fun load(identity: String) = saved[identity]
        override fun save(identity: String, key: String) { saved[identity] = key }
    }
    private fun until(what: String, state: () -> String = { "" }, condition: () -> Boolean) {
        val limit = System.nanoTime() + 45_000_000_000
        while (!condition()) {
            assertTrue("Timed out: $what ${state()}", System.nanoTime() < limit)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }
    /** One run of the app: a new session and a new coordinator that only share [store]. */
    private fun FirmwareHost.run(use: (EvenRealities, GoMoreKeyCoordinator) -> Unit) =
        EvenRealities(EmulatorGattTransport(url, pairingCode)).use { sdk ->
            GoMoreKeyCoordinator(sdk, store).use { keys ->
                sdk.startScan()
                until("ring found") { sdk.snapshot.value.devices.any { it.role == DeviceRole.R1 } }
                sdk.connect(DeviceRole.R1, sdk.snapshot.value.devices.first { it.role == DeviceRole.R1 }.deviceId)
                until("ring ready") { sdk.snapshot.value.links.any { it.role == DeviceRole.R1 && it.phase == LinkPhase.READY } }
                use(sdk, keys)
            }
        }
    private fun FirmwareHost.received(since: Long, key: String) =
        writes("r1", "", since).any { key.toByteArray().joinToString("") { byte -> "%02x".format(byte) } in it }

    @Test fun acknowledgedKeysAreSavedAndSentAgainAfterARestart() {
        FirmwareHost.start().use { ring ->
            // This firmware reports that it already has a key, so setup does not send one by itself.
            ring.run { sdk, keys ->
                until("generated key is saved", { "${keys.status.value} ${sdk.goMoreSetup.value}" }) {
                    keys.submit("action.glassapps.ring-activate-go-more-local", "")
                    saved.size == 2
                }
            }
            val generated = saved.values.toSet().single()
            assertEquals(64, generated.length)

            val restarted = ring.mark()
            ring.run { _, keys ->
                until("generated key is sent again") {
                    keys.submit("action.glassapps.ring-activate-go-more-local", "")
                    ring.received(restarted, generated)
                }
                val typed = "k".repeat(64)
                until("typed key is saved") {
                    keys.submit("action.glassapps.ring-set-go-more-pkey", typed)
                    saved.values.toSet() == setOf(typed)
                }
                assertTrue(ring.received(restarted, typed))
            }

            val again = ring.mark()
            ring.run { sdk, keys ->
                until("typed key is preferred") {
                    keys.submit("action.glassapps.ring-send-offline-algo-key", "")
                    ring.received(again, "k".repeat(64))
                }
                assertFalse(ring.received(again, generated))
                until("settings are read") { sdk.goMoreSetup.value.confirmedKeyAttemptId != null }
                assertFalse((sdk.logs.value.toString() + sdk.sessionReport.value + sdk.snapshot.value).contains("k".repeat(64)))
            }
        }
    }
}
