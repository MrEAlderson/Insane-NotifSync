package de.marcely.notifsyncer.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import de.marcely.notifsyncer.MessengerApp

class NsdManagerHelper(context: Context) {
    private val app = context.applicationContext as MessengerApp
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager

    private val serviceType = "_messenger_sync._tcp."
    private val serviceName = "NotifSyncer_${app.effectiveDeviceId.take(8)}"

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var isRegistered = false
    private var isDiscovering = false

    fun registerService(port: Int) {
        if (isRegistered) unregisterService()
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = this@NsdManagerHelper.serviceName
            serviceType = this@NsdManagerHelper.serviceType
            setPort(port)
            setAttribute("id", app.effectiveDeviceId)
            setAttribute("nm", Build.MODEL)
        }

        registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(nsdServiceInfo: NsdServiceInfo) {
                isRegistered = true
                Log.d("NsdManagerHelper", "Service registered successfully: ${nsdServiceInfo.serviceName}")
            }
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                isRegistered = false
                Log.e("NsdManagerHelper", "Service registration failed: errorCode=$errorCode")
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                isRegistered = false
                Log.d("NsdManagerHelper", "Service unregistered")
            }
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.e("NsdManagerHelper", "Service unregistration failed: errorCode=$errorCode")
            }
        }

        try {
            nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        } catch (e: Exception) {
            Log.e("NsdManagerHelper", "Exception registering service", e)
        }
    }

    fun unregisterService() {
        val listener = registrationListener ?: return
        try {
            nsdManager.unregisterService(listener)
        } catch (e: Exception) {
            Log.e("NsdManagerHelper", "Exception unregistering service", e)
        } finally {
            registrationListener = null
            isRegistered = false
        }
    }



    private val resolveQueue = java.util.ArrayDeque<NsdServiceInfo>()
    private var isResolving = false

    @Synchronized
    private fun queueResolve(service: NsdServiceInfo, onServiceResolved: (String, Int, String, String) -> Unit) {
        resolveQueue.add(service)
        processResolveQueue(onServiceResolved)
    }

    @Synchronized
    private fun processResolveQueue(onServiceResolved: (String, Int, String, String) -> Unit) {
        if (isResolving || resolveQueue.isEmpty()) return
        val service = resolveQueue.poll() ?: return
        isResolving = true
        try {
            nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w("NsdManagerHelper", "Resolve failed for ${serviceInfo.serviceName}: errorCode=$errorCode")
                    synchronized(this@NsdManagerHelper) {
                        isResolving = false
                        processResolveQueue(onServiceResolved)
                    }
                }

                override fun onServiceResolved(resolvedInfo: NsdServiceInfo) {
                    try {
                        val host = resolvedInfo.host?.hostAddress?.let {
                            val percentIdx = it.indexOf('%')
                            if (percentIdx != -1) it.substring(0, percentIdx) else it
                        }
                        if (host != null) {
                            val port = resolvedInfo.port
                            val peerId = resolvedInfo.attributes["id"]?.let { String(it, Charsets.UTF_8) } ?: ""
                            val peerName = resolvedInfo.attributes["nm"]?.let { String(it, Charsets.UTF_8) } ?: resolvedInfo.serviceName

                            if (peerId.isNotEmpty() && peerId != "unknown" && peerId != app.effectiveDeviceId && peerName != serviceName) {
                                Log.d("NsdManagerHelper", "Service resolved: $peerName at $host:$port (id=$peerId)")
                                onServiceResolved(host, port, peerId, peerName)
                            }
                        }
                    } finally {
                        synchronized(this@NsdManagerHelper) {
                            isResolving = false
                            processResolveQueue(onServiceResolved)
                        }
                    }
                }
            })
        } catch (e: Exception) {
            Log.e("NsdManagerHelper", "Exception resolving service", e)
            synchronized(this@NsdManagerHelper) {
                isResolving = false
                processResolveQueue(onServiceResolved)
            }
        }
    }

    fun discoverServices(onServiceResolved: (String, Int, String, String) -> Unit, onError: (Int) -> Unit) {
        if (isDiscovering) stopDiscovery()
        synchronized(this) {
            resolveQueue.clear()
            isResolving = false
        }

        discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                isDiscovering = true
                Log.d("NsdManagerHelper", "Service discovery started")
            }
            override fun onServiceFound(service: NsdServiceInfo) {
                Log.d("NsdManagerHelper", "Service found: ${service.serviceName}")
                if (service.serviceType == serviceType) {
                    if (service.serviceName == serviceName || service.serviceName.contains(app.effectiveDeviceId.take(8))) {
                        return
                    }
                    queueResolve(service, onServiceResolved)
                }
            }
            override fun onServiceLost(service: NsdServiceInfo) {
                Log.d("NsdManagerHelper", "Service lost: ${service.serviceName}")
            }
            override fun onDiscoveryStopped(serviceType: String) {
                isDiscovering = false
                Log.d("NsdManagerHelper", "Discovery stopped")
            }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                isDiscovering = false
                Log.e("NsdManagerHelper", "Start discovery failed: errorCode=$errorCode")
                onError(errorCode)
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.e("NsdManagerHelper", "Stop discovery failed: errorCode=$errorCode")
            }
        }

        try {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (e: Exception) {
            Log.e("NsdManagerHelper", "Exception starting discovery", e)
            onError(-1)
        }
    }

    fun stopDiscovery() {
        val listener = discoveryListener ?: return
        try {
            nsdManager.stopServiceDiscovery(listener)
        } catch (e: Exception) {
            Log.e("NsdManagerHelper", "Exception stopping discovery", e)
        } finally {
            discoveryListener = null
            isDiscovering = false
        }
    }

    fun release() {
        unregisterService()
        stopDiscovery()
    }
}
