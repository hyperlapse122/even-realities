package dev.h82.evenrealities.example

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress

/** A link-local IPv6 address needs a zone that a URL cannot carry, so IPv4 comes first. */
internal fun preferredHost(addresses: List<InetAddress>): String =
    (addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull())?.hostAddress.orEmpty()

/** Owns only Android DNS-SD callbacks; validation and discovery state live in Rust. */
internal class AndroidEmulatorDiscovery(
    context: Context,
    private val found: (String, String, Int, Map<String, String>) -> Unit,
    private val lost: (String) -> Unit,
    private val ready: () -> Unit,
    private val failed: (String) -> Unit,
) : AutoCloseable {
    private val manager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val lock = Any()
    private val pending = LinkedHashMap<String, NsdServiceInfo>()
    private val present = mutableSetOf<String>()
    private var active = false
    private var resolving = false
    private var discovery: NsdManager.DiscoveryListener? = null

    fun start(type: String): Boolean {
        val nsd = manager ?: return false
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) { if (isActive()) ready() }
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { if (isActive()) failed("Discovery could not start ($errorCode)") }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) { if (isActive()) failed("Discovery could not stop ($errorCode)") }
            override fun onServiceFound(service: NsdServiceInfo) {
                synchronized(lock) {
                    if (!active) return
                    present.add(service.serviceName); pending[service.serviceName] = service
                }
                resolveNext()
            }
            override fun onServiceLost(service: NsdServiceInfo) {
                synchronized(lock) { if (!active) return; present.remove(service.serviceName); pending.remove(service.serviceName) }
                lost(service.serviceName)
            }
        }
        synchronized(lock) { if (active) return false; active = true; discovery = listener }
        return try { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener); true }
        catch (e: Exception) { synchronized(lock) { active = false; discovery = null }; failed("Discovery is unavailable"); false }
    }
    private fun isActive() = synchronized(lock) { active }
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        val nsd = manager ?: return
        val service = synchronized(lock) {
            if (!active || resolving || pending.isEmpty()) return
            val first = pending.entries.first(); pending.remove(first.key); resolving = true; first.value
        }
        val callback = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { finished() }
            override fun onServiceResolved(info: NsdServiceInfo) {
                val valid = synchronized(lock) { active && info.serviceName in present }
                if (valid) {
                    val host = preferredHost(if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host))
                    val txt = info.attributes.mapValues { (_, value) -> value?.toString(Charsets.UTF_8).orEmpty() }
                    found(info.serviceName, host, info.port, txt)
                }
                finished()
            }
            private fun finished() { synchronized(lock) { resolving = false }; resolveNext() }
        }
        try { nsd.resolveService(service, callback) } catch (_: Exception) { synchronized(lock) { resolving = false }; resolveNext() }
    }
    override fun close() {
        val listener = synchronized(lock) { if (!active) return; active = false; pending.clear(); present.clear(); discovery.also { discovery = null } }
        if (listener != null) runCatching { manager?.stopServiceDiscovery(listener) }
    }
}
