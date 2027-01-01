package de.marcely.notifsyncer.network

import android.os.Build
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.settings.SettingsManager
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.isClosed
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.readFully
import io.ktor.utils.io.readInt
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writeInt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalSerializationApi::class)
class P2pSyncEngine(app: MessengerApp, testDeviceId: String? = null) : SyncEngine(app, testDeviceId) {
    private val selectorManager = SelectorManager(Dispatchers.IO)
    @Volatile private var serverSocket: ServerSocket? = null
    private var discoveryJob: Job? = null
    private var pairingProbeJob: Job? = null
    private var searchJob: Job? = null

    /**
     * The devices a running search (automatic or requested) is looking for, or null while none
     * runs. Lets the UI show that connecting is in progress, and offer to cancel it.
     */
    private val _search = MutableStateFlow<SearchState?>(null)
    val search = _search.asStateFlow()

    /**
     * A running search: whom it looks for, and since when / for how long at most ([maxSeconds] is
     * null if the next one follows without a pause).
     */
    data class SearchState(val targets: Set<String>, val startedAt: Long, val maxSeconds: Int?)

    /** The user cancelled the automatic search: the retry loop waits for a new trigger. */
    @Volatile private var autoSearchPaused = false

    /** The running search was asked for by the user, so the other side is told. */
    @Volatile private var searchByUser = false

    override val isConnectingByUser: Boolean get() = searchByUser && searchJob?.isActive == true

    /** Starts [block] as the current search (at most [maxSeconds] long), tracked in [search]. */
    private fun launchSearch(targets: Set<String>, maxSeconds: Int, byUser: Boolean = false, block: suspend () -> Unit): Job {
        searchByUser = byUser
        val job = scope.launch(start = CoroutineStart.LAZY) { block() }
        searchJob = job
        val isConstant = app.settingsManager.isSearchConstant && app.settingsManager.autoStartMode != SettingsManager.AutoStartMode.MANUAL
        _search.value = SearchState(targets, System.currentTimeMillis(), maxSeconds.takeUnless { isConstant })
        // Only if no newer search replaced it in the meantime.
        job.invokeOnCompletion { if (searchJob === job) _search.value = null }
        job.start()
        return job
    }

    /**
     * Devices a search for all of them would look for: authorized, not connected, not closed by
     * the user, not left out by "Hotspot Detection".
     */
    private fun missingDevices(): Set<String> {
        val connected = connectedPeers.value
        val closedByUser = app.connectionManager.userClosedPeers
        return app.securityManager.getAuthorizedDevices().map { it.id }
            .filterTo(HashSet()) {
                it !in connected && it !in closedByUser && !app.connectionManager.isLeftOutByHotspot(it)
            }
    }

    /**
     * Stops the running search and pauses the automatic retries until something asks to connect
     * again (a network change, the automation, or the user).
     */
    fun cancelSearch() {
        autoSearchPaused = true
        searchJob?.cancel()
        _search.value = null
    }
    /** Ends the running search; unlike [cancelSearch], the retry loop carries on. */
    fun stopRunningSearch() {
        searchJob?.cancel()
    }

    @Volatile private var pairingDiscoveryHandle: NsdManagerHelper.DiscoveryHandle? = null
    @Volatile override var isPairingDiscoveryActive = false
    private val failedConnections = ConcurrentHashMap<String, Long>()

    data class PairingPeer(val host: String, val port: Int, val peerId: String, val peerName: String)

    private val _discoveredPairingPeers = MutableStateFlow<List<PairingPeer>>(emptyList())
    val discoveredPairingPeers = _discoveredPairingPeers.asStateFlow()

