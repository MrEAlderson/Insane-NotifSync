package de.marcely.notifsyncer.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.network.ConnectionStatus
import de.marcely.notifsyncer.settings.SettingsManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock

class SyncController(private val context: Context) {
    private val app = context.applicationContext as MessengerApp
    private val wifiManager = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _networkVersion = MutableStateFlow(0)
    val networkVersion: StateFlow<Int> = _networkVersion.asStateFlow()

    /**
     * Whether there is a local network the other device could be reached on: connected to a Wi-Fi
     * (or Ethernet) network, or the hotspot is on. Optimistic until the first check.
     */
    private val _hasLocalNetwork = MutableStateFlow(true)
    val hasLocalNetwork: StateFlow<Boolean> = _hasLocalNetwork.asStateFlow()

    /** This device's local IP address(es), or "127.0.0.1" while it has none. */
    private val _localIpAddress = MutableStateFlow(app.nsdManagerHelper.getLocalIpAddress())
    val localIpAddress: StateFlow<String> = _localIpAddress.asStateFlow()
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob() + CoroutineExceptionHandler { _, t ->
        Log.e("SyncController", "Uncaught coroutine error", t)
    })
    
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var lastNetworkState: String? = null

    private val _protocolEvents = MutableSharedFlow<String>()
    val protocolEvents = _protocolEvents.asSharedFlow()
    /** Sticky notices raised while no UI was collecting; delivered to the next collector. Main-only. */
    private val pendingStickyEvents = ArrayDeque<String>()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            debounceNetworkChange()
        }

        override fun onLost(network: Network) {
            debounceNetworkChange()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            debounceNetworkChange()
        }

        // The IP address is often assigned only after onAvailable (DHCP); this is when it arrives.
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            debounceNetworkChange()
        }
    }

    private var networkChangeJob: Job? = null
    private fun debounceNetworkChange() {
        // Called on ConnectivityManager's thread; on Main it can't race with itself.
        scope.launch {
            // Not restarted by every event: a steady stream (signal updates) would put it off forever.
            if (networkChangeJob?.isActive == true) return@launch
            networkChangeJob = scope.launch {
                delay(1000)
                onNetworkChanged()
            }
        }
    }

    private var recheckJob: Job? = null

    /**
     * The Wi-Fi or the hotspot switched on/off (main thread). Checks now and again shortly after:
     * the hotspot's address only comes (or goes) a moment later, and nothing else reports that.
     */
    fun onWifiOrHotspotSwitched() {
        onNetworkChanged()
        recheckJob?.cancel()
        recheckJob = scope.launch {
            for (pause in listOf(1500L, 3500L)) {
                delay(pause)
                onNetworkChanged()
            }
        }
    }

    /** Checks run one after the other, so a slow old one can't overwrite a newer result. */
    private val networkCheck = kotlinx.coroutines.sync.Mutex()

    init {
        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                // Also networks without internet, which isWifiConnected() counts too.
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager.registerNetworkCallback(request, networkCallback)
        } catch (e: Exception) {
            Log.e("SyncController", "Failed to register network callback", e)
        }
        manageWifiLock()
        deliverStickyEventsOnSubscribe()
        app.securityManager.consumePairingsResetNotice()?.let { onProtocolEvent(it, sticky = true) }
    }

    private fun deliverStickyEventsOnSubscribe() {
        _protocolEvents.subscriptionCount.onEach { count ->
            while (count > 0 && pendingStickyEvents.isNotEmpty()) {
                _protocolEvents.emit(pendingStickyEvents.removeFirst())
            }
        }.launchIn(scope)
    }

    /**
     * Hold the Wi-Fi lock only while searching, handshaking or connected. A connected device
     * always counts, whatever the status says: releasing the lock lets Wi-Fi power save delay
     * packets for long enough to break the connection.
     */
    private fun manageWifiLock() {
        combine(app.connectionManager.connectionStatus, app.connectionManager.isAnyPeerConnected) { status, connected ->
            connected || when (status) {
                is ConnectionStatus.Scanning,
                is ConnectionStatus.Connecting,
                is ConnectionStatus.Handshaking,
                is ConnectionStatus.PairingRequested,
                is ConnectionStatus.Connected -> true
                else -> false
            }
        }.distinctUntilChanged().onEach { needed ->
            if (needed) acquireWifiLock() else releaseWifiLock()
        }.launchIn(scope)
    }

    /**
     * Re-evaluates the network and, if the auto-start setting allows it, starts syncing.
     * Safe to call from any thread: the Wi-Fi/hotspot binder lookups run on IO, state on Main.
     */
    fun onNetworkChanged() {
        scope.launch { networkCheck.withLock { checkNetwork() } }
    }

    /** The next check counts as a new network, so auto-start looks at it again. Main thread. */
    fun forgetNetworkState() {
        lastNetworkState = null
    }

    private suspend fun checkNetwork() {
        val (ssid, isApEnabled, isWifiConnected) = withContext(Dispatchers.IO) {
            // Loads the pairings, should they not be yet: below, on Main, that would block.
            app.securityManager.getAuthorizedDevices()
            Triple(getCurrentSsid(), isHotspotEnabled(), isWifiConnected())
        }
        val ip = withContext(Dispatchers.IO) { app.nsdManagerHelper.getLocalIpAddress() }
        val hasLocalNetwork = isWifiConnected || isApEnabled
        // Devices connected by hand stay allowed until this hotspot session ends.
        if (!isApEnabled) app.connectionManager.userRequestedPeers.clear()
        // Any change here counts for the UI, including an IP address that only arrived now.
        val addressesChanged = hasLocalNetwork != _hasLocalNetwork.value || ip != _localIpAddress.value
        if (addressesChanged) {
            _hasLocalNetwork.value = hasLocalNetwork
            _localIpAddress.value = ip
            _networkVersion.update { it + 1 }
        }
        // Drops a connection whose network vanished (so the UI updates at once), and on an
        // address change re-advertises on the new interfaces (e.g. the hotspot came up after
        // the app started) and searches again right away.
        withContext(Dispatchers.IO) { app.connectionManager.onNetworkChanged(addressesChanged) }

        // Auto-start only reacts to a different network, not to address or signal updates.
        val newState = "SSID:${ssid ?: "DISCONNECTED"}|AP:$isApEnabled|WIFI:$isWifiConnected"
        if (newState == lastNetworkState) return
        lastNetworkState = newState
        _networkVersion.update { it + 1 }

        val allowed = isAutoStartAllowed(ssid, isApEnabled)
        // Only when the condition is lost just now: a search started by hand while away stays.
        if (!allowed && wasAutoStartAllowed && app.settingsManager.stopSearchWhenAway &&
            app.settingsManager.autoStartMode != SettingsManager.AutoStartMode.MANUAL) {
            app.connectionManager.stopRunningSearch()
        }
        wasAutoStartAllowed = allowed

        if (allowed) {
            Log.d("SyncController", "Network state changed: $newState. Auto-starting connect all.")
            startSync()
        } else {
            Log.d("SyncController", "Network state changed: $newState. Auto-start not allowed by setting ${app.settingsManager.autoStartMode}.")
        }
    }

    private var wasAutoStartAllowed = false

    /**
     * Whether the engine may start a search on its own. Never in MANUAL ("Off"); in a whitelist
     * mode only false with "stop searching when away" on and its condition not met. Reads the
     * Wi-Fi state: call off Main.
     */
    fun isAutomaticSearchAllowed(): Boolean {
        return when (app.settingsManager.autoStartMode) {
            SettingsManager.AutoStartMode.ALWAYS -> true
            SettingsManager.AutoStartMode.MANUAL -> false
            else -> !app.settingsManager.stopSearchWhenAway ||
                isAutoStartAllowed(getCurrentSsid(), isHotspotEnabled())
        }
    }

    /**
     * Whether "Hotspot Detection" currently leaves [deviceId] alone: the hotspot is on and the
     * list names other devices, but not this one.
     */
    fun isLeftOutByHotspot(deviceId: String): Boolean = isLeftOutByHotspot(
        app.settingsManager.autoStartMode,
        app.settingsManager.hotspotWhitelist,
        deviceId,
        app.securityManager::isDeviceAuthorized,
        ::isHotspotEnabled
    )

    /** ALWAYS always starts; MANUAL never starts on its own; the whitelist modes only start on a listed SSID / with the hotspot on. */
    private fun isAutoStartAllowed(ssid: String?, isApEnabled: Boolean): Boolean {
        return when (app.settingsManager.autoStartMode) {
            SettingsManager.AutoStartMode.ALWAYS -> true
            SettingsManager.AutoStartMode.MANUAL -> false
            SettingsManager.AutoStartMode.WIFI_WHITELIST -> ssid != null && ssid in app.settingsManager.ssidWhitelist
            SettingsManager.AutoStartMode.HOTSPOT_WHITELIST -> isApEnabled
        }
    }

    private fun getCurrentSsid(): String? {
        @Suppress("DEPRECATION")
        val info = wifiManager.connectionInfo
        if (info == null || info.bssid == null) return null
        val ssid = info.ssid?.removeSurrounding("\"") ?: ""
        return if (ssid == "<unknown ssid>" || ssid.isEmpty()) null else ssid
    }

    /**
     * Connected to a Wi-Fi or Ethernet network, with or without internet. The SSID can't tell
     * (it's hidden without the location permission), so this asks the connectivity service.
     */
    private fun isWifiConnected(): Boolean {
        return try {
            @Suppress("DEPRECATION")
            connectivityManager.allNetworks.any { network ->
                val caps = connectivityManager.getNetworkCapabilities(network) ?: return@any false
                // A VPN lists the transports below it, and may do so a while after they are gone.
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@any false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            }
        } catch (e: Exception) {
            Log.w("SyncController", "Failed to read network state", e)
            true
        }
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

    /** When the user was last told about a device's other version: it keeps trying to connect. */
    private val versionNoticeAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun onProtocolVersionMismatch(peerId: String, peerName: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        val last = versionNoticeAt[peerId]
        if (last != null && now - last < VERSION_NOTICE_INTERVAL_MS) return
        // Any device in the network can cause these: not remembered without limit.
        if (versionNoticeAt.size >= 50) versionNoticeAt.clear()
        versionNoticeAt[peerId] = now
        // Kept until a screen is open: nothing else says why the devices don't connect anymore.
        onProtocolEvent("'$peerName' has a different version of this app. Update it on both devices to connect them.", sticky = true)
    }

    fun onPeerRemovedUs(peerName: String) {
        onProtocolEvent("Connection closed: '$peerName' has removed this device from its authorized list.")
    }

    /**
     * Shows [message] in the UI. Ordinary events are dropped if no screen is open; [sticky] ones
     * (e.g. "pairings were reset") are kept until a screen starts collecting.
     */
    fun onProtocolEvent(message: String, sticky: Boolean = false) {
        scope.launch {
            if (sticky && _protocolEvents.subscriptionCount.value == 0) {
                if (pendingStickyEvents.size >= 10) pendingStickyEvents.removeFirst()
                pendingStickyEvents.addLast(message)
            } else {
                _protocolEvents.emit(message)
            }
        }
    }

    private fun startSync() {
        Log.d("SyncController", "Auto-starting sync and connect all")
        app.connectionManager.connectAll()
    }

    fun acquireWifiLock() {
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

    fun releaseWifiLock() {
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (e: Exception) {
            Log.e("SyncController", "Failed to release WiFi lock", e)
        }
    }

    @Synchronized
    fun acquireMulticastLock() {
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

    @Synchronized
    fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (e: Exception) {
            Log.e("SyncController", "Failed to release Multicast lock", e)
        }
    }

    companion object {
        private const val VERSION_NOTICE_INTERVAL_MS = 10 * 60_000L

        /**
         * A list without any paired device counts as empty, so removing the last listed device
         * doesn't leave all others out. The hotspot is only asked about if the answer matters.
         */
        internal fun isLeftOutByHotspot(
            mode: SettingsManager.AutoStartMode,
            whitelist: Set<String>,
            deviceId: String,
            isPaired: (String) -> Boolean,
            isHotspotOn: () -> Boolean
        ): Boolean = mode == SettingsManager.AutoStartMode.HOTSPOT_WHITELIST &&
            deviceId !in whitelist && whitelist.any(isPaired) && isHotspotOn()
    }
}
