package dev.h82.evenrealities.example

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.h82.evenrealities.bindings.ConnectionEmulatorSource
import dev.h82.evenrealities.bindings.ConnectionTarget
import dev.h82.evenrealities.bindings.decodeUserTarget
import dev.h82.evenrealities.bindings.encodeUserTarget
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNsdManager
import java.io.IOException
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConnectionCoordinatorTest {
    @Test fun discoveredSelectionProbesLatestAdvertisedPathAndRestoresSavedTarget() = runBlocking {
        val fixture = Fixture()
        fixture.coordinator().use { coordinator ->
            coordinator.initialize()
            assertEquals(ConnectionTarget.Hardware, coordinator.state.value.target)
            coordinator.startDiscovery()
            fixture.resolve("192.168.1.20")
            assertEquals("ws://192.168.1.20:47811/emu", coordinator.state.value.emulators.single().url)
            fixture.resolve("192.168.1.21")
            val row = coordinator.state.value.emulators.single()
            assertEquals("studio", row.id)
            val operation = async { coordinator.chooseEmulator(row.url, "abcd-2345", discovered = true) }
            val socket = fixture.nextProbe()
            assertEquals("ws://192.168.1.21:47811/emu", socket.url)
            assertEquals("Bearer ABCD2345", socket.authorization)
            assertEquals(ConnectionTarget.Hardware, coordinator.state.value.target)
            assertNull(fixture.saved)
            socket.accept()
            assertTrue(operation.await())
            assertTrue(socket.closed)
            val expected = ConnectionTarget.Emulator(socket.url, "ABCD2345", "studio", ConnectionEmulatorSource.MDNS)
            assertEquals(expected, coordinator.state.value.target)
            assertEquals(expected, decodeUserTarget(fixture.saved))
            fixture.coordinator().use { reopened ->
                reopened.initialize()
                assertEquals(expected, reopened.state.value.target)
            }
        }
    }

    @Test fun restoresManualTargetAndCanSwitchBackToHardware() = runBlocking {
        val fixture = Fixture(manual)
        fixture.coordinator().use { coordinator ->
            coordinator.initialize()
            assertEquals(manual, coordinator.state.value.target)
            assertTrue(coordinator.chooseHardware())
            assertEquals(ConnectionTarget.Hardware, coordinator.state.value.target)
            assertEquals(ConnectionTarget.Hardware, decodeUserTarget(fixture.saved))
        }
    }

    @Test fun leavingConnectionCancelsProbeAndIgnoresLateBridgeReply() = runBlocking {
        val fixture = Fixture(manual)
        fixture.coordinator().use { coordinator ->
            coordinator.initialize()
            coordinator.startDiscovery()
            val operation = async { coordinator.chooseEmulator("10.0.0.9", "ABCD2345", discovered = false) }
            val socket = fixture.nextProbe()
            assertTrue(coordinator.state.value.probing)
            assertFalse(coordinator.chooseHardware())
            socket.events.opened()
            coordinator.stopDiscovery()
            socket.accept()
            operation.join()
            assertTrue(socket.closed)
            assertFalse(coordinator.state.value.probing)
            assertEquals(manual, coordinator.state.value.target)
            assertEquals(manual, decodeUserTarget(fixture.saved))
            assertEquals(0, fixture.writes)
        }
    }

    @Test fun rejectedProbeExplainsFailureAndPreservesTarget() = runBlocking {
        val fixture = Fixture()
        fixture.coordinator().use { coordinator ->
            coordinator.initialize()
            val operation = async { coordinator.chooseEmulator("10.0.0.2", "ABCD2345", discovered = false) }
            val socket = fixture.nextProbe()
            socket.events.failed(401)
            assertFalse(operation.await())
            assertEquals("The bridge rejected the pairing code.", coordinator.state.value.error)
            assertFalse(coordinator.state.value.probing)
            assertEquals(ConnectionTarget.Hardware, coordinator.state.value.target)
            assertEquals(0, fixture.writes)
        }
    }

    @Test fun saveFailurePublishesHardwareAndKeepsTheErrorVisible() = runBlocking {
        val fixture = Fixture(manual).apply { failSave = true }
        fixture.coordinator().use { coordinator ->
            coordinator.initialize()
            assertFalse(coordinator.chooseHardware())
            assertEquals(ConnectionTarget.Hardware, coordinator.state.value.target)
            assertEquals("Connection changed for this session only. Could not securely save the connection.", coordinator.state.value.error)
            assertEquals(manual, decodeUserTarget(fixture.saved))
        }
    }

    @Test fun unreadableSavedConnectionStartsOnBluetoothAndSaysSo() = runBlocking {
        val fixture = Fixture(manual).apply { failLoad = true }
        fixture.coordinator().use { coordinator ->
            coordinator.initialize()
            assertTrue(coordinator.state.value.loaded)
            assertEquals(ConnectionTarget.Hardware, coordinator.state.value.target)
            assertNotNull(coordinator.state.value.error)
            fixture.failLoad = false
            assertTrue(coordinator.chooseHardware())
            assertEquals(ConnectionTarget.Hardware, decodeUserTarget(fixture.saved))
        }
    }

    @Test fun buildOverridePreventsUserSwitchesAndPersistence() = runBlocking {
        val fixture = Fixture(manual)
        fixture.coordinator { key ->
            when (key) {
                "EVEN_EMULATOR_WS_URL" -> "ws://127.0.0.1:9000/"
                "EVEN_EMULATOR_TOKEN" -> "build-token"
                else -> null
            }
        }.use { coordinator ->
            coordinator.initialize()
            val expected = ConnectionTarget.Emulator("ws://127.0.0.1:9000/", "build-token", "Build override", ConnectionEmulatorSource.BUILD)
            assertTrue(coordinator.state.value.locked)
            assertEquals(expected, coordinator.state.value.target)
            assertFalse(coordinator.chooseHardware())
            assertFalse(coordinator.chooseEmulator("10.0.0.9", "ABCD2345", discovered = false))
            assertEquals(expected, coordinator.state.value.target)
            assertTrue(fixture.probes.tryReceive().isFailure)
            assertEquals(0, fixture.writes)
        }
    }

    internal class Fixture(target: ConnectionTarget? = null) {
        private val context = RuntimeEnvironment.getApplication()
        val probes = Channel<Socket>(Channel.UNLIMITED)
        var saved = target?.let(::encodeUserTarget)
        var writes = 0
        var failSave = false
        var failLoad = false

        fun coordinator(environment: (String) -> String? = { null }) = ConnectionCoordinator(
            context,
            probeFactory = ProbeSocketFactory { url, authorization, events ->
                Socket(url, authorization, events).also { check(probes.trySend(it).isSuccess) }
            },
            environment = environment,
            loadTarget = { if (failLoad) throw IOException("damaged") else saved },
            saveTarget = {
                if (failSave) throw IOException("disk full")
                writes++
                saved = it
            },
        )

        suspend fun nextProbe(): Socket = withTimeout(5_000) { probes.receive() }

        @Suppress("DEPRECATION")
        fun lose() {
            val manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
            val shadow = Shadow.extract<ShadowNsdManager>(manager)
            val discovery = shadow.getDiscoveryListeners("_even-emu._tcp").orEmpty().single()
            discovery.onServiceLost(NsdServiceInfo().apply {
                serviceName = "studio"
                serviceType = "_even-emu._tcp"
            })
        }

        fun resolve(host: String) {
            val manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
            val shadow = Shadow.extract<ShadowNsdManager>(manager)
            val discovery = shadow.getDiscoveryListeners("_even-emu._tcp").orEmpty().single()
            val service = NsdServiceInfo().apply {
                serviceName = "studio"
                serviceType = "_even-emu._tcp"
                this.host = InetAddress.getByName(host)
                port = 47811
                setAttribute("v", "1")
                setAttribute("path", "/emu")
                setAttribute("backend", "renode")
                setAttribute("fw", "1")
            }
            discovery.onServiceFound(service)
            shadow.getResolveListeners(service).orEmpty().last().onServiceResolved(service)
        }
    }

    internal class Socket(val url: String, val authorization: String, val events: ProbeSocketEvents) : ProbeSocket {
        var closed = false
        override fun send(text: String) = true
        override fun close() { closed = true }

        fun accept() {
            events.opened()
            events.message("""{"type":"response","requestId":"1","command":"scan_start","result":{"scanning":true,"advertisements":[{"emulator":{"backend":"renode","executesFirmware":true}}]}}""")
            events.message("""{"type":"response","requestId":"2","command":"scan_stop","result":{"scanning":false}}""")
        }
    }

    private companion object {
        val manual = ConnectionTarget.Emulator("ws://10.0.0.2:47811/", "ABCD2345", "Manual emulator", ConnectionEmulatorSource.MANUAL)
    }
}
