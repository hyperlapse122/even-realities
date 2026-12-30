package dev.h82.evenrealities.example

import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.GattOperationException
import dev.h82.evenrealities.GattTraffic
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.LinkPhase
import dev.h82.evenrealities.bindings.LinkSnapshot
import dev.h82.evenrealities.bindings.SessionSnapshot
import dev.h82.evenrealities.bindings.summarizeGattTraffic
import dev.h82.evenrealities.bindings.shouldRedactGattPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private data class RoleSpec(
    val role: DeviceRole,
    val name: String,
    val aliases: List<String>,
    val label: String,
    val service: String,
    val write: String,
    val notify: String,
    val rawNotify: String? = null,
)

private const val G2 = "00002760-08c2-11e1-9073-0e8ac72e"
private val roles = listOf(
    RoleSpec(DeviceRole.G2_RIGHT, "g2", listOf("g2", "g2_r", "g2r", "right"),
        "G2 right (R) command channel", G2 + "5450", G2 + "5401", G2 + "5402"),
    RoleSpec(DeviceRole.G2_LEFT, "g2_left", listOf("g2_left", "g2_l", "g2l", "left"),
        "G2 left (L) lens (microphone stream)", G2 + "5450", G2 + "5401", G2 + "5402", G2 + "6402"),
    RoleSpec(DeviceRole.R1, "r1", listOf("r1", "ring"), "R1 ring",
        "bae80001-4f05-4503-8e65-3af1f7329d1f", "bae80012-4f05-4503-8e65-3af1f7329d1f", "bae80013-4f05-4503-8e65-3af1f7329d1f"),
)

private val services = buildMap {
    roles.forEach { spec ->
        put(spec.write, spec.service)
        put(spec.notify, spec.service)
    }
    put(G2 + "6402", G2 + "6450")
    put(G2 + "7402", G2 + "7450")
}

private fun SessionSnapshot.live(role: DeviceRole): LinkSnapshot? =
    links.firstOrNull { it.role == role && it.phase != LinkPhase.IDLE && it.phase != LinkPhase.FAILED }

private fun SessionSnapshot.name(link: LinkSnapshot?): Any =
    devices.firstOrNull { it.deviceId == link?.deviceId }?.name ?: JSONObject.NULL

private fun LinkSnapshot?.stage() = (this?.phase ?: LinkPhase.IDLE).name.lowercase()
private fun LinkSnapshot?.ready() = this?.phase == LinkPhase.READY
private fun LinkSnapshot?.connected() = this != null && phase != LinkPhase.CONNECTING

internal class SessionBridgeHost(
    private val session: EvenRealities,
    private val adapterPresent: () -> Boolean? = { null },
) : LocalBridgeHost {
    override fun connections(): JSONArray = connections(session.snapshot.value)

    private fun connections(state: SessionSnapshot): JSONArray = JSONArray().apply {
        roles.forEach { spec ->
            val link = state.live(spec.role) ?: return@forEach
            put(JSONObject().put("role", spec.name).put("aliases", JSONArray(spec.aliases)).put("label", spec.label)
                .put("address", link.deviceId).put("name", state.name(link))
                .put("ready", link.ready()).put("connected", link.connected()).put("stage", link.stage())
                .put("mtu", link.mtu.toInt()).put("serviceUuid", spec.service).put("writeUuid", spec.write)
                .put("notifyUuid", spec.notify).put("rawNotifyUuid", spec.rawNotify ?: JSONObject.NULL))
        }
    }

    override fun snapshot(): JSONObject {
        val state = session.snapshot.value
        val right = state.live(DeviceRole.G2_RIGHT)
        val left = state.live(DeviceRole.G2_LEFT)
        val ring = state.live(DeviceRole.R1)
        return JSONObject().put("adapterPresent", adapterPresent() ?: JSONObject.NULL).put("adapterEnabled", JSONObject.NULL)
            .put("permissionsGranted", JSONObject.NULL).put("scanning", state.scanning)
            .put("g2", JSONObject().put("address", right?.deviceId ?: JSONObject.NULL).put("name", state.name(right))
                .put("stage", right.stage()).put("ready", right.ready()).put("authorized", right?.authenticated == true)
                .put("leftAddress", left?.deviceId ?: JSONObject.NULL).put("leftConnected", left.connected()))
            .put("r1", JSONObject().put("address", ring?.deviceId ?: JSONObject.NULL).put("name", state.name(ring))
                .put("stage", ring.stage()).put("ready", ring.ready()).put("linkedToGlasses", state.ringOwnership.linkedToGlasses))
            .put("connections", connections(state))
    }

    override fun logs(limit: Int): JSONArray = JSONArray().apply {
        session.logs.value.takeLast(limit).asReversed().forEach { entry ->
            val role = roles.firstOrNull { it.role == entry.role }?.name ?: return@forEach
            put(bridgeLog(entry.receivedAtMs, entry.receivedAtMs, "RX", "GATT", "$role ${entry.characteristic} ${entry.byteCount}B", null))
        }
    }

    override suspend fun send(role: String, bytes: ByteArray): JSONObject {
        val spec = roles.firstOrNull { role.lowercase() in it.aliases }
            ?: throw BridgeFailure("unknown_role", "Unknown role: $role (use: g2, g2_left, r1)")
        val link = session.snapshot.value.live(spec.role)
            ?: throw BridgeFailure("not_connected", "No ${spec.name} connection. Connect first from the app Devices tab")
        if (!link.ready()) throw BridgeFailure("not_ready", "${spec.name} connection is not ready yet")
        val complete = try {
            withTimeoutOrNull(15_000) { session.sendRawConfirmed(spec.role, link.generation, spec.write, bytes) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GattOperationException) {
            if (e.code in setOf("disconnected", "transport_disposed", "stale_connection", "not_connected")) {
                throw BridgeFailure("not_connected", "${spec.name} connection is disconnected")
            }
            null
        } catch (_: Exception) {
            null
        }
        if (complete == null) throw BridgeFailure("write_failed", "${spec.name} BLE write failed")
        return JSONObject().put("ok", true).put("role", spec.name).put("address", link.deviceId)
            .put("service", spec.service).put("characteristic", spec.write).put("written", bytes.size)
    }
}

private val logTime = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT)

internal fun bridgeLog(id: Long, time: Long, dir: String, tag: String, summary: String, hex: String?): JSONObject =
    JSONObject().put("id", id).put("time", logTime.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())))
        .put("dir", dir).put("tag", tag).put("summary", summary).put("hex", hex ?: JSONObject.NULL)

internal fun bridgeTrafficEvent(traffic: GattTraffic): JSONObject? {
    if (traffic.direction != "tx" && traffic.direction != "rx") return null
    if (traffic.characteristic.isBlank()) return null
    val spec = roles.firstOrNull { it.role == traffic.role } ?: return null
    val characteristic = traffic.characteristic.lowercase()
    val hex = if (shouldRedactGattPayload(traffic.role, traffic.data)) "[redacted]" else traffic.data.joinToString("") { "%02x".format(it.toInt() and 255) }
    return JSONObject().put("event", "traffic").put("ts", traffic.timeMs).put("direction", traffic.direction)
        .put("role", spec.name).put("address", traffic.deviceId).put("service", services[characteristic] ?: JSONObject.NULL)
        .put("characteristic", characteristic).put("len", traffic.data.size).put("data", hex)
        .put("summary", summarizeGattTraffic(traffic.role, traffic.direction == "tx", characteristic, traffic.data))
}
