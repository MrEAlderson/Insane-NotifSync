package de.marcely.notifsyncer.network

import android.os.Build
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalSerializationApi::class)
class P2pSyncEngine(app: MessengerApp, testDeviceId: String? = null) : SyncEngine(app, testDeviceId) {
    @Volatile private var serverSocket: ServerSocket? = null
    private var discoveryJob: Job? = null
    private var pairingProbeJob: Job? = null
    private val failedConnections = ConcurrentHashMap<String, Long>()

    data class PairingPeer(val host: String, val port: Int, val peerId: String, val peerName: String)

    private val _discoveredPairingPeers = MutableStateFlow<List<PairingPeer>>(emptyList())
    val discoveredPairingPeers = _discoveredPairingPeers.asStateFlow()

    companion object {
        const val DEFAULT_PORT = 43213
        private const val RETRY_COOLDOWN_MS = 3000L
    }

    override fun start() {
        scope.launch(Dispatchers.IO) {
            try {
                isIntentionalDisconnect = false
                val ss = bindServerSocket()
                serverSocket = ss

                val port = ss.localPort
                updateStatus(ConnectionStatus.ServerListening(port))
                withContext(Dispatchers.Main) {
                    app.nsdManagerHelper.registerService(port)
                    app.syncController.onServerPortReady(port)
                }
                Log.d("P2pSyncEngine", "P2P listening on port $port")

                launch(Dispatchers.IO) {
                    while (scope.isActive && !isIntentionalDisconnect) {
                        val socket = try {
                            ss.accept()
                        } catch (e: Exception) {
                            if (scope.isActive && !isIntentionalDisconnect) {
                                delay(1000)
                                continue
                            } else break
                        }
                        Log.d("P2pSyncEngine", "Accepted connection from ${socket.inetAddress?.hostAddress}")
                        launch { handleConnection(socket, isIncoming = true) }
                    }
                }

                startDiscoveryLoop()

            } catch (e: Exception) {
                if (!isIntentionalDisconnect) {
                    Log.e("P2pSyncEngine", "P2P engine error", e)
                    updateStatus(ConnectionStatus.Error(e.message ?: "Unknown error"))
                }
            }
        }
    }

    private fun bindServerSocket(): ServerSocket {
        val ss = ServerSocket()
        ss.reuseAddress = true
        for (portOffset in 0..10) {
            val targetPort = DEFAULT_PORT + portOffset
            try {
                ss.bind(InetSocketAddress(targetPort))
                Log.d("P2pSyncEngine", "Successfully bound ServerSocket to port $targetPort")
                return ss
            } catch (_: Exception) {
                // Try next port if occupied
            }
        }
        val fallback = ServerSocket()
        fallback.reuseAddress = true
        fallback.bind(InetSocketAddress(0))
        return fallback
    }

    override fun stop() {
        isIntentionalDisconnect = true
        discoveryJob?.cancel()
        app.nsdManagerHelper.release()
        scope.launch(Dispatchers.IO) {
            try {
                serverSocket?.close()
                serverSocket = null
                disconnect()
            } catch (e: Exception) {
                Log.e("P2pSyncEngine", "Stop error", e)
            }
        }
    }

    private fun isEmulator(): Boolean {
        return android.os.Build.FINGERPRINT.startsWith("generic") ||
               android.os.Build.FINGERPRINT.startsWith("unknown") ||
               android.os.Build.MODEL.contains("google_sdk") ||
               android.os.Build.MODEL.contains("Emulator") ||
               android.os.Build.MODEL.contains("Android SDK built for x86") ||
               android.os.Build.MANUFACTURER.contains("Genymotion") ||
               (android.os.Build.BRAND.startsWith("generic") && android.os.Build.DEVICE.startsWith("generic")) ||
               "google_sdk" == android.os.Build.PRODUCT
    }

    fun startPairingDiscovery() {
        val port = serverSocket?.localPort ?: DEFAULT_PORT
        app.nsdManagerHelper.registerService(port)

        _discoveredPairingPeers.value = emptyList()
        app.nsdManagerHelper.discoverServices(
            onServiceResolved = { host: String, portRes: Int, peerId: String, peerName: String ->
                if (peerId == effectiveDeviceId) return@discoverServices
                val peer = PairingPeer(host, portRes, peerId, peerName)
                _discoveredPairingPeers.update { list ->
                    if (list.any { it.peerId == peerId || (it.host == host && it.port == portRes) }) list else list + peer
                }
            },
            onError = { e: Int ->
                Log.e("P2pSyncEngine", "Pairing NSD Discovery error: $e")
            }
        )

        pairingProbeJob?.cancel()
        pairingProbeJob = scope.launch(Dispatchers.IO) {
            probeForPairingPeers()
        }
    }

