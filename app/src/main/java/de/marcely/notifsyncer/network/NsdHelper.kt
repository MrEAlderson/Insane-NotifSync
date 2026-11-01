package de.marcely.notifsyncer.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import java.util.UUID

class NsdHelper(context: Context) {
    private val app = context.applicationContext as MessengerApp
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val serviceType = "_messenger_sync._tcp"
    private val serviceNameBase = "MessengerSyncDevice"

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var currentUniqueName: String? = null

    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var isResolving = false

    fun registerService(port: Int) {
        unregisterService() 

        currentUniqueName = "${serviceNameBase}_${UUID.randomUUID().toString().substring(0, 8)}"
        
        val serviceInfo = NsdServiceInfo().apply {
            this.serviceName = currentUniqueName
            this.serviceType = this@NsdHelper.serviceType
            setPort(port)
            setAttribute("id", app.deviceId)
            setAttribute("nm", android.os.Build.MODEL)
        }

        registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                Log.d("NsdHelper", "Service successfully registered: ${serviceInfo.serviceName}")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.e("NsdHelper", "Service registration failed: $errorCode")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                Log.d("NsdHelper", "Service unregistered: ${serviceInfo.serviceName}")
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.e("NsdHelper", "Service unregistration failed: $errorCode")
            }
        }

        Log.d("NsdHelper", "Registering service: $currentUniqueName type: $serviceType on port: $port")
        nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)
    }

    fun discoverServices(onServiceResolved: (String, Int, String, String) -> Unit, onError: (Int) -> Unit) {
        if (discoveryListener != null) {
            stopDiscovery()
        }

        discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                Log.d("NsdHelper", "Discovery started for $regType")
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                Log.d("NsdHelper", "Service found: ${service.serviceName} type: ${service.serviceType}")
                if (service.serviceType.contains(serviceType)) {
                    queueResolve(service, onServiceResolved)
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                onError(errorCode)
                discoveryListener = null
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                discoveryListener = null
            }
        }

        nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
    }

    @Synchronized
    private fun queueResolve(service: NsdServiceInfo, onServiceResolved: (String, Int, String, String) -> Unit) {
        if (currentUniqueName != null && service.serviceName == currentUniqueName) {
            Log.d("NsdHelper", "Skipping resolve for our own registered server service: ${service.serviceName}")
            return
        }

        if (resolveQueue.none { it.serviceName == service.serviceName }) {
            resolveQueue.addLast(service)
        }
        processNextResolve(onServiceResolved)
    }

    @Synchronized
    private fun processNextResolve(onServiceResolved: (String, Int, String, String) -> Unit) {
        if (isResolving || resolveQueue.isEmpty()) return

        val service = resolveQueue.removeFirst()
        isResolving = true

        Log.d("NsdHelper", "Resolving service: ${service.serviceName}")
        nsdManager.resolveService(service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w("NsdHelper", "Resolve failed for ${service.serviceName}: $errorCode")
                synchronized(this@NsdHelper) {
                    isResolving = false
                    processNextResolve(onServiceResolved)
                }
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                Log.d("NsdHelper", "Service resolved: ${serviceInfo.serviceName} at ${serviceInfo.host}:${serviceInfo.port}")

                val peerId = serviceInfo.attributes["id"]?.let { String(it) }
                    ?: serviceInfo.attributes["ID"]?.let { String(it) }
                    ?: "unknown"
                val peerName = serviceInfo.attributes["nm"]?.let { String(it) }
                    ?: serviceInfo.attributes["NM"]?.let { String(it) }
                    ?: serviceInfo.serviceName

                if (peerId == app.deviceId) {
                    Log.d("NsdHelper", "Found service with matching deviceId ($peerId), ignoring self/duplicate")
                    synchronized(this@NsdHelper) {
                        isResolving = false
                        processNextResolve(onServiceResolved)
                    }
                    return
                }

                val hostAddress = serviceInfo.host?.hostAddress ?: ""

                if (hostAddress.isNotEmpty()) {
                    onServiceResolved(hostAddress, serviceInfo.port, peerId, peerName)
                }

                synchronized(this@NsdHelper) {
                    isResolving = false
                    processNextResolve(onServiceResolved)
                }
            }
        })
    }

    fun stopDiscovery() {
        synchronized(this) {
            resolveQueue.clear()
            isResolving = false
        }
        discoveryListener?.let {
            try {
                nsdManager.stopServiceDiscovery(it)
            } catch (e: Exception) {
            }
        }
        discoveryListener = null
    }

    fun unregisterService() {
        registrationListener?.let { 
            try {
                nsdManager.unregisterService(it)
            } catch (e: Exception) {
            }
        }
        registrationListener = null
        currentUniqueName = null
    }
}
