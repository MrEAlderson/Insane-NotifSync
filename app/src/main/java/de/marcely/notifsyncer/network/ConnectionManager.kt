package de.marcely.notifsyncer.network

import de.marcely.notifsyncer.MessengerApp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*

class ConnectionManager(private val app: MessengerApp) {
    private val _engine = MutableStateFlow<P2pSyncEngine?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val connectionStatus: StateFlow<ConnectionStatus> = _engine.flatMapLatest { it?.connectionStatus ?: flowOf(ConnectionStatus.Idle) }
        .stateIn(app.connectionManagerScope, SharingStarted.Eagerly, ConnectionStatus.Idle)

    @OptIn(ExperimentalCoroutinesApi::class)
    // No engine means no events: emptyFlow() instead of a throwaway MutableSharedFlow nobody emits to.
    val incomingEvents = _engine.flatMapLatest { it?.incomingEvents ?: emptyFlow() }
        // Few: packets can carry pictures. With slow receivers the engine reads more slowly.
        .buffer(16)
        .shareIn(app.connectionManagerScope, SharingStarted.Eagerly)

    @OptIn(ExperimentalCoroutinesApi::class)
    val connectedPeers = _engine.flatMapLatest { it?.connectedPeers ?: flowOf(emptySet()) }
        .stateIn(app.connectionManagerScope, SharingStarted.Eagerly, emptySet())

    /**
     * Whether a device is connected right now. Prefer this over checking [connectionStatus] for
     * [ConnectionStatus.Connected]: the peer set is updated the moment a connection ends.
     */
    val isAnyPeerConnected: StateFlow<Boolean> = connectedPeers.map { it.isNotEmpty() }
        .stateIn(app.connectionManagerScope, SharingStarted.Eagerly, false)

    @OptIn(ExperimentalCoroutinesApi::class)
    val discoveredPairingPeers = _engine.flatMapLatest { it?.discoveredPairingPeers ?: flowOf(emptyList()) }
        .stateIn(app.connectionManagerScope, SharingStarted.Eagerly, emptyList())

    val currentPeerId: String? get() = _engine.value?.currentPeerId

    /** The running search for devices, or null while none runs. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val search: StateFlow<P2pSyncEngine.SearchState?> = _engine.flatMapLatest { it?.search ?: flowOf(null) }
        .stateIn(app.connectionManagerScope, SharingStarted.Eagerly, null)

    /** Devices the running search is looking for, or null while no search runs. */
    val searchTargets: StateFlow<Set<String>?> = search.map { it?.targets }
        .stateIn(app.connectionManagerScope, SharingStarted.Eagerly, null)

    /** Stops the running search; automatic retries pause until the next trigger. */
    fun cancelSearch() {
        _engine.value?.cancelSearch()
    }

    /** Ends the running search without pausing later ones. */
    fun stopRunningSearch() {
        _engine.value?.stopRunningSearch()
    }

    companion object {
        const val PROTOCOL_MAGIC = 0x494E534E // "INSN"
        /**
         * Both devices need the same. 2: a login that can't be echoed, keys per connection, and
         * pairings that only end with an encrypted packet.
         */
        const val PROTOCOL_VERSION = 2

        /** Optional packets: [NetPacket.CarAppsRequest] and [NetPacket.CarAppsList]. */
        const val FEATURE_CAR_APPS = "car_apps"

        /**
         * Optional packets: [NetPacket.MediaSubscribe], [NetPacket.MediaStates],
         * [NetPacket.MediaCommand] and [NetPacket.MediaCommandFailed].
         */
        const val FEATURE_CAR_MEDIA = "car_media"

        /**
         * Optional packets: [NetPacket.MediaBrowseRequest] and [NetPacket.MediaBrowseResult], and
         * the PLAY_ITEM media command.
         */
        const val FEATURE_CAR_MEDIA_BROWSE = "car_media_browse"

        /** [NetPacket.NotificationActionRequest.fromRecent]: replies to recent conversations. */
        const val FEATURE_CAR_RECENT_REPLIES = "car_recent_replies"

        /** Reply fields of a notification arrive as [de.marcely.notifsyncer.network.serializers.PlainRemoteInput]. */
        const val FEATURE_PLAIN_REMOTE_INPUT = "plain_remote_input"

        /** [NetPacket.SharedDestinationResult]: a shared destination is answered. */
        const val FEATURE_DESTINATION_RESULT = "destination_result"

        /** [NetPacket.AssistantActionRequest] and [NetPacket.AssistantActionResult]: DriveBy-Auto's assistant actions. */
        const val FEATURE_ASSISTANT_ACTIONS = "assistant_actions"

        /** [NetPacket.NotificationActionResult]: replies are answered with whether they went out. */
        const val FEATURE_ACTION_RESULT = "action_result"

        /**
         * Not a packet: DriveBy-Auto is installed on the announcing device. Only says whether
         * "Assistant Actions" has a use with that device.
         */
        const val FEATURE_HAS_DRIVEBY_AUTO = "has_driveby_auto"

        /**
         * Announced in the Handshake only while "Pair Device" is open: other devices list just
         * those that announce it, as all others would reject the pairing.
         */
        const val FEATURE_PAIRING_OPEN = "pairing_open"

        /**
         * Announced in every Handshake. Only says which packets this version can read; whether a
         * feature is used is decided by its own (off by default) setting.
         */
        val SUPPORTED_FEATURES = listOf(FEATURE_CAR_APPS, FEATURE_CAR_MEDIA, FEATURE_CAR_MEDIA_BROWSE, FEATURE_CAR_RECENT_REPLIES, FEATURE_PLAIN_REMOTE_INPUT, FEATURE_DESTINATION_RESULT, FEATURE_ASSISTANT_ACTIONS, FEATURE_ACTION_RESULT)
    }

