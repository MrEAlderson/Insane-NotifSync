package de.marcely.notifsyncer.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

class NsdManagerHelper(context: Context) {
    private val app = context.applicationContext as MessengerApp
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val registrationMutex = Mutex()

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

    fun getLocalIpAddress(): String {
        val addrs = getLocalInetAddresses().mapNotNull { it.hostAddress }
        return if (addrs.isNotEmpty()) addrs.joinToString(", ") else "127.0.0.1"
    }

    fun getProbingCandidateIps(): List<String> {
        val candidates = LinkedHashSet<String>()
        val addrs = getLocalInetAddresses()
        val localHosts = addrs.mapNotNull { it.hostAddress }.toSet()

        candidates.add("10.0.2.2") // Emulator host alias

        for (addr in addrs) {
            val host = addr.hostAddress ?: continue
            val parts = host.split(".")
            if (parts.size == 4) {
                val subnetPrefix = "${parts[0]}.${parts[1]}.${parts[2]}"
                // Gateway / Hotspot AP IP
                candidates.add("$subnetPrefix.1")
                candidates.add("$subnetPrefix.254")

                // Subnet neighbor scan for fast peer detection
                if (parts[0] == "192" || parts[0] == "172" || parts[0] == "10") {
                    for (i in 2..15) {
                        if (i.toString() != parts[3]) {
                            candidates.add("$subnetPrefix.$i")
                        }
                    }
                }
            }
        }

        // Standard Android Hotspot Gateway defaults
        candidates.add("192.168.43.1")
        candidates.add("192.168.50.1")
        candidates.add("172.20.10.1")
        candidates.add("192.168.1.1")
        candidates.add("192.168.0.1")

        return candidates.filter { it !in localHosts && it != "127.0.0.1" && it != "0.0.0.0" }
    }

    fun registerService(port: Int) {
        scope.launch(Dispatchers.IO) {
            registrationMutex.withLock {
                if (isRegistered && registeredPort == port) return@withLock
                if (isRegistered) unregisterServiceInternal()

                registeredPort = port

                // 1. Native NsdManager registration
                try {
                    val serviceInfo = NsdServiceInfo().apply {
                        serviceName = this@NsdManagerHelper.serviceName
                        serviceType = serviceTypeNative
                        setPort(port)
                        setAttribute("id", app.effectiveDeviceId)
                        setAttribute("nm", Build.MODEL)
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
                            val props = mapOf("id" to app.effectiveDeviceId, "nm" to Build.MODEL)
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
            }
        }
    }

    fun unregisterService() {
        scope.launch(Dispatchers.IO) {
            registrationMutex.withLock {
                unregisterServiceInternal()
            }
        }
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

        for (instance in jmdnsInstances.toList()) {
            try { instance.close() } catch (_: Exception) {}
        }
        jmdnsInstances.clear()

        registeredPort = -1
        isRegistered = false
    }

    fun discoverServices(onServiceResolved: (String, Int, String, String) -> Unit, onError: (Int) -> Unit) {
        if (isDiscovering) return
        scope.launch(Dispatchers.IO) {
            registrationMutex.withLock {
                isDiscovering = true
                recentResolutions.clear()

                val notifyResolved: (String, Int, String, String) -> Unit = { host, port, peerId, peerName ->
                    val key = "$peerId@$host:$port"
                    val now = System.currentTimeMillis()
                    val last = recentResolutions[key] ?: 0L
                    if (now - last > 1500) {
                        recentResolutions[key] = now
                        if (peerId.isNotEmpty() && peerId != app.effectiveDeviceId) {
                            onServiceResolved(host, port, peerId, peerName)
                        }
                    }
                }

                // 1. Native NsdManager Discovery
                try {
                    val discListener = object : NsdManager.DiscoveryListener {
                        override fun onStartDiscoveryFailed(sType: String, errorCode: Int) {
                            Log.e("NsdManagerHelper", "Native NSD discovery start failed: $errorCode")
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
                    Log.w("NsdManagerHelper", "Native NSD discovery failed", e)
                }

                // 2. JmDNS Discovery
                try {
                    val instances = jmdnsInstances.toList()
                    for (instance in instances) {
                        for (info in instance.list(serviceTypeJmDns)) {
                            processJmDnsService(info, notifyResolved)
                        }
                        val listener = object : ServiceListener {
                            override fun serviceAdded(event: ServiceEvent) {
                                instance.requestServiceInfo(event.type, event.name, 1000)
                            }
                            override fun serviceRemoved(event: ServiceEvent) {}
                            override fun serviceResolved(event: ServiceEvent) {
                                event.info?.let { processJmDnsService(it, notifyResolved) }
                            }
                        }
                        activeListeners[instance] = listener
                        instance.addServiceListener(serviceTypeJmDns, listener)
                    }
                } catch (e: Exception) {
                    Log.w("NsdManagerHelper", "JmDNS discovery failed", e)
                }
            }
        }
    }

    private fun processJmDnsService(info: ServiceInfo, notifyResolved: (String, Int, String, String) -> Unit) {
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

    fun stopDiscovery() {
        scope.launch(Dispatchers.IO) {
            registrationMutex.withLock {
                try {
                    nativeDiscoveryListener?.let {
                        try { nsdManager?.stopServiceDiscovery(it) } catch (_: Exception) {}
                    }
                    nativeDiscoveryListener = null

                    for ((instance, listener) in activeListeners.toList()) {
                        try { instance.removeServiceListener(serviceTypeJmDns, listener) } catch (_: Exception) {}
                    }
                    activeListeners.clear()
                    isDiscovering = false
                    Log.d("NsdManagerHelper", "NSD discovery stopped")
                } catch (e: Exception) {
                    Log.e("NsdManagerHelper", "Exception stopping NSD discovery", e)
                }
            }
        }
    }

    fun release() {
        scope.launch(Dispatchers.IO) {
            registrationMutex.withLock {
                unregisterServiceInternal()
                stopDiscovery()
            }
            for (instance in jmdnsInstances.toList()) {
                try { instance.close() } catch (_: Exception) {}
            }
            jmdnsInstances.clear()
        }
    }
}