    companion object {
        const val DEFAULT_PORT = 43213
        private const val RETRY_COOLDOWN_MS = 2500L
        /** Max inbound sockets being handled at once; extra ones are closed straight away. */
        private const val MAX_INBOUND_CONNECTIONS = 8
        /**
         * TCP connect timeout of a direct probe. Hotspot clients in Wi-Fi power save often answer
         * the first packet only after 1 s or more; the old 800 ms made discovery hit-and-miss.
         */
        private const val PROBE_CONNECT_TIMEOUT_MS = 2500L
        /** Timeout of a connect to an address mDNS resolved (the peer is known to be there). */
        private const val RESOLVED_CONNECT_TIMEOUT_MS = 8000L
        /** Head start of the direct probes over an address outside our subnets. */
        private val OFF_LINK_CONNECT_DELAY = 4.seconds
        /** Probes running at once (a /24 subnet has 253 candidates). */
        private const val PROBE_PARALLELISM = 64
        /** Pause between two probe rounds of the same search. */
        private val PROBE_ROUND_INTERVAL = 3.seconds
        /** Backoff of the automatic search while devices are missing: first and longest pause. */
        private const val MIN_RETRY_DELAY_SECONDS = 10L
        private const val MAX_RETRY_DELAY_SECONDS = 120L
    }

    /** Outcome of one direct connect attempt. */
    private enum class ProbeResult {
        /** Something accepted the connection (handed off, or the host answered). */
        CONNECTED,
        /** The host is there but nothing listens on this port: try the next one. */
        REFUSED,
        /** No answer (timeout, no route): don't try more ports on this host this round. */
        UNREACHABLE,
        /** Not attempted, the search no longer needs it. */
        SKIPPED
    }

    /** Pause of the automatic search loop; reset when a connection drops so it reconnects soon. */
    @Volatile private var retryDelaySeconds = MIN_RETRY_DELAY_SECONDS

    private val inboundConnections = java.util.concurrent.atomic.AtomicInteger(0)

    override fun start() {
        // Not in the coroutine: it could run after (and undo) a stop() that came right behind.
        isIntentionalDisconnect = false
        stopped = false
        scope.launch(Dispatchers.IO) {
            try {
                val ss = bindServerSocket()
                val stoppedMeanwhile = synchronized(this@P2pSyncEngine) {
                    if (!stopped) {
                        serverSocket = ss
                        // Held for as long as we advertise: without it, Wi-Fi drops the multicast mDNS
                        // queries of the other device, so it can't find us while we aren't searching.
                        app.syncController.acquireMulticastLock()
                    }
                    stopped
                }
                if (stoppedMeanwhile) {
                    // stop() didn't know this socket yet: it would keep the port for good.
                    try { ss.close() } catch (_: Exception) {}
                    return@launch
                }

                val port = (ss.localAddress as? InetSocketAddress)?.port ?: DEFAULT_PORT
                updateStatus(ConnectionStatus.ServerListening(port))
                withContext(Dispatchers.Main) {
                    app.nsdManagerHelper.registerService(port)
                }
                Log.d("P2pSyncEngine", "P2P listening on port $port")

                launch(Dispatchers.IO) {
                    while (scope.isActive && !stopped) {
                        val clientSocket = try {
                            ss.accept()
                        } catch (e: Exception) {
                            if (scope.isActive && !stopped) {
                                delay(1000)
                                continue
                            } else break
                        }
                        if (inboundConnections.incrementAndGet() > MAX_INBOUND_CONNECTIONS) {
                            inboundConnections.decrementAndGet()
                            Log.w("P2pSyncEngine", "Too many inbound connections, rejecting one")
                            try { clientSocket.close() } catch (_: Exception) {}
                            continue
                        }
                        launch {
                            try {
                                handleConnection(clientSocket, isIncoming = true)
                            } finally {
                                inboundConnections.decrementAndGet()
                            }
                        }
                    }
                }

                startDiscoveryLoop()

            } catch (e: Exception) {
                if (!stopped) {
                    Log.e("P2pSyncEngine", "P2P engine error", e)
                    updateStatus(ConnectionStatus.Error(e.message ?: app.getString(R.string.status_unknown_error)))
                }
            }
        }
    }

