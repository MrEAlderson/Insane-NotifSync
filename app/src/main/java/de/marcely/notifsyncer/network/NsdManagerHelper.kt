package de.marcely.notifsyncer.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.utils.supervisedScope
import kotlinx.coroutines.*
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

class NsdManagerHelper(context: Context) {
    companion object {
        /** Whether two IPv4 addresses are in the same subnet of [prefixLength] bits. */
        internal fun isSameSubnet(a: Int, b: Int, prefixLength: Int): Boolean {
            if (prefixLength !in 1..32) return false
            val mask = -1 shl (32 - prefixLength)
            return (a and mask) == (b and mask)
        }
    }

    private val app = context.applicationContext as MessengerApp
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val scope = supervisedScope("NsdManagerHelper", Dispatchers.IO)

    private val serviceTypeNative = "_messenger_sync._tcp"
    private val serviceTypeJmDns = "_messenger_sync._tcp.local."
    private val serviceName = "NotifSyncer_${app.effectiveDeviceId.take(8)}"

    private var nativeRegistrationListener: NsdManager.RegistrationListener? = null
    private var nativeDiscoveryListener: NsdManager.DiscoveryListener? = null

    private val jmdnsInstances = mutableListOf<JmDNS>()
    private val registeredServices = mutableListOf<Pair<JmDNS, ServiceInfo>>()
    private val activeListeners = mutableMapOf<JmDNS, ServiceListener>()

    private val recentResolutions = ConcurrentHashMap<String, Long>()

    @Volatile private var registeredPort = -1
    @Volatile var isRegistered = false
        private set
    @Volatile var isDiscovering = false
        private set