    fun start() {
        stop()
        val newEngine = P2pSyncEngine(app)
        _engine.value = newEngine
        newEngine.start()
    }

    fun stop() {
        val engine = _engine.value ?: return
        engine.stop()
        engine.shutdown()
        _engine.value = null
    }

    /**
     * Peers the user disconnected by hand ("Close connection"). Neither side's automatic search
     * would otherwise respect that: ours reconnects on its next round, theirs connects to us.
     * Cleared per device by an explicit reconnect, and when the process restarts.
     */
    val userClosedPeers: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Peers the user connected by hand: "Hotspot Detection" doesn't leave them out. */
    val userRequestedPeers: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Whether to neither search for nor accept [deviceId] right now. */
    fun isLeftOutByHotspot(deviceId: String): Boolean =
        deviceId !in userRequestedPeers && app.syncController.isLeftOutByHotspot(deviceId)

    fun disconnect() {
        _engine.value?.disconnect()
    }

    /** "Close connection": disconnect and keep it closed until the user reconnects. */
    fun closeByUser() {
        _engine.value?.let { engine ->
            engine.currentPeerId?.let {
                userClosedPeers.add(it)
                userRequestedPeers.remove(it)
            }
            engine.disconnect()
        }
    }

    /**
     * The device's networks changed: drop a connection whose network is gone, re-advertise on the
     * current interfaces and search for missing devices right away.
     */
    fun onNetworkChanged(addressesChanged: Boolean) {
        val engine = _engine.value ?: return
        engine.dropIfNetworkGone()
        if (addressesChanged) engine.onNetworkChanged()
    }

    /** The user switched to constant searching: don't sit out the current pause. */
    fun skipRetryPause() {
        _engine.value?.skipRetryPause()
    }

    fun connectAll() {
        if (app.securityManager.getAuthorizedDevices().isEmpty()) {
            return
        }
        if (_engine.value == null) {
            start()
        }
        _engine.value?.startDiscoveryOnce()
    }

    fun connectToDevice(deviceId: String) {
        if (!app.securityManager.isDeviceAuthorized(deviceId)) return
        userClosedPeers.remove(deviceId)
        userRequestedPeers.add(deviceId)
        if (_engine.value == null) {
            start()
        }
        _engine.value?.connectToDevice(deviceId)
    }

    fun startPairingDiscovery() {
        if (_engine.value == null) {
            start()
        }
        _engine.value?.startPairingDiscovery()
    }

    fun stopPairingDiscovery() {
        _engine.value?.stopPairingDiscovery()
    }

    fun connectTo(host: String, port: Int, peerName: String? = null, onConnected: (() -> Unit)? = null) {
        if (_engine.value == null) {
            start()
        }
        _engine.value?.connectTo(host, port, peerName, onConnected)
    }

    /** See [SyncEngine.sendEvent]: false if the event was dropped. */
    fun sendEvent(event: NetPacket): Boolean = _engine.value?.sendEvent(event) == true

    /** See [SyncEngine.peerSupports]. */
    fun peerSupports(feature: String): Boolean = _engine.value?.peerSupports(feature) == true

    fun sendDeauthorize() {
        _engine.value?.sendDeauthorize()
    }

    fun updateStatus(status: ConnectionStatus) {
        _engine.value?.updateStatus(status)
    }

    fun acceptPairing(request: NetPacket.PairingRequest) {
        _engine.value?.acceptPairing(request)
    }

    fun initiatePairing() {
        _engine.value?.initiatePairing()
    }

    fun declinePairing() {
        _engine.value?.declinePairing()
    }
}
