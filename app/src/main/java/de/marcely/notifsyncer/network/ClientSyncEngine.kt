package de.marcely.notifsyncer.network

import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.utils.NetworkUtils
import kotlinx.coroutines.*
import java.net.InetSocketAddress
import java.net.Socket

class ClientSyncEngine(app: MessengerApp) : SyncEngine(app) {
    private var discoveryJob: Job? = null
    private val failedConnections = mutableMapOf<String, Long>()
    private val udpDiscovery = UdpDiscoveryHelper(app, app.deviceId)

    override fun start() {
        isIntentionalDisconnect = false
        startDiscoveryLoop()
    }

    override fun stop() {
        isIntentionalDisconnect = true
        discoveryJob?.cancel()
        udpDiscovery.stop()
        app.nsdHelper.stopDiscovery()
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

                // 1. Direct gateway & common Hotspot IP probe (fast connection for Hotspot mode)
                val gateway = NetworkUtils.getGatewayIp(app)
                val candidates = mutableSetOf<String>()
                if (!gateway.isNullOrEmpty()) candidates.add(gateway)
                candidates.add("192.168.43.1")
                candidates.add("192.168.49.1")
                candidates.add("192.168.50.1")
                candidates.add("10.0.2.2")

                for (ip in candidates) {
                    if (connectionStatus.value is ConnectionStatus.Connected) break
                    tryConnectDirectly(ip, ServerSyncEngine.DEFAULT_PORT)
                }

                if (connectionStatus.value is ConnectionStatus.Connected) {
                    delay(3000)
                    continue
                }

                // 2. Start UDP Discovery & NSD Discovery
                udpDiscovery.startClient { host, port, peerId, peerName ->
                    val key = "$host:$port"
                    val lastFail = failedConnections[key] ?: 0L
                    if (System.currentTimeMillis() - lastFail < 3000) return@startClient

                    val isAuthorized = app.securityManager.isDeviceAuthorized(peerId)
                    Log.d("ClientSyncEngine", "UDP Discovered device $peerName at $host:$port (Authorized: $isAuthorized). Connecting...")
                    connectTo(host, port, peerName)
                }

                app.nsdHelper.discoverServices(
                    onServiceResolved = { host, port, peerId, peerName ->
                        val key = "$host:$port"
                        val lastFail = failedConnections[key] ?: 0L
                        if (System.currentTimeMillis() - lastFail < 3000) return@discoverServices

                        val isAuthorized = app.securityManager.isDeviceAuthorized(peerId)
                        Log.d("ClientSyncEngine", "NSD Discovered device $peerName at $host:$port (Authorized: $isAuthorized). Connecting...")
                        connectTo(host, port, peerName)
                    },
                    onError = { e ->
                        Log.e("ClientSyncEngine", "NSD Discovery error: $e")
                    },
                )

                // Active scan phase for 10 seconds
                delay(10000)

                udpDiscovery.stop()
                app.nsdHelper.stopDiscovery()

                if (connectionStatus.value !is ConnectionStatus.Connected && !isIntentionalDisconnect) {
                    if (connectionStatus.value is ConnectionStatus.Scanning) {
                        updateStatus(ConnectionStatus.Idle)
                    }
                    delay(3000)
                }
            }
        }
    }

    private suspend fun tryConnectDirectly(host: String, port: Int) {
        if (connectionStatus.value is ConnectionStatus.Connected || connectionStatus.value is ConnectionStatus.Connecting) return
        withContext(Dispatchers.IO) {
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(host, port), 1200)
                Log.d("ClientSyncEngine", "Direct probe connected successfully to $host:$port")
                failedConnections.remove("$host:$port")
                udpDiscovery.stop()
                app.nsdHelper.stopDiscovery()
                handleConnection(socket)
            } catch (_: Exception) {
                // Direct probe failed, harmlessly ignore
            }
        }
    }

    fun connectTo(host: String, port: Int, peerName: String? = null) {
        if (connectionStatus.value is ConnectionStatus.Connected || connectionStatus.value is ConnectionStatus.Connecting || connectionStatus.value is ConnectionStatus.Handshaking) return
        scope.launch {
            try {
                isIntentionalDisconnect = false
                updateStatus(ConnectionStatus.Connecting(host, port))

                val socket = Socket()
                withContext(Dispatchers.IO) {
                    socket.connect(InetSocketAddress(host, port), 3000)
                }

                Log.d("ClientSyncEngine", "Connected to $host:$port")
                failedConnections.remove("$host:$port")
                udpDiscovery.stop()
                app.nsdHelper.stopDiscovery()
                handleConnection(socket, peerName)
            } catch (e: Exception) {
                if (!isIntentionalDisconnect) {
                    Log.w("ClientSyncEngine", "Connection attempt failed to $host:$port: ${e.message}")

                    // Fallback for Android Emulator environment
                    if (host.startsWith("10.0.2.") && host != "10.0.2.2") {
                        Log.d("ClientSyncEngine", "Attempting emulator fallback to 10.0.2.2:$port")
                        try {
                            val fallbackSocket = Socket()
                            withContext(Dispatchers.IO) {
                                fallbackSocket.connect(InetSocketAddress("10.0.2.2", port), 3000)
                            }
                            Log.d("ClientSyncEngine", "Connected via emulator fallback to 10.0.2.2:$port")
                            failedConnections.remove("$host:$port")
                            udpDiscovery.stop()
                            app.nsdHelper.stopDiscovery()
                            handleConnection(fallbackSocket, peerName)
                            return@launch
                        } catch (fallbackEx: Exception) {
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