    fun getLocalInetAddresses(): List<InetAddress> {
        val result = mutableListOf<InetAddress>()
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback || intf.isPointToPoint) continue
                val name = intf.name.lowercase()
                if (name.contains("rmnet") || name.contains("ccmni") || name.contains("pdp") || name.contains("wwan") || name.contains("mobile")) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address && !result.contains(addr)) {
                        result.add(addr)
                    }
                }
            }
        } catch (_: Exception) {}
        return result
    }

    /** True if [host] is an IPv4 address inside the subnet of one of our own interfaces. */
    fun isOnLink(host: String): Boolean {
        return try {
            // Literals only: this must never cause a DNS lookup.
            if (host.isEmpty() || !host.all { it.isDigit() || it == '.' }) return false
            val target = InetAddress.getByName(host) as? Inet4Address ?: return false
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return false
            interfaces.asSequence().filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
                .flatMap { it.interfaceAddresses.asSequence() }
                .any { ia ->
                    val own = ia.address as? Inet4Address ?: return@any false
                    isSameSubnet(ipToInt(own), ipToInt(target), ia.networkPrefixLength.toInt())
                }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * True if [host] (IPv4 or IPv6, optionally bracketed or with a scope) is one of our own
     * addresses; [ifUnknown] if they can't be read, which can happen while an interface goes away.
     */
    fun isOwnAddress(host: String, ifUnknown: Boolean = false): Boolean {
        val bare = host.removePrefix("[").removeSuffix("]").substringBefore('%')
        return try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return ifUnknown
            interfaces.asSequence().flatMap { it.inetAddresses.asSequence() }.any {
                it.hostAddress?.substringBefore('%').equals(bare, ignoreCase = true)
            }
        } catch (_: Exception) {
            ifUnknown
        }
    }

    fun getLocalIpAddress(): String {
        val addrs = getLocalInetAddresses().mapNotNull { it.hostAddress }
        return if (addrs.isNotEmpty()) addrs.joinToString(", ") else "127.0.0.1"
    }

    /**
     * Addresses worth a direct TCP probe, most likely ones first: the gateway(s) of our own
     * networks (on a hotspot, the phone that runs it), then every other host of each subnet.
     *
     * Hotspot clients get random addresses from the whole /24 on current Android versions, so
     * probing only the first few hosts missed them most of the time; the hotspot side then had to
     * rely on mDNS alone, which is unreliable on access-point interfaces. A /24 is only 253 hosts
     * and the probes are cheap non-blocking connects, so the whole subnet is covered. Larger
     * networks are limited to the hosts around the gateway and around ourselves.
     */
    fun getProbingCandidateIps(): List<String> {
        val primary = LinkedHashSet<String>()
        val secondary = LinkedHashSet<String>()
        val localHosts = HashSet<String>()

        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback || intf.isPointToPoint) continue
                val name = intf.name.lowercase()
                if (name.contains("rmnet") || name.contains("ccmni") || name.contains("pdp") || name.contains("wwan") || name.contains("mobile")) continue
                for (ia in intf.interfaceAddresses) {
                    val addr = ia.address as? Inet4Address ?: continue
                    if (addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    addr.hostAddress?.let { localHosts.add(it) }
                    if (!addr.isSiteLocalAddress) continue // only private networks are scanned

                    val ip = ipToInt(addr)
                    val prefix = ia.networkPrefixLength.toInt().coerceIn(16, 30)
                    val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
                    val network = ip and mask
                    val broadcast = network or mask.inv()

                    // Gateways first: usual .1 and .254 of this subnet.
                    primary.add(intToIp(network + 1))
                    primary.add(intToIp(broadcast - 1))

                    if (prefix >= 24) {
                        for (host in (network + 2) until broadcast - 1) secondary.add(intToIp(host))
                    } else {
                        // Big network: the /24 around the gateway and the /24 we are in.
                        for (base in listOf(network, ip and (-1 shl 8))) {
                            for (i in 1..254) secondary.add(intToIp(base + i))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("NsdManagerHelper", "Failed to list interfaces for probing", e)
        }

        primary.add("10.0.2.2") // Emulator host alias
        // Standard hotspot gateway defaults (older Android, iPhone).
        primary.add("192.168.43.1")
        primary.add("172.20.10.1")

        return (primary + secondary).filter { it !in localHosts && it != "127.0.0.1" && it != "0.0.0.0" }
    }

    private fun ipToInt(addr: Inet4Address): Int {
        val b = addr.address
        return ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
                ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
    }

    private fun intToIp(ip: Int): String =
        "${(ip ushr 24) and 0xFF}.${(ip ushr 16) and 0xFF}.${(ip ushr 8) and 0xFF}.${ip and 0xFF}"

    /**
     * All registration/discovery state changes go through this single-threaded queue, in call
     * order. That replaces the old mutex + fire-and-forget launches, where e.g. a release()
     * could run after (and undo) a start() that was called later.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val serial = Dispatchers.IO.limitedParallelism(1)

    /** Opaque handle returned by [discoverServices]; pass it back to [stopDiscovery]. */
    class DiscoveryHandle internal constructor()

    private class Subscriber(val onResolved: (String, Int, String, String) -> Unit)

    /** Callers currently interested in discovery results (pairing and peer search can overlap). */
    private val subscribers = ConcurrentHashMap<DiscoveryHandle, Subscriber>()
    /** Services resolved during the current discovery session, replayed to late subscribers. */
    private val resolvedServices = ConcurrentHashMap<String, Array<Any>>()

    fun registerService(port: Int) {
        scope.launch(serial) {
            if (isRegistered && registeredPort == port) return@launch
            if (isRegistered) unregisterServiceInternal()
            registerServiceInternal(port)
        }
    }

    /**
     * Re-announces the service on the current interfaces. JmDNS is bound to the addresses that
     * existed when it was registered, so an interface that came up later (the hotspot switched on,
     * Wi-Fi joined, a new DHCP address) was never advertised or searched on. Call on network changes.
     */
    fun refreshForNetworkChange() {
        scope.launch(serial) {
            if (!isRegistered) return@launch
            val port = registeredPort
            val currentAddrs = getLocalInetAddresses().toSet()
            val boundAddrs = jmdnsInstances.mapNotNull { try { it.inetAddress } catch (_: Exception) { null } }.toSet()
            if (currentAddrs == boundAddrs) return@launch
            Log.d("NsdManagerHelper", "Interfaces changed ($boundAddrs -> $currentAddrs), re-registering")
            unregisterServiceInternal()
            registerServiceInternal(port)
            if (isDiscovering) {
                // JmDNS already searches on its new instances. Native discovery is restarted
                // too, it can miss services on a new interface.
                stopNativeDiscovery()
                startNativeDiscovery()
            }
        }
    }

    private fun registerServiceInternal(port: Int) {
        registeredPort = port

        // 1. Native NsdManager registration
        try {
            val serviceInfo = NsdServiceInfo().apply {
                serviceName = this@NsdManagerHelper.serviceName
                serviceType = serviceTypeNative
                setPort(port)
                setAttribute("id", app.effectiveDeviceId)
                setAttribute("nm", Build.MODEL.trim())
            }

            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(sInfo: NsdServiceInfo) {
                    Log.d("NsdManagerHelper", "Native NSD registered: ${sInfo.serviceName}")
                }
                override fun onRegistrationFailed(sInfo: NsdServiceInfo, errorCode: Int) {
                    Log.e("NsdManagerHelper", "Native NSD registration failed: $errorCode")
                }
                override fun onServiceUnregistered(sInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(sInfo: NsdServiceInfo, errorCode: Int) {}
            }
            nativeRegistrationListener = listener
            nsdManager?.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w("NsdManagerHelper", "Native NSD register failed", e)
        }

        // 2. JmDNS fallback registration
        try {
            val addresses = getLocalInetAddresses()
            for (address in addresses) {
                try {
                    val instance = JmDNS.create(address, serviceName)
                    jmdnsInstances.add(instance)
                    val props = mapOf("id" to app.effectiveDeviceId, "nm" to Build.MODEL.trim())
                    val info = ServiceInfo.create(serviceTypeJmDns, serviceName, port, 0, 0, props)
                    instance.registerService(info)
                    registeredServices.add(Pair(instance, info))
                } catch (e: Exception) {
                    Log.w("NsdManagerHelper", "JmDNS create failed for $address", e)
                }
            }
        } catch (e: Exception) {
            Log.w("NsdManagerHelper", "JmDNS register failed", e)
        }

        isRegistered = true
        Log.d("NsdManagerHelper", "Registered NSD service on port $port")

        // JmDNS can only search on the instances created above. A search that was started before
        // them (engine start, new interfaces) had none to listen on.
        if (isDiscovering) startJmDnsDiscovery()
    }

    fun unregisterService() {
        scope.launch(serial) { unregisterServiceInternal() }
    }

    private fun unregisterServiceInternal() {
        nativeRegistrationListener?.let {
            try { nsdManager?.unregisterService(it) } catch (_: Exception) {}
        }
        nativeRegistrationListener = null

        for ((instance, info) in registeredServices.toList()) {
            try { instance.unregisterService(info) } catch (_: Exception) {}
        }
        registeredServices.clear()

        // Listeners live on these instances, so discovery on them ends here too.
        activeListeners.clear()
        for (instance in jmdnsInstances.toList()) {
            try { instance.close() } catch (_: Exception) {}
        }
        jmdnsInstances.clear()

        registeredPort = -1
        isRegistered = false
    }

    /**
     * Starts discovery (if it isn't running already) and subscribes [onServiceResolved] to its
     * results, including services already resolved in this session. Every caller gets its own
     * handle and must release it with [stopDiscovery]; discovery stops when the last one does.
     */
    fun discoverServices(onServiceResolved: (String, Int, String, String) -> Unit, onError: (Int) -> Unit): DiscoveryHandle {
        val handle = DiscoveryHandle()
        val subscriber = Subscriber(onServiceResolved)
        subscribers[handle] = subscriber
        scope.launch(serial) {
            if (!subscribers.containsKey(handle)) return@launch // already stopped again
            // Replay what this session already found to the new subscriber.
            for (args in resolvedServices.values.toList()) {
                deliver(subscriber, args)
            }
            if (isDiscovering) return@launch
            startDiscoveryInternal(onError)
        }
        return handle
    }

    private fun deliver(subscriber: Subscriber, args: Array<Any>) {
        try {
            subscriber.onResolved(args[0] as String, args[1] as Int, args[2] as String, args[3] as String)
        } catch (e: Exception) {
            Log.w("NsdManagerHelper", "Discovery callback failed", e)
        }
    }

    private fun notifyResolved(host: String, port: Int, peerId: String, peerName: String) {
        if (peerId.isEmpty() || peerId == app.effectiveDeviceId) return
        // A record pointing at one of our own addresses is us, even if it carries another ID: a
        // stale advertisement from an earlier install (older device-ID format) can linger in the
        // mDNS caches and would otherwise show this phone in its own pairing list.
        if (isOwnAddress(host)) {
            Log.d("NsdManagerHelper", "Ignoring service $peerId at own address $host")
            return
        }
        val key = "$peerId@$host:$port"
        val now = System.currentTimeMillis()
        val last = recentResolutions[key] ?: 0L
        if (now - last <= 1500) return
        recentResolutions[key] = now
        val args = arrayOf<Any>(host, port, peerId, peerName)
        resolvedServices[key] = args
        for (subscriber in subscribers.values.toList()) {
            deliver(subscriber, args)
        }
    }

    private var lastDiscoveryOnError: (Int) -> Unit = {}

    private fun startDiscoveryInternal(onError: (Int) -> Unit) {
        isDiscovering = true
        recentResolutions.clear()
        resolvedServices.clear()
        lastDiscoveryOnError = onError
        startNativeDiscovery()
        startJmDnsDiscovery()
    }

    private fun stopNativeDiscovery() {
        nativeDiscoveryListener?.let {
            try { nsdManager?.stopServiceDiscovery(it) } catch (_: Exception) {}
        }
        nativeDiscoveryListener = null
    }

    private fun startNativeDiscovery() {
        val onError = lastDiscoveryOnError
        try {
            val discListener = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(sType: String, errorCode: Int) {
                    Log.e("NsdManagerHelper", "Native NSD discovery start failed: $errorCode")
                    // The listener is dead; forget it so a later stop doesn't trip over it.
                    val self = this
                    scope.launch(serial) {
                        if (nativeDiscoveryListener === self) nativeDiscoveryListener = null
                    }
                    onError(errorCode)
                }
                override fun onStopDiscoveryFailed(sType: String, errorCode: Int) {}
                override fun onDiscoveryStarted(sType: String) {
                    Log.d("NsdManagerHelper", "Native NSD discovery started")
                }
                override fun onDiscoveryStopped(sType: String) {}

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (serviceInfo.serviceType.contains("messenger_sync") && serviceInfo.serviceName != serviceName) {
                        try {
                            nsdManager?.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(sInfo: NsdServiceInfo, errorCode: Int) {}
                                override fun onServiceResolved(sInfo: NsdServiceInfo) {
                                    val peerId = sInfo.attributes["id"]?.let { String(it, Charsets.UTF_8) } ?: ""
                                    val peerName = sInfo.attributes["nm"]?.let { String(it, Charsets.UTF_8) } ?: sInfo.serviceName
                                    val host = sInfo.host?.hostAddress
                                    if (host != null && peerId.isNotEmpty()) {
                                        notifyResolved(host, sInfo.port, peerId, peerName)
                                    }
                                }
                            })
                        } catch (_: Exception) {}
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            }
            nativeDiscoveryListener = discListener
            nsdManager?.discoverServices(serviceTypeNative, NsdManager.PROTOCOL_DNS_SD, discListener)
        } catch (e: Exception) {
            nativeDiscoveryListener = null
            Log.w("NsdManagerHelper", "Native NSD discovery failed", e)
        }
    }

    private fun startJmDnsDiscovery() {
        try {
            for (instance in jmdnsInstances.toList()) {
                val listener = object : ServiceListener {
                    override fun serviceAdded(event: ServiceEvent) {
                        instance.requestServiceInfo(event.type, event.name, 1000)
                    }
                    override fun serviceRemoved(event: ServiceEvent) {}
                    override fun serviceResolved(event: ServiceEvent) {
                        event.info?.let { processJmDnsService(it) }
                    }
                }
                activeListeners[instance] = listener
                instance.addServiceListener(serviceTypeJmDns, listener)

                // list() blocks for several seconds; run it outside the serial queue so it
                // doesn't hold up stop/release/register calls queued behind it.
                scope.launch(Dispatchers.IO) {
                    try {
                        for (info in instance.list(serviceTypeJmDns)) {
                            processJmDnsService(info)
                        }
                    } catch (e: Exception) {
                        Log.w("NsdManagerHelper", "JmDNS list failed", e)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("NsdManagerHelper", "JmDNS discovery failed", e)
        }
    }

    private fun processJmDnsService(info: ServiceInfo) {
        val peerId = info.getPropertyString("id") ?: ""
        val peerName = info.getPropertyString("nm") ?: info.name

        val hosts = info.inetAddresses.filter { !it.isLoopbackAddress && it is Inet4Address }
        val host = hosts.firstOrNull()?.hostAddress ?: info.hostAddresses.firstOrNull()?.let {
            val idx = it.indexOf('%')
            if (idx != -1) it.substring(0, idx) else it
        }

        if (host != null && peerId.isNotEmpty() && peerId != "unknown" && peerId != app.effectiveDeviceId && peerName != serviceName) {
            notifyResolved(host, info.port, peerId, peerName)
        }
    }

    /** Releases [handle]; discovery itself stops once no subscriber is left. */
    fun stopDiscovery(handle: DiscoveryHandle?) {
        if (handle == null) return
        subscribers.remove(handle)
        scope.launch(serial) {
            if (subscribers.isEmpty()) stopDiscoveryInternal()
        }
    }

    private fun stopDiscoveryInternal() {
        try {
            stopNativeDiscovery()

            for ((instance, listener) in activeListeners.toList()) {
                try { instance.removeServiceListener(serviceTypeJmDns, listener) } catch (_: Exception) {}
            }
            activeListeners.clear()
            resolvedServices.clear()
            if (isDiscovering) Log.d("NsdManagerHelper", "NSD discovery stopped")
            isDiscovering = false
        } catch (e: Exception) {
            Log.e("NsdManagerHelper", "Exception stopping NSD discovery", e)
        }
    }

    /** Stops all discovery and unregisters the service. Queued in order with later calls. */
    fun release() {
        subscribers.clear()
        scope.launch(serial) {
            stopDiscoveryInternal()
            unregisterServiceInternal()
        }
    }
}
