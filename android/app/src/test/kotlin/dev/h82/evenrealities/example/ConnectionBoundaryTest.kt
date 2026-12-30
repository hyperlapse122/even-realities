package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

private class FakeProbeFactory : ProbeSocketFactory {
    lateinit var events: ProbeSocketEvents
    val sent = mutableListOf<String>()
    var closed = false
    var authorization = ""
    override fun open(url: String, authorization: String, events: ProbeSocketEvents): ProbeSocket {
        this.events = events; this.authorization = authorization
        return object : ProbeSocket { override fun send(text: String): Boolean { sent += text; return true }; override fun close() { closed = true } }
    }
}
class ConnectionBoundaryTest {
    @Test fun sharedTargetPolicyNormalizesAddressAndPairingCode() {
        assertEquals("ws://localhost:47811/", parseBridgeAddress("localhost"))
        assertNull(parseBridgeAddress("https://localhost/"))
        assertEquals("01234567", parsePairingCode("O1-234 567"))
        assertNull(parsePairingCode("short"))
        assertEquals(ConnectionTarget.Hardware, selectConnection(null, null).target)
        val target = ConnectionTarget.Emulator("ws://localhost:47811/", "01234567", "Manual emulator", ConnectionEmulatorSource.MANUAL)
        assertEquals(target, selectConnection(null, encodeUserTarget(target)).target)
    }
    @Test fun probeClosesBeforePublishingAcceptedResult() = runBlocking {
        val fake = FakeProbeFactory()
        val result = async(start = CoroutineStart.UNDISPATCHED) { probeEmulatorBridge("ws://localhost:47811/", "01234567", fake) }
        fake.events.opened(); assertEquals("scan_start", JSONObject(fake.sent.single()).getString("type"))
        fake.events.message("""{"type":"response","requestId":"1","command":"scan_start","result":{"scanning":true,"advertisements":[{"emulator":{"backend":"renode","executesFirmware":true}}]}}""")
        assertEquals("scan_stop", JSONObject(fake.sent.last()).getString("type"))
        fake.events.message("""{"type":"response","requestId":"2","command":"scan_stop","result":{"scanning":false}}""")
        assertEquals(BridgeProbeResult.Accepted, result.await()); assertTrue(fake.closed)
    }
    @Test fun rejectedProbeClosesAndDoesNotExposeCredential() = runBlocking {
        val fake = FakeProbeFactory()
        val result = async(start = CoroutineStart.UNDISPATCHED) { probeEmulatorBridge("ws://localhost:47811/", "01234567", fake) }
        fake.events.failed(401)
        val rejected = result.await() as BridgeProbeResult.Rejected
        assertTrue(fake.closed); assertFalse(rejected.message.contains("01234567"))
    }
    @Test fun cancelledProbeClosesSocket() = runBlocking {
        val fake = FakeProbeFactory()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { probeEmulatorBridge("ws://localhost:47811/", "01234567", fake) }
        job.cancelAndJoin(); assertTrue(fake.closed)
    }
}