    fun stopPairingDiscovery() {
        pairingProbeJob?.cancel()
        pairingProbeJob = null
        app.nsdManagerHelper.stopDiscovery()
        _discoveredPairingPeers.value = emptyList()
    }

    private suspend fun probeForPairingPeers() {
        val ports = (0..9).map { DEFAULT_PORT + it }
        val semaphore = kotlinx.coroutines.sync.Semaphore(30)

        while (currentCoroutineContext().isActive) {
            val candidateIps = getCandidateIps()
            val targets = mutableListOf<Pair<String, Int>>()

            for (ip in candidateIps) {
                for (p in ports) {
                    targets.add(Pair(ip, p))
                }
            }

            coroutineScope {
                for ((host, p) in targets) {
                    if (!isActive) break
                    launch {
                        semaphore.withPermit {
                            if (!isActive) return@withPermit
                            probeTargetPeer(host, p)
                        }
                    }
                }
            }

            delay(2000.milliseconds)
        }
    }

    private fun getCandidateIps(): List<String> {
        val ips = mutableSetOf<String>()
        ips.add("127.0.0.1")

        if (isEmulator()) {
            ips.add("10.0.2.2")
            for (i in 2..20) {
                ips.add("10.0.2.$i")
                ips.add("192.168.232.$i")
            }
        }

        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    val host = addr.hostAddress ?: continue
                    val percentIdx = host.indexOf('%')
                    val ip = if (percentIdx != -1) host.substring(0, percentIdx) else host
                    if (ip.startsWith("127.") || ip.contains(":")) continue

                    ips.add(ip)

                    val parts = ip.split(".")
                    if (parts.size == 4) {
                        val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
                        if (prefix == "10.0.2") {
                            for (i in 2..20) ips.add("$prefix.$i")
                        } else {
                            for (i in 1..254) ips.add("$prefix.$i")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("P2pSyncEngine", "Error getting candidate IPs", e)
        }

        return ips.toList()
    }

    private suspend fun probeTargetPeer(host: String, port: Int) {
        var socket: Socket? = null
        try {
            val newSocket = Socket()
            socket = newSocket
            withContext(Dispatchers.IO) {
                newSocket.connect(InetSocketAddress(host, port), 1500)
                newSocket.soTimeout = 2000
            }

            val out = java.io.DataOutputStream(java.io.BufferedOutputStream(withContext(Dispatchers.IO) { newSocket.getOutputStream() }))
            val inp = java.io.DataInputStream(java.io.BufferedInputStream(withContext(Dispatchers.IO) { newSocket.getInputStream() }))

            val handshakeEvent: NetPacket = NetPacket.Handshake(
                ConnectionManager.PROTOCOL_MAGIC,
                ConnectionManager.PROTOCOL_VERSION,
                effectiveDeviceId,
                Build.MODEL
            )
            val bytes = protobuf.encodeToByteArray<NetPacket>(handshakeEvent)
            withContext(Dispatchers.IO) {
                out.writeInt(bytes.size)
                out.write(bytes)
                out.flush()
            }

            val respBytes = withContext(Dispatchers.IO) {
                try {
                    val len = inp.readInt()
                    if (len <= 0 || len > 10 * 1024 * 1024) return@withContext null
                    val buf = ByteArray(len)
                    inp.readFully(buf)
                    buf
                } catch (_: Exception) { null }
            } ?: return

            val respEvent = protobuf.decodeFromByteArray<NetPacket>(respBytes)
            if (respEvent is NetPacket.Handshake) {
                if (respEvent.deviceId != effectiveDeviceId && respEvent.magic == ConnectionManager.PROTOCOL_MAGIC) {
                    val peer = PairingPeer(host, port, respEvent.deviceId, respEvent.deviceName)
                    _discoveredPairingPeers.update { list ->
                        if (list.any { it.peerId == peer.peerId || (it.host == peer.host && it.port == peer.port) }) list else list + peer
                    }
                }
            }
        } catch (_: Exception) {
            // Expected for unused ports or unassigned IPs
        } finally {
            try {
                withContext(Dispatchers.IO) { socket?.close() }
            } catch (_: Exception) {}
        }
    }

    fun startDiscoveryOnce(maxSeconds: Int = app.settingsManager.automationMaxSearchSeconds) {
        if (app.securityManager.getAuthorizedDevices().isEmpty()) {
            return
        }
        scope.launch {
            searchForPeers(maxSeconds)
        }
    }

    private fun startDiscoveryLoop() {
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            while (scope.isActive && !isIntentionalDisconnect) {
                if (app.securityManager.getAuthorizedDevices().isNotEmpty()) {
                    searchForPeers(app.settingsManager.automationMaxSearchSeconds)
                }
                delay(15.seconds)
            }
        }
    }

