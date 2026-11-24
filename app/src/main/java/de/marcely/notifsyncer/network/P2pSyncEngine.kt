package de.marcely.notifsyncer.network

import android.os.Build
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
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
import kotlinx.coroutines.flow.update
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

    /** A running search: whom it looks for, and since when / for how long at most. */
    data class SearchState(val targets: Set<String>, val startedAt: Long, val maxSeconds: Int)

    /** The user cancelled the automatic search: the retry loop waits for a new trigger. */
    @Volatile private var autoSearchPaused = false

    /** Starts [block] as the current search (at most [maxSeconds] long), tracked in [search]. */
    private fun launchSearch(targets: Set<String>, maxSeconds: Int, block: suspend () -> Unit): Job {
        val job = scope.launch(start = CoroutineStart.LAZY) { block() }
        searchJob = job
        _search.value = SearchState(targets, System.currentTimeMillis(), maxSeconds)
        // Only if no newer search replaced it in the meantime.
        job.invokeOnCompletion { if (searchJob === job) _search.value = null }
        job.start()
        return job
    }

    /** Devices a search for all of them would look for: authorized, not connected, not closed by the user. */
    private fun missingDevices(): Set<String> {
        val connected = connectedPeers.value
        val closedByUser = app.connectionManager.userClosedPeers
        return app.securityManager.getAuthorizedDevices().map { it.id }
            .filterTo(HashSet()) { it !in connected && it !in closedByUser }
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
    }

    private val inboundConnections = java.util.concurrent.atomic.AtomicInteger(0)

    override fun start() {
        scope.launch(Dispatchers.IO) {
            try {
                isIntentionalDisconnect = false
                stopped = false
                val ss = bindServerSocket()
                serverSocket = ss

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
                    updateStatus(ConnectionStatus.Error(e.message ?: "Unknown error"))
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
            } catch (_: Exception) {
                // Try next port if occupied
            }
        }
        return aSocket(selectorManager).tcp().bind(InetSocketAddress("0.0.0.0", 0))
    }

    override fun stop() {
        stopped = true
        isIntentionalDisconnect = true
        discoveryJob?.cancel()
        pairingProbeJob?.cancel()
        searchJob?.cancel()
        app.nsdManagerHelper.release()
        // Close synchronously: callers (ConnectionManager.stop) cancel the scope right after this
        // returns, which would otherwise prevent the sockets from ever being closed.
        try { disconnect() } catch (e: Exception) { Log.e("P2pSyncEngine", "Stop error", e) }
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        closeActiveSocketNow()
        try { selectorManager.close() } catch (_: Exception) {}
    }

    fun startPairingDiscovery() {
        isPairingDiscoveryActive = true
        app.syncController.acquireMulticastLock()
        val port = (serverSocket?.localAddress as? InetSocketAddress)?.port ?: DEFAULT_PORT
        app.nsdManagerHelper.registerService(port)

        _discoveredPairingPeers.value = emptyList()

        // 1. Native / mDNS NSD discovery
        app.nsdManagerHelper.stopDiscovery(pairingDiscoveryHandle)
        pairingDiscoveryHandle = app.nsdManagerHelper.discoverServices(
            onServiceResolved = { host: String, portRes: Int, peerId: String, peerName: String ->
                if (peerId == effectiveDeviceId) return@discoverServices
                val peer = PairingPeer(host, portRes, peerId, peerName)
                Log.d("P2pSyncEngine", "Pairing peer via NSD: $peer")
                _discoveredPairingPeers.update { list ->
                    if (list.any { it.peerId == peerId || (it.host == host && it.port == portRes) }) list else list + peer
                }
            },
            onError = { e: Int ->
                Log.e("P2pSyncEngine", "Pairing NSD Discovery error: $e")
            }
        )

        // 2. Fast parallel candidate IP probing for headunits / Wi-Fi hotspots / emulators
        pairingProbeJob?.cancel()
        pairingProbeJob = scope.launch(Dispatchers.IO) {
            while (isPairingDiscoveryActive && isActive) {
                val candidates = app.nsdManagerHelper.getProbingCandidateIps()
                coroutineScope {
                    for (host in candidates) {
                        launch {
                            for (p in 0..4) {
                                if (!isPairingDiscoveryActive) break
                                probeTargetPeer(host, DEFAULT_PORT + p)
                            }
                        }
                    }
                }
                delay(3.seconds)
            }
        }
    }

    fun stopPairingDiscovery() {
        isPairingDiscoveryActive = false
        pairingProbeJob?.cancel()
        pairingProbeJob = null
        app.nsdManagerHelper.stopDiscovery(pairingDiscoveryHandle)
        pairingDiscoveryHandle = null
        app.syncController.releaseMulticastLock()
        _discoveredPairingPeers.value = emptyList()
    }

    private suspend fun probeTargetPeer(host: String, port: Int) {
        var socket: Socket? = null
        try {
            socket = withTimeout(1000) {
                aSocket(selectorManager).tcp().connect(InetSocketAddress(host, port))
            }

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

            val respBytes = withTimeout(1200) {
                try {
                    val len = inp.readInt()
                    if (len <= 0 || len > PRE_AUTH_MAX_FRAME_SIZE) return@withTimeout null
                    val buf = ByteArray(len)
                    inp.readFully(buf, 0, len)
                    buf
                } catch (_: Exception) { null }
            } ?: return

            val respEvent = protobuf.decodeFromByteArray<NetPacket>(respBytes)
            if (respEvent is NetPacket.Handshake) {
                if (respEvent.deviceId != effectiveDeviceId && respEvent.magic == ConnectionManager.PROTOCOL_MAGIC) {
                    val peer = PairingPeer(host, port, respEvent.deviceId, respEvent.deviceName)
                    Log.d("P2pSyncEngine", "Pairing peer via probe: $peer")
                    _discoveredPairingPeers.update { list ->
                        if (list.any { it.peerId == peer.peerId || (it.host == peer.host && it.port == peer.port) }) list else list + peer
                    }
                }
            }
        } catch (_: Exception) {
            // Expected for non-responsive IPs/ports
        } finally {
            try {
                withContext(Dispatchers.IO) { socket?.close() }
            } catch (_: Exception) {}
        }
    }

    fun connectToDevice(targetDeviceId: String) {
        if (!app.securityManager.isDeviceAuthorized(targetDeviceId)) return
        if (connectedPeers.value.contains(targetDeviceId)) return
        autoSearchPaused = false
        if (searchJob?.isActive == true) return

        launchSearch(setOf(targetDeviceId), app.settingsManager.automationMaxSearchSeconds) {
            searchForPeer(targetDeviceId)
        }
    }

    fun startDiscoveryOnce(maxSeconds: Int = app.settingsManager.automationMaxSearchSeconds) {
        if (app.securityManager.getAuthorizedDevices().isEmpty() || areAllDevicesConnected()) return
        autoSearchPaused = false
        if (searchJob?.isActive == true) return
        launchSearch(missingDevices(), maxSeconds) {
            searchForPeers(maxSeconds)
        }
    }

    private fun startDiscoveryLoop() {
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            var retryDelaySeconds = 15L
            while (scope.isActive && !stopped) {
                if (!autoSearchPaused && app.securityManager.getAuthorizedDevices().isNotEmpty() && !areAllDevicesConnected()) {
                    if (searchJob?.isActive != true) {
                        val maxSeconds = app.settingsManager.automationMaxSearchSeconds
                        launchSearch(missingDevices(), maxSeconds) {
                            searchForPeers(maxSeconds)
                        }.join()
                    }
                    retryDelaySeconds = (retryDelaySeconds * 2).coerceAtMost(300L)
                } else {
                    retryDelaySeconds = 15L
                }
                delay(retryDelaySeconds.seconds)
            }
        }
    }

    private suspend fun searchForPeer(targetDeviceId: String) {
        if (connectedPeers.value.contains(targetDeviceId) ||
            connectionStatus.value is ConnectionStatus.Handshaking ||
            connectionStatus.value is ConnectionStatus.PairingRequested) {
            return
        }

        updateStatus(ConnectionStatus.Scanning)
        app.syncController.acquireMulticastLock()

        // 1. Fast parallel TCP probe of candidate gateway & hotspot IPs
        val candidateIps = app.nsdManagerHelper.getProbingCandidateIps()
        val probeJobs = candidateIps.map { host ->
            scope.launch(Dispatchers.IO) {
                for (p in 0..4) {
                    if (connectedPeers.value.contains(targetDeviceId) || currentPeerId == targetDeviceId) break
                    if (tryConnectDirectly(host, DEFAULT_PORT + p, targetDeviceId = targetDeviceId, timeoutMs = 800)) break
                }
            }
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
                    connectTo(host, port, peerName)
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
            probeJobs.forEach { it.cancel() }
            app.nsdManagerHelper.stopDiscovery(discoveryHandle)
            app.syncController.releaseMulticastLock()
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

        updateStatus(ConnectionStatus.Scanning)
        app.syncController.acquireMulticastLock()
        val now = System.currentTimeMillis()
        failedConnections.entries.removeIf { now - it.value > RETRY_COOLDOWN_MS * 2 }

        // Fast parallel candidate IP probe for all authorized devices
        val candidateIps = app.nsdManagerHelper.getProbingCandidateIps()
        val probeJobs = candidateIps.map { host ->
            scope.launch(Dispatchers.IO) {
                for (p in 0..4) {
                    if (areAllDevicesConnected()) break
                    if (tryConnectDirectly(host, DEFAULT_PORT + p, timeoutMs = 800)) break
                }
            }
        }

        var discoveryHandle: NsdManagerHelper.DiscoveryHandle? = null
        try {
            discoveryHandle = app.nsdManagerHelper.discoverServices(
                onServiceResolved = { host: String, port: Int, peerId: String, peerName: String ->
                    if (!app.securityManager.isDeviceAuthorized(peerId) || areAllDevicesConnected())
                        return@discoverServices
                    if (peerId in app.connectionManager.userClosedPeers)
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
                    connectTo(host, port, peerName)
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
            probeJobs.forEach { it.cancel() }
            app.nsdManagerHelper.stopDiscovery(discoveryHandle)
            app.syncController.releaseMulticastLock()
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
        return authorized.all { connected.contains(it.id) || it.id in closedByUser }
    }

    /** Returns true if a socket was established and handed off to its own connection coroutine. */
    private suspend fun tryConnectDirectly(host: String, port: Int, targetDeviceId: String? = null, timeoutMs: Int = 1200): Boolean {
        if (targetDeviceId != null && (connectedPeers.value.contains(targetDeviceId) || currentPeerId == targetDeviceId)) return false
        if (targetDeviceId == null && (app.securityManager.getAuthorizedDevices().isEmpty() || areAllDevicesConnected() || connectedPeers.value.isNotEmpty() || currentPeerId != null || connectionStatus.value is ConnectionStatus.Connected || connectionStatus.value is ConnectionStatus.Handshaking)) return false

        return withContext(Dispatchers.IO) {
            val socket = try {
                withTimeout(timeoutMs.toLong()) {
                    aSocket(selectorManager).tcp().connect(InetSocketAddress(host, port))
                }
            } catch (_: Exception) {
                return@withContext false
            }
            Log.d("P2pSyncEngine", "Direct probe connected to $host:$port")
            failedConnections.remove("$host:$port")
            // Run the long-lived read loop on the engine scope so cancelling the probe jobs
            // when the search ends doesn't tear down the live connection.
            scope.launch(Dispatchers.IO) {
                handleConnection(socket, isIncoming = false, targetDeviceId = targetDeviceId)
            }
            true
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
                    aSocket(selectorManager).tcp().connect(InetSocketAddress(host, port))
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
