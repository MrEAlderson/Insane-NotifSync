package de.marcely.notifsyncer.network

import android.content.Context
import android.os.Build
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import kotlinx.coroutines.*
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener
import java.net.Inet4Address
import java.net.InetAddress

class NsdManagerHelper(context: Context) {
    private val app = context.applicationContext as MessengerApp
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val serviceType = "_messenger_sync._tcp.local."
    private val serviceName = "NotifSyncer_${app.effectiveDeviceId.take(8)}"

    @Volatile private var jmdns: JmDNS? = null
    @Volatile private var registeredServiceInfo: ServiceInfo? = null
    @Volatile private var serviceListener: ServiceListener? = null
    @Volatile var isRegistered = false
        private set
    @Volatile var isDiscovering = false
        private set

    private fun getOrCreateJmDNS(): JmDNS? {
        val existing = jmdns
        if (existing != null) return existing
        return try {
            val instance = JmDNS.create(InetAddress.getLocalHost(), serviceName)
            jmdns = instance
            instance
        } catch (e: Exception) {
            Log.e("NsdManagerHelper", "Failed to create JmDNS instance", e)
            null
        }
    }

    fun registerService(port: Int) {
        scope.launch(Dispatchers.IO) {
            if (isRegistered) unregisterServiceInternal()
            try {
                val jmdnsInstance = getOrCreateJmDNS() ?: return@launch
                val props = mapOf("id" to app.effectiveDeviceId, "nm" to Build.MODEL)
                val info = ServiceInfo.create(serviceType, serviceName, port, 0, 0, props)
                jmdnsInstance.registerService(info)
                registeredServiceInfo = info
                isRegistered = true
                Log.d("NsdManagerHelper", "JmDNS service registered on port $port: $serviceName")
            } catch (e: Exception) {
                isRegistered = false
                Log.e("NsdManagerHelper", "JmDNS service registration failed", e)
            }
        }
    }

    fun unregisterService() {
        scope.launch(Dispatchers.IO) {
            unregisterServiceInternal()
        }
    }

    private fun unregisterServiceInternal() {
        val info = registeredServiceInfo
        val instance = jmdns
        if (info != null && instance != null) {
            try {
                instance.unregisterService(info)
                Log.d("NsdManagerHelper", "JmDNS service unregistered")
            } catch (e: Exception) {
                Log.e("NsdManagerHelper", "JmDNS unregister failed", e)
            } finally {
                registeredServiceInfo = null
                isRegistered = false
            }
        }
    }

    fun discoverServices(onServiceResolved: (String, Int, String, String) -> Unit, onError: (Int) -> Unit) {
        if (isDiscovering) stopDiscovery()
        scope.launch(Dispatchers.IO) {
            try {
                val instance = getOrCreateJmDNS()
                if (instance == null) {
                    withContext(Dispatchers.Main) { onError(-1) }
                    return@launch
                }

                for (info in instance.list(serviceType)) {
                    processResolvedService(info, onServiceResolved)
                }

                val listener = object : ServiceListener {
                    override fun serviceAdded(event: ServiceEvent) {
                        instance.requestServiceInfo(event.type, event.name, 1000)
                    }

                    override fun serviceRemoved(event: ServiceEvent) {}

                    override fun serviceResolved(event: ServiceEvent) {
                        event.info?.let { processResolvedService(it, onServiceResolved) }
                    }
                }

                serviceListener = listener
                instance.addServiceListener(serviceType, listener)
                isDiscovering = true
                Log.d("NsdManagerHelper", "JmDNS service discovery started")
            } catch (e: Exception) {
                Log.e("NsdManagerHelper", "Exception starting JmDNS discovery", e)
                isDiscovering = false
                withContext(Dispatchers.Main) { onError(-1) }
            }
        }
    }

    private fun processResolvedService(info: ServiceInfo, onServiceResolved: (String, Int, String, String) -> Unit) {
        val peerId = info.getPropertyString("id") ?: ""
        val peerName = info.getPropertyString("nm") ?: info.name

        val hosts = info.inetAddresses.filter { !it.isLoopbackAddress && it is Inet4Address }
        val host = hosts.firstOrNull()?.hostAddress ?: info.hostAddresses.firstOrNull()?.let {
            val idx = it.indexOf('%')
            if (idx != -1) it.substring(0, idx) else it
        }

        if (host != null && peerId.isNotEmpty() && peerId != "unknown" && peerId != app.effectiveDeviceId && peerName != serviceName) {
            Log.d("NsdManagerHelper", "JmDNS service resolved: $peerName at $host:${info.port} (id=$peerId)")
            onServiceResolved(host, info.port, peerId, peerName)
        }
    }

    fun stopDiscovery() {
        val listener = serviceListener
        val instance = jmdns
        if (listener != null && instance != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    instance.removeServiceListener(serviceType, listener)
                    Log.d("NsdManagerHelper", "JmDNS discovery stopped")
                } catch (e: Exception) {
                    Log.e("NsdManagerHelper", "Exception stopping JmDNS discovery", e)
                } finally {
                    serviceListener = null
                    isDiscovering = false
                }
            }
        }
    }

    fun release() {
        scope.launch(Dispatchers.IO) {
            unregisterServiceInternal()
            stopDiscovery()
            try {
                jmdns?.close()
            } catch (_: Exception) {}
            jmdns = null
        }
    }
}
