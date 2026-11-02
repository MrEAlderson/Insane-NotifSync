package de.marcely.notifsyncer.network

import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import kotlinx.coroutines.*
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

class ClientSyncEngine(app: MessengerApp) : SyncEngine(app) {
    private var discoveryJob: Job? = null
    private val failedConnections = ConcurrentHashMap<String, Long>()

    companion object {
        private const val EMULATOR_HOST = "10.0.2.2"
        private const val RETRY_COOLDOWN_MS = 3000L
    }

    override fun start() {
        isIntentionalDisconnect = false
        startDiscoveryLoop()
    }

    override fun stop() {
        isIntentionalDisconnect = true
        discoveryJob?.cancel()
        app.jmDnsHelper.stopDiscovery()
        disconnect()
    }

    private fun startDiscoveryLoop() {
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            Log.d("ClientSyncEngine", "Starting continuous discovery loop")

            while (isActive && !isIntentionalDisconnect) {
                if (connectionStatus.value is ConnectionStatus.Connected) {
                    delay(3000)
                    continue
                }

                if (connectionStatus.value !is ConnectionStatus.Connecting) {
                    updateStatus(ConnectionStatus.Scanning)
                }
                failedConnections.clear()

                // 1. Android Emulator: multicast doesn't cross the emulator's NAT, so probe the host (forwarded port) directly
                for (port in listOf(ServerSyncEngine.DEFAULT_PORT, ServerSyncEngine.DEFAULT_PORT + 1, ServerSyncEngine.DEFAULT_PORT + 2)) {
                    if (connectionStatus.value is ConnectionStatus.Connected) break
                    tryConnectDirectly(EMULATOR_HOST, port, timeoutMs = 800)
                }

                if (connectionStatus.value is ConnectionStatus.Connected) {
                    delay(3000)
                    continue
                }

                // 2. Start JmDNS Discovery
                app.jmDnsHelper.discoverServices(
                    onServiceResolved = { host, port, peerId, peerName ->
                        val key = "$host:$port"
                        val lastFail = failedConnections[key] ?: 0L
                        if (System.currentTimeMillis() - lastFail < RETRY_COOLDOWN_MS) return@discoverServices

                        val isAuthorized = app.securityManager.isDeviceAuthorized(peerId)
                        Log.d("ClientSyncEngine", "JmDNS Discovered device $peerName at $host:$port (Authorized: $isAuthorized). Connecting...")
                        connectTo(host, port, peerName)
                    },
                    onError = { e ->
                        Log.e("ClientSyncEngine", "JmDNS Discovery error: $e (no usable local IPv4 network, e.g. Wi-Fi is off or not connected)")
                    },
                )

                // Active scan phase for 10 seconds
                delay(10000)

                app.jmDnsHelper.stopDiscovery()

                if (connectionStatus.value !is ConnectionStatus.Connected && !isIntentionalDisconnect) {
                    if (connectionStatus.value is ConnectionStatus.Scanning) {
                        updateStatus(ConnectionStatus.Idle)
                    }
                    delay(3000)
                }
            }
        }
    }

    private suspend fun tryConnectDirectly(host: String, port: Int, timeoutMs: Int = 1200) {
        if (connectionStatus.value is ConnectionStatus.Connected || connectionStatus.value is ConnectionStatus.Connecting) return
        withContext(Dispatchers.IO) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            } catch (_: Exception) {
                // Direct probe failed, harmlessly ignore
                try { socket.close() } catch (_: Exception) {}
                return@withContext
            }

            Log.d("ClientSyncEngine", "Direct probe connected successfully to $host:$port")
            failedConnections.remove("$host:$port")
            app.jmDnsHelper.stopDiscovery()
            handleConnection(socket)
        }
    }

    fun connectTo(host: String, port: Int, peerName: String? = null) {
        if (connectionStatus.value is ConnectionStatus.Connected || connectionStatus.value is ConnectionStatus.Connecting || connectionStatus.value is ConnectionStatus.Handshaking) return
        scope.launch {
            var socket: Socket? = null
            try {
                isIntentionalDisconnect = false
                updateStatus(ConnectionStatus.Connecting(host, port))

                val newSocket = Socket()
                socket = newSocket
                withContext(Dispatchers.IO) {
                    newSocket.connect(InetSocketAddress(host, port), 3000)
                }

                Log.d("ClientSyncEngine", "Connected to $host:$port")
                failedConnections.remove("$host:$port")
                app.jmDnsHelper.stopDiscovery()
                handleConnection(newSocket, peerName)
            } catch (e: Exception) {
                try { socket?.close() } catch (_: Exception) {}
                if (!isIntentionalDisconnect) {
                    Log.w("ClientSyncEngine", "Connection attempt failed to $host:$port: ${e.message}")

                    // Fallback for Android Emulator environment
                    if (host.startsWith("10.0.2.") && host != "10.0.2.2") {
                        Log.d("ClientSyncEngine", "Attempting emulator fallback to 10.0.2.2:$port")
                        val fallbackSocket = Socket()
                        try {
                            withContext(Dispatchers.IO) {
                                fallbackSocket.connect(InetSocketAddress("10.0.2.2", port), 3000)
                            }
                            Log.d("ClientSyncEngine", "Connected via emulator fallback to 10.0.2.2:$port")
                            failedConnections.remove("$host:$port")
                            app.jmDnsHelper.stopDiscovery()
                            handleConnection(fallbackSocket, peerName)
                            return@launch
                        } catch (fallbackEx: Exception) {
                            try { fallbackSocket.close() } catch (_: Exception) {}
                            Log.w("ClientSyncEngine", "Emulator fallback to 10.0.2.2:$port also failed: ${fallbackEx.message}")
                        }
                    }

                    failedConnections["$host:$port"] = System.currentTimeMillis()
                    if (connectionStatus.value is ConnectionStatus.Connecting) {
                        updateStatus(ConnectionStatus.Idle)
                    }
                }
            }
        }
    }

    override fun onDisconnected() {
        updateStatus(ConnectionStatus.Idle)
        if (!isIntentionalDisconnect) {
            startDiscoveryLoop()
        }
    }
}
