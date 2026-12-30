package dev.h82.evenrealities.example

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** A private even-test-host that runs the original firmware. EVEN_TEST_HOST names the executable. */
internal class FirmwareHost private constructor(private val process: Process, info: JSONObject) : AutoCloseable {
    val url: String = info.getString("url")
    val pairingCode: String = info.getString("pairingCode")
    private val control = info.getString("controlUrl")
    private val token = info.getString("controlToken")

    fun command(method: String, params: JSONObject = JSONObject()): String {
        val connection = URL(control.trimEnd('/') + "/command").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = 60_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(JSONObject().put("method", method).put("params", params).toString().toByteArray()) }
            check(connection.responseCode in 200..299) { "$method failed: HTTP ${connection.responseCode}" }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    fun drop(peer: String) { command("drop_peer", JSONObject().put("peer", peer)) }

    /** Sequence number of the newest event, for [writes]. */
    fun mark(): Long = events(0).let { all -> (0 until all.length()).maxOfOrNull { all.getJSONObject(it).optLong("seq") } ?: 0 }

    /** Hex of each frame the phone wrote to [characteristic] and the firmware received. */
    fun writes(peer: String, characteristic: String, since: Long): List<String> = frames("wire_in", peer, characteristic, since)
    fun notifications(peer: String, characteristic: String, since: Long): List<String> = frames("wire_out", peer, characteristic, since)

    private fun frames(kind: String, peer: String, characteristic: String, since: Long): List<String> {
        val all = events(since)
        return (0 until all.length()).map(all::getJSONObject).filter { it.optString("kind") == kind }.mapNotNull { event ->
            event.optJSONObject("data")?.takeIf {
                it.optString("peer") == peer && it.optString("characteristic").contains(characteristic, ignoreCase = true)
            }?.optString("hex")?.lowercase()
        }
    }

    private fun events(since: Long) = JSONArray(command("events", JSONObject().put("since", since).put("limit", 100_000)))

    override fun close() {
        process.destroy()
        if (!process.waitFor(20, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
    }

    companion object {
        fun start(): FirmwareHost {
            val path = System.getenv("EVEN_TEST_HOST")
            assumeTrue("Set EVEN_TEST_HOST to run the original firmware", !path.isNullOrBlank())
            val process = ProcessBuilder(path, "--stop-with-stdin").redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
            try {
                val line = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().readLine() }.get(3, TimeUnit.MINUTES)
                val info = JSONObject(checkNotNull(line) { "even-test-host stopped before it was ready" })
                check(info.getJSONObject("emulator").getBoolean("executesFirmware"))
                return FirmwareHost(process, info)
            } catch (error: Throwable) {
                process.destroyForcibly()
                throw error
            }
        }
    }
}