    private suspend fun bindServerSocket(): ServerSocket {
        for (portOffset in 0..10) {
            val targetPort = DEFAULT_PORT + portOffset
            try {
                val ss = aSocket(selectorManager).tcp().bind(InetSocketAddress("0.0.0.0", targetPort))
                Log.d("P2pSyncEngine", "Successfully bound Ktor ServerSocket to port $targetPort")
                return ss
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Try next port if occupied
            }
        }
        return aSocket(selectorManager).tcp().bind(InetSocketAddress("0.0.0.0", 0))
    }

    override fun stop() {
        // Together with start() taking the server socket: either that sees this, or this sees the socket.
        val server = synchronized(this) {
            stopped = true
            isIntentionalDisconnect = true
            app.syncController.releaseMulticastLock()
            serverSocket.also { serverSocket = null }
        }
        discoveryJob?.cancel()
        pairingProbeJob?.cancel()
        searchJob?.cancel()
        app.nsdManagerHelper.release()
        // Close synchronously: callers (ConnectionManager.stop) cancel the scope right after this
        // returns, which would otherwise prevent the sockets from ever being closed.
        val active = connection
        try { disconnect() } catch (e: Exception) { Log.e("P2pSyncEngine", "Stop error", e) }
        try { server?.close() } catch (_: Exception) {}
        active?.let { it.close(); it.cancelOutput() }
        try { selectorManager.close() } catch (_: Exception) {}
    }

    fun startPairingDiscovery() {
        isPairingDiscoveryActive = true
        app.syncController.acquireMulticastLock()
        val port = (serverSocket?.localAddress as? InetSocketAddress)?.port ?: DEFAULT_PORT
        app.nsdManagerHelper.registerService(port)

        _discoveredPairingPeers.value = emptyList()
        // Addresses known to run the app. Asked again and again, so a device shows up (or goes)
        // soon after it opens (or closes) its pairing screen.
        val knownAddresses: MutableSet<Pair<String, Int>> = ConcurrentHashMap.newKeySet()

        // 1. Native / mDNS NSD discovery
        app.nsdManagerHelper.stopDiscovery(pairingDiscoveryHandle)
        pairingDiscoveryHandle = app.nsdManagerHelper.discoverServices(
            onServiceResolved = { host: String, portRes: Int, peerId: String, peerName: String ->
                if (peerId == effectiveDeviceId) return@discoverServices
                // mDNS doesn't tell whether the peer is pairing: ask it.
                if (knownAddresses.add(host to portRes)) {
                    Log.d("P2pSyncEngine", "Pairing candidate via NSD: $peerName at $host:$portRes")
                    scope.launch(Dispatchers.IO) { probeTargetPeer(host, portRes, knownAddresses) }
                }
            },
            onError = { e: Int ->
                Log.e("P2pSyncEngine", "Pairing NSD Discovery error: $e")
            }
        )

        // 2. Fast parallel candidate IP probing for headunits / Wi-Fi hotspots / emulators
        pairingProbeJob?.cancel()
        pairingProbeJob = scope.launch(Dispatchers.IO) {
            launch {
                while (isPairingDiscoveryActive && isActive) {
                    delay(PROBE_ROUND_INTERVAL)
                    coroutineScope {
                        for ((host, p) in knownAddresses) launch { probeTargetPeer(host, p, knownAddresses) }
                    }
                }
            }
            probeRepeatedly(isDone = { !isPairingDiscoveryActive }) { host, port ->
                probeTargetPeer(host, port, knownAddresses)
            }
        }
    }

    fun stopPairingDiscovery() {
        isPairingDiscoveryActive = false
        pairingProbeJob?.cancel()
        pairingProbeJob = null
        app.nsdManagerHelper.stopDiscovery(pairingDiscoveryHandle)
        pairingDiscoveryHandle = null
        // The multicast lock stays: it is held for as long as the engine runs.
        _discoveredPairingPeers.value = emptyList()
    }

