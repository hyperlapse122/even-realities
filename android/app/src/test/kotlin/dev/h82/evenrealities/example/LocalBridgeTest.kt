package dev.h82.evenrealities.example

import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.GattTraffic
import dev.h82.evenrealities.GattTransport
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.LinkPhase
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.BindException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class LocalBridgeTest {
    @Test fun repliesAreSerializedAndIdsStayExact() {
        InMemoryBridge().use { fixture ->
            fixture.bridge.start()
            val client = fixture.connect()
            client.feed("""{"id":1,"cmd":"pi""")
            client.feed("ng\"}\r\n\n")
            client.feed("""{"id":9007199254740993,"cmd":"ping"}""" + "\n" +
                """{"id":"a","cmd":"ping"}""" + "\n")
            client.endInput()
            assertEquals("""{"id":1,"ok":true,"result":"pong"}""", client.reply())
            assertEquals("""{"id":9007199254740993,"ok":true,"result":"pong"}""", client.reply())
            assertEquals("""{"id":"a","ok":true,"result":"pong"}""", client.reply())
            client.awaitClosed()
            assertTrue(client.lines.isEmpty())
        }
    }

    @Test fun rejectsInvalidRequests() = runBlocking {
        LocalBleBridge(TestHost()).use { bridge ->
            listOf("{nope", "{cmd:'ping'}", """{"cmd":"ping",}""", "{} trailing", "{}\u0000").forEach {
                val reply = JSONObject(bridge.handle(it))
                assertFalse(reply.getBoolean("ok"))
                assertTrue(reply.isNull("id"))
                assertEquals("parse_error", reply.getString("code"))
            }
            assertEquals("""{"id":null,"ok":false,"code":"bad_request","error":"request must be a JSON object"}""", bridge.handle("[1]"))
            assertEquals("""{"id":2,"ok":false,"code":"bad_request","error":"missing cmd"}""", bridge.handle("""{"id":2}"""))
            assertEquals("bad_request", JSONObject(bridge.handle("""{"id":3,"cmd":"  "}""")).getString("code"))
            assertEquals("""{"id":4,"ok":false,"code":"unknown_command","error":"unknown cmd: reboot (supported: ping, status, connections, logs, send)"}""",
                bridge.handle("""{"id":4,"cmd":"reboot"}"""))
        }
    }

    @Test fun rejectsBadSendArgumentsWithoutWriting() = runBlocking {
        val gatt = BridgeGatt()
        EvenRealities(gatt).use { session ->
            LocalBleBridge(SessionBridgeHost(session)).use { bridge ->
                suspend fun send(fields: String) = JSONObject(bridge.handle("""{"id":1,"cmd":"send",$fields}"""))
                suspend fun assertError(fields: String, code: String, message: String? = null) {
                    val reply = send(fields)
                    assertEquals(1, reply.getInt("id"))
                    assertFalse(reply.getBoolean("ok"))
                    assertEquals(code, reply.getString("code"))
                    if (message != null) assertEquals(message, reply.getString("error"))
                }
                assertError(""""data":"01"""", "missing_arg", "role is required (g2, g2_left, r1)")
                assertError(""""role":"  ","data":"01"""", "missing_arg")
                assertError(""""role":"g2","data":"abc"""", "bad_hex", "data must be an even-length hex string")
                assertError(""""role":"g2","data":"zz"""", "bad_hex")
                assertError(""""role":"g2","data":""""", "empty_data", "data to send is empty")
                assertError(""""role":"g2","data":7""", "empty_data")
                assertError(""""role":"glasses","data":"01"""", "unknown_role", "Unknown role: glasses (use: g2, g2_left, r1)")
                assertError(""""channel":"ring","data":"01"""", "not_connected", "No r1 connection. Connect first from the app Devices tab")
                assertTrue(gatt.writes.isEmpty())
            }
        }
    }

    @Test fun bindFailureCanBeRetriedAndCloseIsFinal() {
        val server = TestServer(9000)
        val attempts = mutableListOf<Int>()
        val bridge = LocalBleBridge(TestHost()) { port ->
            attempts += port
            if (attempts.size == 1) throw BindException("Address already in use")
            server
        }
        bridge.use {
            assertFalse(bridge.state.value.running)
            bridge.start()
            assertEquals(LocalBridgeState(error = "Failed to bind localhost:8765: Address already in use"), bridge.state.value)
            bridge.start(9000)
            bridge.start(1234)
            assertEquals(LocalBridgeState(true, 9000), bridge.state.value)
            bridge.stop()
            bridge.stop()
            assertEquals(LocalBridgeState(port = 9000), bridge.state.value)
            assertEquals(1, server.closeCalls)
            assertEquals(listOf("BRIDGE_STOPPED", "BRIDGE_STARTED", "BRIDGE_ERROR"), bridge.activity.value.map { it.label })
            assertEquals("Failed to bind localhost:8765: Address already in use", bridge.activity.value.last().summary)
        }
        bridge.start(8765)
        assertEquals(listOf(8765, 9000), attempts)
    }

    @Test fun failedCustomPortIsReportedInServerState() {
        LocalBleBridge(TestHost()) { throw BindException("Address already in use") }.use { bridge ->
            bridge.start(9000)
            assertEquals(LocalBridgeState(port = 9000, error = "Failed to bind localhost:9000: Address already in use"),
                bridge.state.value)
        }
    }

    @Test fun statusCombinesServerStateWithLiveSdkLinks() = runBlocking {
        val gatt = BridgeGatt()
        EvenRealities(gatt).use { session ->
            InMemoryBridge(SessionBridgeHost(session)).use { fixture ->
                fixture.bridge.start(9000)
                val client = fixture.connect()
                fun request(cmd: String): JSONObject {
                    client.feed("""{"id":7,"cmd":"$cmd"}""" + "\n")
                    return JSONObject(client.reply()).run {
                        assertEquals(7, getInt("id"))
                        assertTrue(getBoolean("ok"))
                        getJSONObject("result")
                    }
                }
                assertEquals(0, request("connections").getJSONArray("connections").length())
                session.startScan()
                withTimeout(3_000) { session.snapshot.first { it.scanning && it.devices.size == 2 } }
                assertTrue(request("status").getBoolean("scanning"))
                session.stopScan()
                gatt.attachLeft(session)
                session.connect(DeviceRole.G2_RIGHT, "right")
                gatt.takeSubscription()
                withTimeout(3_000) { session.snapshot.first { state ->
                    state.links.any { it.role == DeviceRole.G2_RIGHT && it.phase == LinkPhase.SUBSCRIBING }
                } }
                val status = request("status")
                assertEquals(setOf("running", "port", "clients", "adapterPresent", "adapterEnabled",
                    "permissionsGranted", "scanning", "g2", "r1", "connections"), status.keys().asSequence().toSet())
                assertTrue(status.getBoolean("running"))
                assertEquals(9000, status.getInt("port"))
                assertEquals(1, status.getInt("clients"))
                assertFalse(status.getBoolean("scanning"))
                for (key in listOf("adapterPresent", "adapterEnabled", "permissionsGranted")) {
                    assertSame(JSONObject.NULL, status.get(key))
                }
                val g2 = status.getJSONObject("g2")
                assertEquals("right", g2.getString("address"))
                assertEquals("Even G2_S21_R_0201", g2.getString("name"))
                assertEquals("subscribing", g2.getString("stage"))
                assertFalse(g2.getBoolean("ready"))
                assertFalse(g2.getBoolean("authorized"))
                assertEquals("left", g2.getString("leftAddress"))
                assertTrue(g2.getBoolean("leftConnected"))
                val r1 = status.getJSONObject("r1")
                assertSame(JSONObject.NULL, r1.get("address"))
                assertFalse(r1.getBoolean("ready"))
                assertFalse(r1.getBoolean("linkedToGlasses"))

                val connections = status.getJSONArray("connections")
                assertEquals(connections.toString(), request("connections").getJSONArray("connections").toString())
                assertEquals(2, connections.length())
                val right = connections.getJSONObject(0)
                val expectedRight = JSONObject("""
                    {"role":"g2","aliases":["g2","g2_r","g2r","right"],
                    "label":"G2 right (R) command channel","address":"right","name":"Even G2_S21_R_0201",
                    "ready":false,"connected":true,"stage":"subscribing","mtu":247,
                    "serviceUuid":"00002760-08c2-11e1-9073-0e8ac72e5450",
                    "writeUuid":"00002760-08c2-11e1-9073-0e8ac72e5401",
                    "notifyUuid":"00002760-08c2-11e1-9073-0e8ac72e5402","rawNotifyUuid":null}
                """.trimIndent())
                assertEquals(expectedRight.keys().asSequence().toSet(), right.keys().asSequence().toSet())
                expectedRight.keys().forEach { key -> assertEquals(key, expectedRight.get(key).toString(), right.get(key).toString()) }
                assertEquals("g2_left", connections.getJSONObject(1).getString("role"))
            }
        }
    }

    @Test fun rejectsFifthClientAndFlushesTerminalFrameErrorAfterReplies() {
        InMemoryBridge().use { fixture ->
            fixture.bridge.start()
            val clients = List(4) { fixture.connect() }
            val rejected = fixture.connect()
            assertEquals("too_many_clients", JSONObject(rejected.reply()).getString("code"))
            rejected.awaitClosed()
            val client = clients.first()
            client.feed(byteArrayOf(0xc3.toByte(), '\n'.code.toByte()))
            client.feed("""{"id":"ready","cmd":"ping"}""" + "\n")
            client.feed(ByteArray(65_537) { 'x'.code.toByte() })
            assertEquals("parse_error", JSONObject(client.reply()).getString("code"))
            assertEquals("ready", JSONObject(client.reply()).getString("id"))
            assertEquals("line_too_long", JSONObject(client.reply()).getString("code"))
            client.awaitClosed()
            fixture.bridge.stop()
            clients.forEach { it.awaitClosed() }
            assertEquals(0, fixture.bridge.state.value.clients)
        }
    }

    @Test fun clientSlotIsFreeBeforeThePeerSeesTheConnectionEnd() {
        InMemoryBridge().use { fixture ->
            fixture.bridge.start()
            val counted = CompletableDeferred<Int>()
            val client = fixture.connect { counted.complete(fixture.bridge.state.value.clients) }
            client.feed("""{"id":1,"cmd":"ping"}""" + "\n")
            assertEquals(1, JSONObject(client.reply()).getInt("id"))
            assertEquals(1, fixture.bridge.state.value.clients)
            client.endInput()
            client.awaitClosed()
            assertEquals(0, runBlocking { counted.await() })
        }
    }

    @Test fun logsClampLimitsAndTrafficHistoryIsNewestFirst() = runBlocking {
        InMemoryBridge().use { fixture ->
            val bridge = fixture.bridge
            bridge.start()
            repeat(305) { bridge.publishTraffic(traffic(it.toLong())) }
            suspend fun logs(fields: String) = JSONObject(bridge.handle("""{"cmd":"logs"$fields}"""))
                .getJSONObject("result").getJSONArray("logs")
            val newest = logs("").getJSONObject(0)
            assertEquals(setOf("id", "time", "dir", "tag", "summary", "hex"), newest.keys().asSequence().toSet())
            assertTrue(newest.getString("time").matches(Regex("""\d\d:\d\d:\d\d\.\d{3}""")))
            assertEquals(305L, newest.getLong("id"))
            assertEquals(304L, logs("").getJSONObject(1).getLong("id"))
            assertEquals(50, logs("").length())
            assertEquals(1, logs(""","limit":0""").length())
            assertEquals(1, logs(""","limit":1.9""").length())
            assertEquals(50, logs(""","limit":"5"""").length())
            assertEquals(300, logs(""","limit":4294967296""").length())
            assertEquals(6L, logs(""","limit":300""").getJSONObject(299).getLong("id"))
            assertEquals("[redacted]", newest.getString("hex"))
            bridge.stop()
            bridge.publishTraffic(traffic(305))
            assertEquals(0, logs("").length())
        }
    }

    @Test fun streamsSdkTrafficOnlyDuringActiveClientSubscriptions() = runBlocking {
        val gatt = BridgeGatt()
        EvenRealities(gatt).use { session ->
            session.startScan()
            withTimeout(3_000) { session.snapshot.first { it.devices.isNotEmpty() } }
            val generation = gatt.attachLeft(session)
            InMemoryBridge(SessionBridgeHost(session)).use { fixture ->
                val bridge = fixture.bridge
                bridge.observe(session)
                bridge.start()
                suspend fun notifyWhileIdle(value: Byte) {
                    session.startScan()
                    withTimeout(3_000) { session.snapshot.first { it.scanning } }
                    gatt.listener.notification("left", generation, LEFT_RENDER_NOTIFY, byteArrayOf(value))
                    session.stopScan()
                    withTimeout(3_000) { session.snapshot.first { !it.scanning } }
                }
                notifyWhileIdle(7)
                val client = fixture.connect()
                client.feed("""{"id":1,"cmd":"send","role":"left","data":"01"}""" + "\n")
                assertArrayEquals(byteArrayOf(1), gatt.takeWrite().bytes)
                val tx = JSONObject(client.reply())
                assertEquals("traffic", tx.getString("event"))
                assertEquals("tx", tx.getString("direction"))
                assertEquals(1, tx.getInt("len"))
                assertEquals("[redacted]", tx.getString("data"))
                gatt.listener.wrote("left", generation, null)
                assertEquals(1, JSONObject(client.reply()).getInt("id"))
                gatt.listener.notification("left", generation, LEFT_RENDER_NOTIFY, byteArrayOf(0xcc.toByte(), 8, 0))
                val rx = JSONObject(client.reply())
                assertEquals("rx", rx.getString("direction"))
                assertEquals("[redacted]", rx.getString("data"))
                assertEquals("mic marker=0xcc seq=8 len=3", rx.getString("summary"))
                client.endInput()
                withTimeout(3_000) { bridge.state.first { it.clients == 0 } }

                notifyWhileIdle(9)
                val next = fixture.connect()
                next.feed("""{"id":2,"cmd":"logs"}""" + "\n")
                val logs = JSONObject(next.reply()).getJSONObject("result").getJSONArray("logs")
                assertEquals(2, logs.length())
                assertEquals("[redacted]", logs.getJSONObject(0).getString("hex"))
                bridge.stop()
                bridge.start()
                val restarted = fixture.connect()
                restarted.feed("""{"id":3,"cmd":"ping"}""" + "\n")
                assertEquals("pong", JSONObject(restarted.reply()).getString("result"))
                gatt.listener.notification("left", generation, LEFT_RENDER_NOTIFY, byteArrayOf(0xcc.toByte(), 10, 0))
                assertEquals("mic marker=0xcc seq=10 len=3", JSONObject(restarted.reply()).getString("summary"))
            }
        }
    }

    @Test fun streamsValidTrafficToCurrentClientsWithoutReplayingHistory() {
        InMemoryBridge().use { fixture ->
            fixture.bridge.start()
            fixture.bridge.publishTraffic(traffic(100))
            val client = fixture.connect()
            client.feed("""{"cmd":"ping"}""" + "\n")
            assertEquals("pong", JSONObject(client.reply()).getString("result"))

            fixture.bridge.publishTraffic(traffic(101).copy(direction = "invalid"))
            fixture.bridge.publishTraffic(traffic(102).copy(characteristic = ""))
            fixture.bridge.publishTraffic(traffic(103).copy(direction = "tx", data = byteArrayOf(0x0a, 0x0b)))
            fixture.bridge.publishTraffic(traffic(104).copy(data = byteArrayOf(0xff.toByte())))
            val tx = JSONObject(client.reply())
            assertEquals("traffic", tx.getString("event"))
            assertEquals("tx", tx.getString("direction"))
            assertEquals(103L, tx.getLong("ts"))
            assertEquals("r1", tx.getString("role"))
            assertEquals("peer", tx.getString("address"))
            assertEquals("bae80001-4f05-4503-8e65-3af1f7329d1f", tx.getString("service"))
            assertEquals("bae80012-4f05-4503-8e65-3af1f7329d1f", tx.getString("characteristic"))
            assertEquals(2, tx.getInt("len"))
            assertEquals("[redacted]", tx.getString("data"))
            assertEquals("ring 2B", tx.getString("summary"))
            val rx = JSONObject(client.reply())
            assertEquals("rx", rx.getString("direction"))
            assertEquals("[redacted]", rx.getString("data"))
            fixture.bridge.publishTraffic(GattTraffic("rx", DeviceRole.G2_LEFT, "peer-left", "00002760-08c2-11e1-9073-0e8ac72e6402", byteArrayOf(0xcc.toByte(), 7, 9), 105))
            val mic = JSONObject(client.reply())
            assertEquals("mic marker=0xcc seq=7 len=3", mic.getString("summary"))
            assertEquals("[redacted]", mic.getString("data"))
            val pair = dev.h82.evenrealities.bindings.r1CommandFrame(1u, 0u, 7u, byteArrayOf(0x11, 0x22), 1u, 2u)
            val reply = dev.h82.evenrealities.bindings.r1CommandFrame(1u, 0u, 7u, byteArrayOf(0x33, 0x44), 1u, 0u)
            for ((direction, payload) in listOf("tx" to pair, "rx" to reply)) {
                fixture.bridge.publishTraffic(GattTraffic(direction, DeviceRole.R1, "r1", "bae80012-4f05-4503-8e65-3af1f7329d1f", payload, 106))
                val protected = JSONObject(client.reply())
                assertEquals("[redacted]", protected.getString("data"))
                assertFalse(protected.getString("summary").contains("1122")); assertFalse(protected.getString("summary").contains("3344"))
            }
            val auth = dev.h82.evenrealities.bindings.g2DeviceAuthFrames(1u, 247u, 1u).first()
            fixture.bridge.publishTraffic(GattTraffic("tx", DeviceRole.G2_RIGHT, "g2_r", "00002760-08c2-11e1-9073-0e8ac72e5401", auth, 107))
            assertEquals("[redacted]", JSONObject(client.reply()).getString("data"))
        }
    }

    @Test fun stoppingCancelsPendingClientWorkAndRestartKeepsClientsIsolated() {
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val host = object : TestHost() {
            override suspend fun send(role: String, bytes: ByteArray): JSONObject {
                entered.countDown()
                try {
                    awaitCancellation()
                } finally {
                    cancelled.countDown()
                }
            }
        }
        InMemoryBridge(host).use { fixture ->
            fixture.bridge.start()
            val previous = fixture.connect()
            previous.feed("""{"id":1,"cmd":"send","role":"left","data":"01"}""" + "\n")
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            fixture.bridge.stop()
            assertTrue(cancelled.await(3, TimeUnit.SECONDS))
            previous.awaitClosed()
            assertTrue(previous.lines.isEmpty())

            fixture.bridge.start()
            val current = fixture.connect()
            current.feed("""{"id":2,"cmd":"status"}""" + "\n")
            val status = JSONObject(current.reply()).getJSONObject("result")
            assertTrue(status.getBoolean("running"))
            assertEquals(8765, status.getInt("port"))
            assertEquals(1, status.getInt("clients"))
        }
    }

    @Test fun sdkWriteWaitsForConfirmationAndReportsFailures() = runBlocking {
        val gatt = BridgeGatt()
        EvenRealities(gatt).use { session ->
            val host = SessionBridgeHost(session)
            assertEquals(0, host.connections().length())
            InMemoryBridge(host).use { fixture ->
                fixture.bridge.start()
                val client = fixture.connect()
                session.startScan()
                withTimeout(3_000) { session.snapshot.first { it.devices.isNotEmpty() } }
                session.connect(DeviceRole.G2_LEFT, "left")
                val subscribed = gatt.subscriptions.poll(3, TimeUnit.SECONDS) ?: error("Missing subscription")
                // The transport is asked to subscribe before the session publishes the link.
                withTimeout(3_000) { session.snapshot.first { snapshot -> snapshot.links.any { it.role == DeviceRole.G2_LEFT && it.phase != LinkPhase.IDLE } } }
                client.feed("""{"id":1,"cmd":"send","role":"left","data":"01"}""" + "\n")
                val notReady = JSONObject(client.reply())
                assertEquals("not_ready", notReady.getString("code"))
                assertEquals("g2_left connection is not ready yet", notReady.getString("error"))
                gatt.listener.subscribed("left", subscribed, null)
                val render = gatt.subscriptions.poll(3, TimeUnit.SECONDS) ?: error("Missing render subscription")
                gatt.listener.subscribed("left", render, null)
                withTimeout(3_000) { session.snapshot.first { snapshot -> snapshot.links.any { it.phase == LinkPhase.READY } } }

                val status = host.snapshot()
                val left = status.getJSONArray("connections").getJSONObject(0)
                assertEquals("g2_left", left.getString("role"))
                assertEquals(listOf("g2_left", "g2_l", "g2l", "left"),
                    (0..3).map(left.getJSONArray("aliases")::getString))
                assertEquals("00002760-08c2-11e1-9073-0e8ac72e6402", left.getString("rawNotifyUuid"))
                assertTrue(status.getJSONObject("g2").getBoolean("leftConnected"))
                assertTrue(status.getJSONObject("r1").isNull("address"))
                assertFalse(status.getJSONObject("r1").getBoolean("linkedToGlasses"))

                client.feed("""{"id":2,"cmd":"send","target":" Left ","data":" aa:21 01-02\t"}""" + "\n")
                client.feed("""{"id":3,"cmd":"send","role":"left","data":"ff"}""" + "\n")
                val write = gatt.takeWrite()
                assertArrayEquals(byteArrayOf(0xaa.toByte(), 0x21, 0x01, 0x02), write.bytes)
                assertEquals("00002760-08c2-11e1-9073-0e8ac72e5401", write.characteristic)
                assertFalse(write.withResponse)
                assertTrue(client.lines.isEmpty())
                gatt.listener.wrote("left", render, null)
                val reply = JSONObject(client.reply())
                assertEquals(2, reply.getInt("id"))
                assertTrue(reply.getBoolean("ok"))
                assertEquals(setOf("id", "ok", "result"), reply.keys().asSequence().toSet())
                val result = reply.getJSONObject("result")
                assertEquals(setOf("ok", "role", "address", "service", "characteristic", "written"),
                    result.keys().asSequence().toSet())
                assertTrue(result.getBoolean("ok"))
                assertEquals("g2_left", result.getString("role"))
                assertEquals("left", result.getString("address"))
                assertEquals("00002760-08c2-11e1-9073-0e8ac72e5450", result.getString("service"))
                assertEquals(write.characteristic, result.getString("characteristic"))
                assertEquals(4, result.getInt("written"))

                assertArrayEquals(byteArrayOf(0xff.toByte()), gatt.takeWrite().bytes)
                gatt.listener.wrote("left", render, "boom")
                val failure = JSONObject(client.reply())
                assertEquals(3, failure.getInt("id"))
                assertEquals("write_failed", failure.getString("code"))
                assertEquals("g2_left BLE write failed", failure.getString("error"))
                assertEquals(listOf("BRIDGE_RAW_TX_FAILED", "BRIDGE_RAW_TX"), fixture.bridge.activity.value.take(2).map { it.label })
            }
        }
    }
    @Test fun queuedWriteAndLateAcknowledgementStayWithTheOldGeneration() = runBlocking {
        val gatt = BridgeGatt()
        EvenRealities(gatt).use { session ->
            session.startScan()
            withTimeout(3_000) { session.snapshot.first { it.devices.isNotEmpty() } }
            val oldGeneration = gatt.attachLeft(session)
            session.sendRaw(DeviceRole.G2_LEFT, LEFT_CONTROL_WRITE, byteArrayOf(0))
            assertArrayEquals(byteArrayOf(0), gatt.takeWrite().bytes)
            LocalBleBridge(SessionBridgeHost(session)).use { bridge ->
                val reply = async(start = CoroutineStart.UNDISPATCHED) {
                    bridge.handle("""{"id":1,"cmd":"send","role":"left","data":"01"}""")
                }
                session.disconnect(DeviceRole.G2_LEFT)
                val result = withTimeout(3_000) { JSONObject(reply.await()) }
                assertEquals("not_connected", result.getString("code"))
                assertEquals("g2_left connection is disconnected", result.getString("error"))
                withTimeout(3_000) { session.snapshot.first { state ->
                    state.links.any { it.role == DeviceRole.G2_LEFT && it.phase == LinkPhase.IDLE }
                } }
                val currentGeneration = gatt.attachLeft(session)
                assertNotEquals(oldGeneration, currentGeneration)
                val current = async(start = CoroutineStart.UNDISPATCHED) {
                    JSONObject(bridge.handle("""{"id":2,"cmd":"send","role":"left","data":"02"}"""))
                }
                assertArrayEquals(byteArrayOf(2), gatt.takeWrite().bytes)
                session.startScan()
                withTimeout(3_000) { session.snapshot.first { it.scanning } }
                gatt.listener.wrote("left", oldGeneration, "obsolete")
                session.stopScan()
                withTimeout(3_000) { session.snapshot.first { !it.scanning } }
                assertFalse(current.isCompleted)
                gatt.listener.wrote("left", currentGeneration, null)
                val success = withTimeout(3_000) { current.await() }
                assertTrue(success.getBoolean("ok"))
                assertEquals(2, success.getInt("id"))
                assertTrue(gatt.writes.isEmpty())
            }
        }
    }

    @Test fun sendReportsDisconnectionWhenTheSdkSnapshotIsStillReady() = runBlocking {
        val disconnectEntered = CountDownLatch(1)
        val releaseDisconnect = CountDownLatch(1)
        val gatt = object : BridgeGatt() {
            override fun disconnect(id: String) {
                disconnectEntered.countDown()
                check(releaseDisconnect.await(3, TimeUnit.SECONDS))
                super.disconnect(id)
            }
        }
        EvenRealities(gatt).use { session ->
            session.startScan()
            withTimeout(3_000) { session.snapshot.first { it.devices.isNotEmpty() } }
            gatt.attachLeft(session)
            LocalBleBridge(SessionBridgeHost(session)).use { bridge ->
                session.disconnect(DeviceRole.G2_LEFT)
                val reply = try {
                    assertTrue(disconnectEntered.await(3, TimeUnit.SECONDS))
                    assertTrue(session.snapshot.value.links.any { it.role == DeviceRole.G2_LEFT && it.phase == LinkPhase.READY })
                    async(start = CoroutineStart.UNDISPATCHED) {
                        JSONObject(bridge.handle("""{"id":1,"cmd":"send","role":"left","data":"01"}"""))
                    }
                } finally {
                    releaseDisconnect.countDown()
                }
                val error = withTimeout(3_000) { reply.await() }
                assertFalse(error.getBoolean("ok"))
                assertEquals("not_connected", error.getString("code"))
                assertEquals("g2_left connection is disconnected", error.getString("error"))
                assertTrue(gatt.writes.isEmpty())
            }
        }
    }

}

private const val LEFT_CONTROL_WRITE = "00002760-08c2-11e1-9073-0e8ac72e5401"
private const val LEFT_RENDER_NOTIFY = "00002760-08c2-11e1-9073-0e8ac72e6402"

private fun traffic(time: Long) = GattTraffic(
    "rx", DeviceRole.R1, "peer", "BAE80012-4F05-4503-8E65-3AF1F7329D1F", byteArrayOf(1, 2), time,
)

private open class TestHost : LocalBridgeHost {
    override fun connections() = JSONArray()
    override fun logs(limit: Int) = JSONArray()
    override fun snapshot() = JSONObject().put("scanning", false)
    override suspend fun send(role: String, bytes: ByteArray): JSONObject = error("Unexpected write")
}

private class InMemoryBridge(host: LocalBridgeHost = TestHost()) : AutoCloseable {
    private lateinit var server: TestServer
    val bridge = LocalBleBridge(host) { port -> TestServer(port).also { server = it } }
    private val clients = mutableListOf<TestClient>()
    fun connect(closing: () -> Unit = {}) = TestClient(closing).also { clients += it; server.incoming.put(it) }
    override fun close() {
        bridge.close()
        clients.forEach { it.close() }
    }
}

private class TestServer(private val port: Int) : ServerSocket() {
    val incoming = LinkedBlockingQueue<Socket>()
    private val stopped = Socket()
    var closeCalls = 0
        private set
    override fun getLocalPort() = port
    override fun accept(): Socket = incoming.take().also {
        if (it === stopped) throw SocketException("Listener closed")
    }
    override fun close() {
        closeCalls++
        incoming.put(stopped)
        super.close()
        stopped.close()
    }
}

private class TestClient(private val closing: () -> Unit) : Socket() {
    private val input = PipedInputStream(131_072)
    private val requests = PipedOutputStream(input)
    private val stopped = CountDownLatch(1)
    val lines = LinkedBlockingQueue<String>()
    private val output = object : OutputStream() {
        private val line = ByteArrayOutputStream()
        override fun write(byte: Int) {
            if (byte == '\n'.code) {
                lines.put(line.toString(Charsets.UTF_8.name()))
                line.reset()
            } else {
                line.write(byte)
            }
        }
    }
    override fun getInputStream() = input
    override fun getOutputStream() = output
    fun feed(line: String) = feed(line.toByteArray(Charsets.UTF_8))
    fun feed(bytes: ByteArray) {
        requests.write(bytes)
        requests.flush()
    }
    fun endInput() = requests.close()
    fun reply(): String = lines.poll(3, TimeUnit.SECONDS) ?: error("No bridge reply")
    fun awaitClosed() = assertTrue("Client stayed open", stopped.await(3, TimeUnit.SECONDS))
    override fun close() {
        closing()
        requests.close()
        input.close()
        super.close()
        stopped.countDown()
    }
}

private open class BridgeGatt : GattTransport {
    data class Write(val characteristic: String, val bytes: ByteArray, val withResponse: Boolean)
    lateinit var listener: GattTransport.Listener
    val subscriptions = LinkedBlockingQueue<ULong>()
    val writes = LinkedBlockingQueue<Write>()
    private var generation = 0uL
    override fun startScan(listener: GattTransport.Listener) {
        listener.discovered("left", "Even G2_S21_L_0201", -40)
        listener.discovered("right", "Even G2_S21_R_0201", -40)
    }
    override fun stopScan() {}
    override fun connect(id: String, generation: ULong, listener: GattTransport.Listener) {
        this.listener = listener
        this.generation = generation
        listener.connected(id, generation, 247)
    }
    override fun subscribe(id: String, characteristic: String) = subscriptions.put(generation)
    override fun write(id: String, characteristic: String, value: ByteArray, withResponse: Boolean) =
        writes.put(Write(characteristic, value.copyOf(), withResponse))
    override fun disconnect(id: String) = listener.disconnected(id, generation, null)
    override fun close() {}
    fun takeWrite(): Write = writes.poll(3, TimeUnit.SECONDS) ?: error("Missing write")
    fun takeSubscription(): ULong = subscriptions.poll(3, TimeUnit.SECONDS) ?: error("Missing subscription")
    suspend fun attachLeft(session: EvenRealities): ULong {
        session.connect(DeviceRole.G2_LEFT, "left")
        val generation = takeSubscription()
        listener.subscribed("left", generation, null)
        listener.subscribed("left", takeSubscription(), null)
        withTimeout(3_000) { session.snapshot.first { state ->
            state.links.any { it.role == DeviceRole.G2_LEFT && it.generation == generation && it.phase == LinkPhase.READY }
        } }
        return generation
    }
}
