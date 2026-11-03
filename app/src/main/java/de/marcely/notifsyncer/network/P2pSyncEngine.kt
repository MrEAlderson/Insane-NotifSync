package de.marcely.notifsyncer.network

import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class P2pSyncEngine(app: MessengerApp, testDeviceId: String? = null) : SyncEngine(app, testDeviceId) {
    @Volatile private var serverSocket: ServerSocket? = null
    private var discoveryJob: Job? = null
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
                val ss = try {
                    bindServerSocket()
                } catch (e: Exception) {
                    Log.w("P2pSyncEngine", "Port $DEFAULT_PORT in use, retrying binding...", e)
                    delay(500)
                    bindServerSocket()
                }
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
                        launch { handleConnection(socket, isInitiator = false) }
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
        try {
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(DEFAULT_PORT))
        } catch (e: Exception) {
            try { ss.close() } catch (_: Exception) {}
            throw e
        }
        return ss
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
    }

    fun stopPairingDiscovery() {
        app.nsdManagerHelper.stopDiscovery()
        _discoveredPairingPeers.value = emptyList()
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
        if (app.securityManager.getAuthorizedDevices().isEmpty() || areAllDevicesConnected()) {
            Log.d("P2pSyncEngine", "Skipping search: no devices authorized or all connected.")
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
                if (app.securityManager.getAuthorizedDevices().isEmpty() || areAllDevicesConnected()) return@discoverServices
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
            handleConnection(socket, isInitiator = true)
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
                handleConnection(newSocket, peerName, isInitiator = true)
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