    /**
     * One probe round over all candidate addresses, at most [PROBE_PARALLELISM] at once, most
     * likely ones first. Per host the default port comes first; the next ports are only tried
     * while the host actively refuses (so it is there, our app just bound another port).
     */
    private suspend fun probeRound(shouldStop: () -> Boolean, attempt: suspend (String, Int) -> ProbeResult) {
        val candidates = app.nsdManagerHelper.getProbingCandidateIps()
        val limiter = Semaphore(PROBE_PARALLELISM)
        coroutineScope {
            for (host in candidates) {
                launch(Dispatchers.IO) {
                    limiter.withPermit {
                        for (p in 0..4) {
                            if (shouldStop()) break
                            if (attempt(host, DEFAULT_PORT + p) != ProbeResult.REFUSED) break
                        }
                    }
                }
            }
        }
    }

    /** Opens a TCP connection to [host]:[port], telling a refused port apart from an absent host. */
    private suspend fun openSocket(host: String, port: Int, timeoutMs: Long): Pair<Socket?, ProbeResult> {
        return try {
            val socket = withTimeoutOrNull(timeoutMs) {
                aSocket(selectorManager).tcp().connect(InetSocketAddress(host, port))
            }
            if (socket != null) socket to ProbeResult.CONNECTED else null to ProbeResult.UNREACHABLE
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.net.ConnectException) {
            null to (if (e.message?.contains("refused", ignoreCase = true) != false) ProbeResult.REFUSED else ProbeResult.UNREACHABLE)
        } catch (_: Exception) {
            null to ProbeResult.UNREACHABLE
        }
    }