    private suspend fun searchForPeers(maxSeconds: Int) {
        if (app.securityManager.getAuthorizedDevices().isEmpty() || areAllDevicesConnected() || connectionStatus.value is ConnectionStatus.Handshaking || connectionStatus.value is ConnectionStatus.PairingRequested) {
            Log.d("P2pSyncEngine", "Skipping search: no devices authorized, all connected, or pairing/handshake in progress.")
            return
        }

        updateStatus(ConnectionStatus.Scanning)
        failedConnections.clear()

        // Emulator probe
        for (port in listOf(DEFAULT_PORT, DEFAULT_PORT + 1, DEFAULT_PORT + 2)) {
            if (areAllDevicesConnected()) break
            tryConnectDirectly("10.0.2.2", port, timeoutMs = 800)
        }

        app.nsdManagerHelper.discoverServices(
            onServiceResolved = { host: String, port: Int, peerId: String, peerName: String ->
                if (!app.securityManager.isDeviceAuthorized(peerId) || areAllDevicesConnected()) return@discoverServices
                val key = "$host:$port"
                val lastFail = failedConnections[key] ?: 0L
                if (System.currentTimeMillis() - lastFail < RETRY_COOLDOWN_MS) return@discoverServices

                Log.d("P2pSyncEngine", "Discovered peer $peerName at $host:$port. Connecting...")
                connectTo(host, port, peerName)
            },
            onError = { e: Int ->
                Log.e("P2pSyncEngine", "NSD Discovery error: $e")
            }
        )

        val startTime = System.currentTimeMillis()
        val maxDurationMs = maxSeconds * 1000L

        while (scope.isActive && !isIntentionalDisconnect && (System.currentTimeMillis() - startTime < maxDurationMs)) {
            if (app.securityManager.getAuthorizedDevices().isEmpty() || areAllDevicesConnected()) {
                Log.d("P2pSyncEngine", "Stopping search early (all connected or devices removed).")
                break
            }
            delay(500.milliseconds)
        }

        app.nsdManagerHelper.stopDiscovery()
        if (connectionStatus.value is ConnectionStatus.Scanning) {
            updateStatus(ConnectionStatus.Idle)
        }
    }

    private fun areAllDevicesConnected(): Boolean {
        val authorized = app.securityManager.getAuthorizedDevices()
        if (authorized.isEmpty()) return false
        val connected = connectedPeers.value
        return authorized.all { connected.contains(it.id) }
    }

    private suspend fun tryConnectDirectly(host: String, port: Int, timeoutMs: Int = 1200) {
        if (app.securityManager.getAuthorizedDevices().isEmpty() || areAllDevicesConnected()) return
        withContext(Dispatchers.IO) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            } catch (_: Exception) {
                try { socket.close() } catch (_: Exception) {}
                return@withContext
            }
            Log.d("P2pSyncEngine", "Direct probe connected to $host:$port")
            failedConnections.remove("$host:$port")
            handleConnection(socket, isIncoming = false)
        }
    }

    fun connectTo(host: String, port: Int, peerName: String? = null) {
        scope.launch {
            var socket: Socket? = null
            try {
                val newSocket = Socket()
                socket = newSocket
                withContext(Dispatchers.IO) {
                    newSocket.connect(InetSocketAddress(host, port), 3000)
                }
                Log.d("P2pSyncEngine", "Connected to $host:$port")
                failedConnections.remove("$host:$port")
                handleConnection(newSocket, peerName = peerName, isIncoming = false)
            } catch (e: Exception) {
                try { socket?.close() } catch (_: Exception) {}
                failedConnections["$host:$port"] = System.currentTimeMillis()
            }
        }
    }

    override fun onDisconnected() {
        val ss = serverSocket
        if (ss != null && !ss.isClosed) {
            updateStatus(ConnectionStatus.ServerListening(ss.localPort))
        } else {
            updateStatus(ConnectionStatus.Idle)
        }
    }
}
