package dev.h82.evenrealities.example

import kotlinx.coroutines.CancellationException
import dev.h82.evenrealities.bindings.parseConsoleHex
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal interface LocalBridgeHost {
    fun connections(): JSONArray
    fun logs(limit: Int): JSONArray
    fun snapshot(): JSONObject
    suspend fun send(role: String, bytes: ByteArray): JSONObject
}

internal class BridgeFailure(val code: String, message: String) : Exception(message)

private fun jsonValue(value: Any): String = JSONArray().put(value).toString().drop(1).dropLast(1)

internal fun bridgeError(id: Any, code: String, message: String): String =
    """{"id":${jsonValue(id)},"ok":false,"code":${JSONObject.quote(code)},"error":${JSONObject.quote(message)}}"""

private val hexSeparators = Regex("[ :\\-]")
private val hexDigits = Regex("[0-9a-fA-F]*")

internal suspend fun handleBridgeRequest(
    line: String,
    state: LocalBridgeState,
    host: LocalBridgeHost,
    logs: (Int) -> JSONArray,
): String {
    val parsed = try {
        BridgeJsonSyntax(line).validate()
        JSONTokener(line).nextValue()
    } catch (_: Exception) {
        return bridgeError(JSONObject.NULL, "parse_error", "Invalid JSON")
    }
    val request = parsed as? JSONObject
        ?: return bridgeError(JSONObject.NULL, "bad_request", "request must be a JSON object")
    val id = request.opt("id") ?: JSONObject.NULL
    val command = request.opt("cmd") as? String
    if (command.isNullOrBlank()) return bridgeError(id, "bad_request", "missing cmd")
    return try {
        val result = when (command) {
            "ping" -> "pong"
            "status" -> JSONObject().put("running", state.running).put("port", state.port)
                .put("clients", state.clients).apply {
                    val snapshot = host.snapshot()
                    snapshot.keys().forEach { key -> put(key, snapshot.get(key)) }
                }
            "connections" -> JSONObject().put("connections", host.connections())
            "logs" -> {
                val limit = (request.opt("limit") as? Number)?.toDouble()?.coerceIn(1.0, MAX_BRIDGE_LOGS.toDouble())?.toInt() ?: 50
                JSONObject().put("logs", logs(limit))
            }
            "send" -> {
                val role = listOf("role", "target", "channel").firstNotNullOfOrNull { request.opt(it) as? String }?.trim()
                if (role.isNullOrEmpty()) return bridgeError(id, "missing_arg", "role is required (g2, g2_left, r1)")
                val hex = (request.opt("data") as? String).orEmpty().trim().replace(hexSeparators, "")
                if (hex.length % 2 != 0 || !hex.matches(hexDigits)) {
                    return bridgeError(id, "bad_hex", "data must be an even-length hex string")
                }
                if (hex.isEmpty()) return bridgeError(id, "empty_data", "data to send is empty")
                host.send(role, parseConsoleHex(hex))
            }
            else -> return bridgeError(id, "unknown_command", "unknown cmd: $command (supported: ping, status, connections, logs, send)")
        }
        """{"id":${jsonValue(id)},"ok":true,"result":${jsonValue(result)}}"""
    } catch (e: BridgeFailure) {
        bridgeError(id, e.code, e.message ?: "Request failed")
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        if (command == "send") bridgeError(id, "write_failed", "send failed")
        else bridgeError(id, "request_failed", "Could not read session diagnostics")
    }
}

/** Android's JSONTokener also accepts comments, unquoted keys and other non-JSON syntax. */
private class BridgeJsonSyntax(private val line: String) {
    private var offset = 0
    private val token = scalar.matcher(line)
    private val stringToken = jsonString.matcher(line)

    fun validate() {
        value(0)
        skipSpace()
        require(offset == line.length)
    }

    private fun value(depth: Int) {
        require(depth <= 64)
        skipSpace()
        when (line.getOrNull(offset)) {
            '{' -> members('}', depth, keyed = true)
            '[' -> members(']', depth, keyed = false)
            else -> consumeToken(token)
        }
    }

    private fun members(end: Char, depth: Int, keyed: Boolean) {
        offset++
        if (consume(end)) return
        do {
            if (keyed) {
                skipSpace()
                consumeToken(stringToken)
                require(consume(':'))
            }
            value(depth + 1)
        } while (consume(','))
        require(consume(end))
    }

    private fun consumeToken(matcher: java.util.regex.Matcher) {
        require(matcher.region(offset, line.length).lookingAt())
        offset = matcher.end()
    }

    private fun consume(char: Char): Boolean {
        skipSpace()
        if (line.getOrNull(offset) != char) return false
        offset++
        return true
    }

    private fun skipSpace() {
        while (line.getOrNull(offset) in whitespace) offset++
    }

    companion object {
        private val whitespace = setOf(' ', '\t', '\r', '\n')
        private val jsonString = java.util.regex.Pattern.compile("""\"[^\"\\\x00-\x1f]*+(?:\\(?:[\"\\/bfnrt]|u[0-9a-fA-F]{4})[^\"\\\x00-\x1f]*+)*+\"""")
        private val scalar = java.util.regex.Pattern.compile("""$jsonString|true|false|null|-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")
    }
}