    /** Asks [host]:[port] who it is, and lists it as long as it says it is pairing. */
    private suspend fun probeTargetPeer(host: String, port: Int, knownAddresses: MutableSet<Pair<String, Int>>): ProbeResult {
        var socket: Socket? = null
        try {
            val (opened, result) = openSocket(host, port, PROBE_CONNECT_TIMEOUT_MS)
            socket = opened ?: return result

            val out = socket.openWriteChannel(autoFlush = true)
            val inp = socket.openReadChannel()

            val handshakeEvent: NetPacket = NetPacket.Handshake(
                ConnectionManager.PROTOCOL_MAGIC,
                ConnectionManager.PROTOCOL_VERSION,
                effectiveDeviceId,
                Build.MODEL.trim(),
                isProbe = true
            )
            val bytes = protobuf.encodeToByteArray<NetPacket>(handshakeEvent)
            out.writeInt(bytes.size)
            out.writeFully(bytes, 0, bytes.size)
            out.flush()

            val respBytes = withTimeout(3000) {
                try {
                    val len = inp.readInt()
                    if (len <= 0 || len > PRE_AUTH_MAX_FRAME_SIZE) return@withTimeout null
                    val buf = ByteArray(len)
                    inp.readFully(buf, 0, len)
                    buf
                } catch (_: Exception) { null }
            } ?: return ProbeResult.CONNECTED

            val respEvent = protobuf.decodeFromByteArray<NetPacket>(respBytes)
            if (respEvent is NetPacket.Handshake) {
                if (respEvent.deviceId != effectiveDeviceId && respEvent.magic == ConnectionManager.PROTOCOL_MAGIC) {
                    knownAddresses.add(host to port)
                    val peer = PairingPeer(host, port, respEvent.deviceId, respEvent.deviceName)
                    val isPairing = ConnectionManager.FEATURE_PAIRING_OPEN in respEvent.features
                    _discoveredPairingPeers.update { list ->
                        when {
                            !isPairing -> list.filterNot { it.peerId == peer.peerId }
                            // A late answer must not refill the list after the screen was closed.
                            !isPairingDiscoveryActive -> list
                            list.any { it.peerId == peer.peerId || (it.host == peer.host && it.port == peer.port) } -> list
                            else -> list + peer
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Not our app (or it went away mid-probe)
        } finally {
            try {
                withContext(NonCancellable + Dispatchers.IO) { socket?.close() }
            } catch (_: Exception) {}
        }
        return ProbeResult.CONNECTED
    }

    fun connectToDevice(targetDeviceId: String) {
        if (!app.securityManager.isDeviceAuthorized(targetDeviceId)) return
        if (connectedPeers.value.contains(targetDeviceId)) return
        autoSearchPaused = false
        if (searchJob?.isActive == true) {
            // The running search takes this request over. It may have left the device out so far.
            searchByUser = true
            _search.update { it?.copy(targets = it.targets + targetDeviceId) }
            return
        }

        launchSearch(setOf(targetDeviceId), app.settingsManager.automationMaxSearchSeconds, byUser = true) {
            searchForPeer(targetDeviceId)
        }
    }

    fun startDiscoveryOnce(maxSeconds: Int = app.settingsManager.automationMaxSearchSeconds) {
        if (app.securityManager.getAuthorizedDevices().isEmpty() || areAllDevicesConnected() || isPeerConnected()) return
        autoSearchPaused = false
        if (searchJob?.isActive == true) return
        launchSearch(missingDevices(), maxSeconds) {
            searchForPeers(maxSeconds)
        }
    }

    private fun startDiscoveryLoop() {
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            retryDelaySeconds = MIN_RETRY_DELAY_SECONDS
            while (scope.isActive && !stopped) {
                // Only one connection is held at a time, so there is nothing to search for while
                // a device is connected (searching then only flipped the status to "Scanning").
                if (!autoSearchPaused && app.securityManager.getAuthorizedDevices().isNotEmpty() &&
                    !areAllDevicesConnected() && !isPeerConnected() &&
                    app.syncController.isAutomaticSearchAllowed()) {
                    val startedAt = System.currentTimeMillis()
                    val running = searchJob?.takeIf { it.isActive } ?: run {
                        val maxSeconds = app.settingsManager.automationMaxSearchSeconds
                        launchSearch(missingDevices(), maxSeconds) {
                            searchForPeers(maxSeconds)
                        }
                    }
                    running.join()
                    if (app.settingsManager.isSearchConstant) {
                        retryDelaySeconds = MIN_RETRY_DELAY_SECONDS
                        // Straight on to the next search. Not if this one ended right away (e.g.
                        // during pairing), or the loop would spin.
                        if (System.currentTimeMillis() - startedAt >= MIN_RETRY_DELAY_SECONDS * 1000) continue
                    }
                    val wait = retryDelaySeconds
                    retryDelaySeconds = (wait * 2).coerceAtMost(MAX_RETRY_DELAY_SECONDS)
                    waitForRetry(wait)
                } else {
                    retryDelaySeconds = MIN_RETRY_DELAY_SECONDS
                    waitForRetry(MIN_RETRY_DELAY_SECONDS)
                }
            }
        }
    }

    /** Signals the retry loop to search right away (a connection dropped, the network changed). */
    private val retryNow = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    /** Waits [seconds], or less if [requestRetrySoon] is called meanwhile. */
    private suspend fun waitForRetry(seconds: Long) {
        withTimeoutOrNull(seconds.seconds) { retryNow.receive() }
    }

    /** Ends the running pause between two searches; a search the user cancelled stays cancelled. */
    fun skipRetryPause() {
        retryNow.trySend(Unit)
    }

    /** Resets the backoff and wakes the retry loop, so a missing device is searched for now. */
    private fun requestRetrySoon() {
        retryDelaySeconds = MIN_RETRY_DELAY_SECONDS
        autoSearchPaused = false
        retryNow.trySend(Unit)
    }

    private fun isPeerConnected(): Boolean = connectedPeers.value.isNotEmpty()

    /**
     * Probes candidate addresses round after round until [isDone], so a peer whose server or
     * address only shows up a little later in the search is still found.
     */
    private fun launchProbeLoop(targetDeviceId: String?, isDone: () -> Boolean): Job = scope.launch(Dispatchers.IO) {
        probeRepeatedly(isDone) { host, port ->
            tryConnectDirectly(host, port, targetDeviceId)
        }
    }

    /** Counts network changes, so running probe loops start over. */
    private val networkGeneration = MutableStateFlow(0)

    /**
     * Probe rounds until [isDone]. A network change abandons the running round (or pause) and
     * starts over: its candidates were listed for the old networks. Only ends by cancellation.
     */
    private suspend fun probeRepeatedly(isDone: () -> Boolean, attempt: suspend (String, Int) -> ProbeResult) {
        networkGeneration.collectLatest {
            while (!stopped && !isDone()) {
                probeRound(shouldStop = isDone, attempt = attempt)
                delay(PROBE_ROUND_INTERVAL)
            }
        }
    }

    /** Called by the network monitor: re-advertise on new interfaces and look for missing devices. */
    fun onNetworkChanged() {
        if (stopped) return
        app.nsdManagerHelper.refreshForNetworkChange()
        networkGeneration.update { it + 1 }
        if (!isPeerConnected()) requestRetrySoon()
    }

    override fun onPeerLost(peerId: String, wasVerified: Boolean, intentional: Boolean) {
        if (stopped || intentional || !wasVerified) return
        if (peerId in app.connectionManager.userClosedPeers) return
        Log.d("P2pSyncEngine", "Connection to $peerId lost, searching again right away")
        requestRetrySoon()
    }

    private suspend fun searchForPeer(targetDeviceId: String) {
        if (connectedPeers.value.contains(targetDeviceId) ||
            connectionStatus.value is ConnectionStatus.Handshaking ||
            connectionStatus.value is ConnectionStatus.PairingRequested) {
            return
        }

        showScanning()
        app.syncController.acquireMulticastLock()

        // 1. Repeated parallel TCP probes of the gateway and the rest of the subnet
        val probeJob = launchProbeLoop(targetDeviceId) {
            connectedPeers.value.contains(targetDeviceId) || currentPeerId == targetDeviceId
        }

        var discoveryHandle: NsdManagerHelper.DiscoveryHandle? = null
        try {
            // 2. Native NSD & JmDNS discovery filtered by targetDeviceId
            discoveryHandle = app.nsdManagerHelper.discoverServices(
                onServiceResolved = { host: String, port: Int, peerId: String, peerName: String ->
                    if (peerId != targetDeviceId) return@discoverServices
                    if (connectedPeers.value.contains(peerId) || currentPeerId == peerId ||
                        connectionStatus.value is ConnectionStatus.Handshaking ||
                        connectionStatus.value is ConnectionStatus.Connected) {
                        return@discoverServices
                    }

                    Log.d("P2pSyncEngine", "Discovered target peer $peerName at $host:$port. Connecting...")
                    connectToResolved(host, port, peerName)
                },
                onError = { e: Int ->
                    Log.e("P2pSyncEngine", "NSD Discovery error: $e")
                }
            )

            val startTime = System.currentTimeMillis()
            val maxDurationMs = app.settingsManager.automationMaxSearchSeconds * 1000L

            while (scope.isActive && !stopped && (System.currentTimeMillis() - startTime < maxDurationMs)) {
                if (connectedPeers.value.contains(targetDeviceId) || currentPeerId == targetDeviceId) {
                    Log.d("P2pSyncEngine", "Target peer $targetDeviceId connected!")
                    break
                }
                delay(300.milliseconds)
            }
        } finally {
            probeJob.cancel()
            app.nsdManagerHelper.stopDiscovery(discoveryHandle)
            if (connectionStatus.value is ConnectionStatus.Scanning) {
                onDisconnected()
            }
        }
    }

    private suspend fun searchForPeers(maxSeconds: Int) {
        if (isPairingDiscoveryActive || app.securityManager.getAuthorizedDevices().isEmpty() || areAllDevicesConnected() || connectionStatus.value is ConnectionStatus.Handshaking || connectionStatus.value is ConnectionStatus.PairingRequested) {
            Log.d("P2pSyncEngine", "Skipping search: pairing active, no devices authorized, all connected, or pairing/handshake in progress.")
            return
        }

        showScanning()
        app.syncController.acquireMulticastLock()
        val now = System.currentTimeMillis()
        failedConnections.entries.removeIf { now - it.value > RETRY_COOLDOWN_MS * 2 }

        // Repeated parallel TCP probes for all authorized devices
        val probeJob = launchProbeLoop(null) { areAllDevicesConnected() || isPeerConnected() }

        var discoveryHandle: NsdManagerHelper.DiscoveryHandle? = null
        try {
            discoveryHandle = app.nsdManagerHelper.discoverServices(
                onServiceResolved = { host: String, port: Int, peerId: String, peerName: String ->
                    if (!app.securityManager.isDeviceAuthorized(peerId) || areAllDevicesConnected())
                        return@discoverServices
                    if (peerId in app.connectionManager.userClosedPeers || app.connectionManager.isLeftOutByHotspot(peerId))
                        return@discoverServices
                    if (connectedPeers.value.contains(peerId) || currentPeerId == peerId)
                        return@discoverServices
                    if (connectionStatus.value is ConnectionStatus.Handshaking || connectionStatus.value is ConnectionStatus.Connected)
                        return@discoverServices
                    val localAddrs = app.nsdManagerHelper.getLocalInetAddresses().map { it.hostAddress }
                    if (host in localAddrs || host == "127.0.0.1" || host == "0.0.0.0")
                        return@discoverServices

                    val key = "$host:$port"
                    val lastFail = failedConnections[key] ?: 0L
                    if (System.currentTimeMillis() - lastFail < RETRY_COOLDOWN_MS)
                        return@discoverServices

                    Log.d("P2pSyncEngine", "Discovered peer $peerName at $host:$port. Connecting...")
                    connectToResolved(host, port, peerName)
                },
                onError = { e: Int ->
                    Log.e("P2pSyncEngine", "NSD Discovery error: $e")
                }
            )

            val startTime = System.currentTimeMillis()
            val maxDurationMs = maxSeconds * 1000L

            while (scope.isActive && !stopped && (System.currentTimeMillis() - startTime < maxDurationMs)) {
                if (app.securityManager.getAuthorizedDevices().isEmpty() || areAllDevicesConnected()) {
                    Log.d("P2pSyncEngine", "Stopping search early (all connected or devices removed).")
                    break
                }
                delay(300.milliseconds)
            }
        } finally {
            probeJob.cancel()
            app.nsdManagerHelper.stopDiscovery(discoveryHandle)
            if (connectionStatus.value is ConnectionStatus.Scanning) {
                onDisconnected()
            }
        }
    }

    private fun areAllDevicesConnected(): Boolean {
        val authorized = app.securityManager.getAuthorizedDevices()
        if (authorized.isEmpty()) return false
        val connected = connectedPeers.value
        val closedByUser = app.connectionManager.userClosedPeers
        return authorized.all {
            connected.contains(it.id) || it.id in closedByUser || app.connectionManager.isLeftOutByHotspot(it.id)
        }
    }

    /** Connects to [host]:[port] and, on success, hands the socket off to its own connection coroutine. */
    private suspend fun tryConnectDirectly(host: String, port: Int, targetDeviceId: String? = null): ProbeResult {
        if (targetDeviceId != null && (connectedPeers.value.contains(targetDeviceId) || currentPeerId == targetDeviceId)) return ProbeResult.SKIPPED
        if (targetDeviceId == null && (app.securityManager.getAuthorizedDevices().isEmpty() || areAllDevicesConnected() || connectedPeers.value.isNotEmpty() || currentPeerId != null || connectionStatus.value is ConnectionStatus.Connected || connectionStatus.value is ConnectionStatus.Handshaking)) return ProbeResult.SKIPPED

        return withContext(Dispatchers.IO) {
            val (socket, result) = openSocket(host, port, PROBE_CONNECT_TIMEOUT_MS)
            if (socket == null) return@withContext result
            Log.d("P2pSyncEngine", "Direct probe connected to $host:$port")
            failedConnections.remove("$host:$port")
            // Run the long-lived read loop on the engine scope so cancelling the probe jobs
            // when the search ends doesn't tear down the live connection.
            scope.launch(Dispatchers.IO) {
                handleConnection(socket, isIncoming = false, targetDeviceId = targetDeviceId)
            }
            ProbeResult.CONNECTED
        }
    }

    /** Off-link addresses waiting for their turn in [connectToResolved]. */
    private val pendingOffLink: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Connects to an address mDNS resolved. A phone that runs a hotspot and is on a Wi-Fi network
     * too may announce its Wi-Fi address (or an IPv6 address that came with that Wi-Fi) to its
     * hotspot clients. That works, but the connection dies once the phone leaves the Wi-Fi although
     * the hotspot is still on. So addresses outside our own subnets only get a chance if the
     * direct probes, which start with the gateway, didn't connect in the meantime.
     */
    private fun connectToResolved(host: String, port: Int, peerName: String) {
        if (app.nsdManagerHelper.isOnLink(host)) {
            connectTo(host, port, peerName)
            return
        }
        if (!pendingOffLink.add("$host:$port")) return
        Log.d("P2pSyncEngine", "$host is outside our subnets, trying the direct probes first")
        scope.launch {
            try {
                delay(OFF_LINK_CONNECT_DELAY)
                // Only while the search that found it still runs.
                if (!stopped && searchJob?.isActive == true) connectTo(host, port, peerName)
            } finally {
                pendingOffLink.remove("$host:$port")
            }
        }
    }

    fun connectTo(host: String, port: Int, peerName: String? = null, onConnected: (() -> Unit)? = null) {
        val currentStatus = connectionStatus.value
        if (connectedPeers.value.isNotEmpty() || currentStatus is ConnectionStatus.Connected || (currentStatus is ConnectionStatus.Handshaking && currentStatus.isAuthorized)) {
            Log.d("P2pSyncEngine", "Skipping connectTo $host:$port - already connected or authorized handshake in progress.")
            return
        }
        scope.launch {
            var socket: Socket? = null
            try {
                val newSocket = withContext(Dispatchers.IO) {
                    withTimeout(RESOLVED_CONNECT_TIMEOUT_MS) {
                        aSocket(selectorManager).tcp().connect(InetSocketAddress(host, port))
                    }
                }
                socket = newSocket
                Log.d("P2pSyncEngine", "Connected to $host:$port")
                failedConnections.remove("$host:$port")
                handleConnection(newSocket, peerName = peerName, isIncoming = false, onConnected = onConnected)
            } catch (e: Exception) {
                try { socket?.close() } catch (_: Exception) {}
                failedConnections["$host:$port"] = System.currentTimeMillis()
            }
        }
    }

    override fun onDisconnected() {
        val ss = serverSocket
        // stop() can close the socket between the isClosed check and reading its address.
        val port = if (ss != null && !ss.isClosed) {
            try { (ss.localAddress as? InetSocketAddress)?.port ?: DEFAULT_PORT } catch (_: Exception) { null }
        } else null
        updateStatus(if (port != null) ConnectionStatus.ServerListening(port) else ConnectionStatus.Idle)
    }
}
