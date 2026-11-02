package de.marcely.notifsyncer.sync

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.network.ConnectionManager
import de.marcely.notifsyncer.network.ConnectionStatus
import de.marcely.notifsyncer.settings.SettingsManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.time.Duration.Companion.milliseconds

class SyncController(private val context: Context) {
    private val app = context.applicationContext as MessengerApp
    private val wifiManager = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var lastNetworkState: String? = null

    private val _protocolEvents = MutableSharedFlow<String>()
    val protocolEvents = _protocolEvents.asSharedFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            debounceNetworkChange()
        }

        override fun onLost(network: Network) {
            debounceNetworkChange()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            // Ignore minor signal strength changes to avoid log spam
        }
    }

    private var networkChangeJob: Job? = null
    private fun debounceNetworkChange() {
        networkChangeJob?.cancel()
        networkChangeJob = scope.launch {
            delay(1000)
            onNetworkChanged()
        }
    }

    init {
        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            connectivityManager.registerNetworkCallback(request, networkCallback)
        } catch (e: Exception) {
            Log.e("SyncController", "Failed to register network callback", e)
        }
    }

    fun onNetworkChanged() {
        val currentSsid = getCurrentSsid() ?: "DISCONNECTED"
        val isApEnabled = isHotspotEnabled()
        val newState = "SSID:$currentSsid|AP:$isApEnabled"
        
        if (newState == lastNetworkState) return
        lastNetworkState = newState

        val mode = app.settingsManager.autoStartMode
        Log.d("SyncController", "Network state changed: $newState (Mode: $mode)")

        when (mode) {
            SettingsManager.AutoStartMode.MANUAL -> { }
            SettingsManager.AutoStartMode.WIFI_WHITELIST -> {
                if (currentSsid != "DISCONNECTED" && app.settingsManager.ssidWhitelist.contains(currentSsid)) {
                    startSync()
                } else {
                    stopSync()
                }
            }
            SettingsManager.AutoStartMode.HOTSPOT_WHITELIST -> {
                if (isApEnabled) {
                    startSync()
                } else {
                    stopSync()
                }
            }
        }
    }

    private fun getCurrentSsid(): String? {
        @Suppress("DEPRECATION")
        val info = wifiManager.connectionInfo
        if (info == null || info.bssid == null) return null
        val ssid = info.ssid?.removeSurrounding("\"") ?: ""
        return if (ssid == "<unknown ssid>" || ssid.isEmpty()) null else ssid
    }

    private fun isHotspotEnabled(): Boolean {
        return try {
            val method = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
            method.invoke(wifiManager) as Boolean
        } catch (_: Exception) {
            false
        }
    }

    fun onPeerConnected(peerId: String) {
        Log.d("SyncController", "Peer connected: $peerId")
    }

    fun onProtocolVersionMismatch(peerName: String) {
        onProtocolEvent("Device '$peerName' tried to connect, but uses a different protocol version.")
    }

    fun onPeerRemovedUs(peerName: String) {
        onProtocolEvent("Connection closed: '$peerName' has removed this device from its authorized list.")
    }

    fun onProtocolEvent(message: String) {
        scope.launch {
            _protocolEvents.emit(message)
        }
    }

    fun onServerPortReady(port: Int) {
        app.nsdHelper.registerService(port)
    }

    private fun startSync() {
        if (app.connectionManager.connectionStatus.value !is ConnectionStatus.Idle) return
        Log.d("SyncController", "Auto-starting sync")
        acquireWifiLock()
        acquireMulticastLock()
        app.connectionManager.start()
    }

    fun startManualDiscovery() {
        acquireWifiLock()
        acquireMulticastLock()
        app.connectionManager.start()
    }

    private fun acquireWifiLock() {
        try {
            if (wifiLock == null) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wifiManager.createWifiLock(mode, "NotifSyncer:SyncLock")
            }
            if (wifiLock?.isHeld == false) wifiLock?.acquire()
        } catch (e: Exception) {
            Log.e("SyncController", "Failed to acquire WiFi lock", e)
        }
    }

    private fun releaseWifiLock() {
        if (wifiLock?.isHeld == true) wifiLock?.release()
    }

    private fun acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                multicastLock = wifiManager.createMulticastLock("NotifSyncer:MulticastLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) multicastLock?.acquire()
        } catch (e: Exception) {
            Log.e("SyncController", "Failed to acquire Multicast lock", e)
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (e: Exception) {
            Log.e("SyncController", "Failed to release Multicast lock", e)
        }
    }

    private fun stopSync() {
        if (app.connectionManager.connectionStatus.value is ConnectionStatus.Idle) return
        Log.d("SyncController", "Auto-stopping sync")
        releaseWifiLock()
        releaseMulticastLock()
        app.connectionManager.stop()
        app.nsdHelper.unregisterService()
        app.nsdHelper.stopDiscovery()
    }
}
