package de.marcely.notifsyncer.network

import android.content.Context
import android.os.Build
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener

/**
 * Handles announcing this device and discovering other devices on the local network using JmDNS.
 *
 * One JmDNS instance is kept per usable local IPv4 address (Wi-Fi, hotspot, ethernet of headunits, ...).
 * The desired state (announced port, discovery callback) is remembered and re-applied whenever the
 * set of local addresses changes, so it survives network switches. It works without internet access.
 *
 * All JmDNS operations run sequentially on a dedicated background thread.
 */
class JmDnsHelper(context: Context) {
    private val app = context.applicationContext as MessengerApp
    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "JmDnsHelper").apply { isDaemon = true } }

    private val serviceType = "_messenger_sync._tcp.local."
    private val serviceNameBase = "MessengerSyncDevice_${UUID.randomUUID().toString().substring(0, 8)}"

    // Desired state, only accessed from the executor thread
    private var desiredPort: Int? = null
    private var onServiceResolved: ((String, Int, String, String) -> Unit)? = null

    // Actual state per local address, only accessed from the executor thread
    private val instances = mutableMapOf<String, JmDNS>()
    private val registrations = mutableMapOf<String, ServiceInfo>()
    private val listeners = mutableMapOf<String, ServiceListener>()

    init {
        // Picks up network changes (e.g. Wi-Fi switch, hotspot toggled) while announcing / discovering
        executor.scheduleWithFixedDelay({ syncSafely() }, 10, 10, TimeUnit.SECONDS)
    }

    fun registerService(port: Int) {
        executor.execute {
            desiredPort = port
            syncSafely()
        }
    }

    fun discoverServices(onServiceResolved: (String, Int, String, String) -> Unit, onError: (Int) -> Unit) {
        executor.execute {
            this.onServiceResolved = onServiceResolved
            if (!syncSafely()) onError(-1)
        }
    }

    fun stopDiscovery() {
        executor.execute {
            onServiceResolved = null
            syncSafely()
        }
    }

    fun unregisterService() {
        executor.execute {
            desiredPort = null
            syncSafely()
        }
    }

    /**
     * Stops announcing and discovering and closes all underlying JmDNS instances.
     */
    fun release() {
        executor.execute {
            desiredPort = null
            onServiceResolved = null
            syncSafely()
            for (key in instances.keys.toList()) closeInstance(key)
        }
    }

    /**
     * Brings the actual state in line with the desired one.
     * @return true if at least one JmDNS instance is running afterwards
     */
    private fun syncSafely(): Boolean {
        return try {
            sync()
        } catch (e: Exception) {
            Log.e("JmDnsHelper", "Sync failed", e)
            false
        }
    }

    private fun sync(): Boolean {
        val needed = desiredPort != null || onServiceResolved != null
        val addresses = if (needed || instances.isNotEmpty()) findLocalAddresses() else emptyMap()

        // Drop instances bound to addresses that are gone
        for (key in instances.keys.toList()) {
            if (key !in addresses) {
                Log.d("JmDnsHelper", "Local address $key is gone, closing JmDNS")
                closeInstance(key)
            }
        }

        if (!needed) return instances.isNotEmpty()

        for ((key, address) in addresses) {
            if (key in instances) continue
            try {
                instances[key] = JmDNS.create(address, "NotifSyncer")
                Log.d("JmDnsHelper", "JmDNS created on $key")
            } catch (e: Exception) {
                Log.w("JmDnsHelper", "Failed to create JmDNS on $key", e)
            }
        }

        for ((key, instance) in instances.toMap()) {
            syncRegistration(key, instance)
            syncListener(key, instance)
        }

        return instances.isNotEmpty()
    }

    private fun syncRegistration(key: String, instance: JmDNS) {
        val port = desiredPort
        val current = registrations[key]

        if (current != null && current.port == port) return

        if (current != null) {
            registrations.remove(key)
            try {
                instance.unregisterService(current)
            } catch (e: Exception) {
                Log.w("JmDnsHelper", "Failed to unregister service on $key", e)
            }
        }

        if (port == null) return

        try {
            val props = mapOf(
                "id" to app.deviceId,
                "nm" to Build.MODEL,
            )
            val name = "${serviceNameBase}_${key.replace('.', '-')}"
            val info = ServiceInfo.create(serviceType, name, port, 0, 0, props)
            Log.d("JmDnsHelper", "Registering service: $name type: $serviceType on port: $port ($key)")
            instance.registerService(info)
            registrations[key] = info
        } catch (e: Exception) {
            Log.e("JmDnsHelper", "Service registration failed on $key", e)
        }
    }

    private fun syncListener(key: String, instance: JmDNS) {
        val callback = onServiceResolved
        val current = listeners[key]

        if (callback == null) {
            if (current != null) {
                listeners.remove(key)
                try {
                    instance.removeServiceListener(serviceType, current)
                } catch (e: Exception) {
                    Log.w("JmDnsHelper", "Failed to stop discovery on $key", e)
                }
            }
            return
        }

        if (current != null) return

        val listener = object : ServiceListener {
            override fun serviceAdded(event: ServiceEvent) {
                Log.d("JmDnsHelper", "Service found: ${event.name} type: ${event.type}")
                instance.requestServiceInfo(event.type, event.name, true)
            }

            override fun serviceRemoved(event: ServiceEvent) {}

            override fun serviceResolved(event: ServiceEvent) {
                handleResolved(event.info)
            }
        }

        try {
            // Already known services are replayed to the listener as serviceAdded
            instance.addServiceListener(serviceType, listener)
            listeners[key] = listener
            Log.d("JmDnsHelper", "Discovery started for $serviceType on $key")
        } catch (e: Exception) {
            Log.e("JmDnsHelper", "Discovery failed on $key", e)
        }
    }

    private fun handleResolved(info: ServiceInfo?) {
        if (info == null) return

        val peerId = info.getPropertyString("id") ?: "unknown"
        val peerName = info.getPropertyString("nm") ?: info.name

        if (peerId == app.deviceId) {
            Log.d("JmDnsHelper", "Found service with matching deviceId ($peerId), ignoring self/duplicate")
            return
        }

        val hostAddress = info.inet4Addresses.firstOrNull()?.hostAddress
            ?: info.inetAddresses.firstOrNull()?.hostAddress
            ?: return

        val callback = onServiceResolved ?: return
        Log.d("JmDnsHelper", "Service resolved: ${info.name} at $hostAddress:${info.port}")
        callback(hostAddress, info.port, peerId, peerName)
    }

    private fun closeInstance(key: String) {
        val instance = instances.remove(key) ?: return
        registrations.remove(key)
        listeners.remove(key)
        try {
            instance.close()
        } catch (e: Exception) {
            Log.w("JmDnsHelper", "Failed to close JmDNS on $key", e)
        }
    }

    /**
     * Local IPv4 addresses of all interfaces that can carry multicast traffic.
     * If none qualifies, every non-loopback IPv4 address is used so odd devices (headunits) still work.
     */
    private fun findLocalAddresses(): Map<String, InetAddress> {
        val candidates = mutableListOf<Triple<NetworkInterface, Inet4Address, Boolean>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                try {
                    if (!nif.isUp || nif.isLoopback) continue
                    val multicastCapable = nif.supportsMulticast() && !nif.isPointToPoint
                    for (address in nif.inetAddresses) {
                        if (address is Inet4Address && !address.isLoopbackAddress && !address.isLinkLocalAddress) {
                            candidates.add(Triple(nif, address, multicastCapable))
                        }
                    }
                } catch (_: Exception) {
                }
            }
        } catch (e: Exception) {
            Log.e("JmDnsHelper", "Error enumerating network interfaces", e)
        }

        val preferred = candidates.filter { it.third }.ifEmpty { candidates }
        return preferred.associate { it.second.hostAddress!! to it.second }
    }
}
