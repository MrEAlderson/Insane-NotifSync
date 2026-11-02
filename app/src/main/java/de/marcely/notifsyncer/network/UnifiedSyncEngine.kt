package de.marcely.notifsyncer.network

import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.SyncEvent
import de.marcely.notifsyncer.utils.NetworkUtils
import kotlinx.coroutines.*
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.time.Duration.Companion.seconds

class UnifiedSyncEngine(app: MessengerApp) : SyncEngine(app) {
    private var serverSocket: ServerSocket? = null
    private var discoveryJob: Job? = null
    private val failedConnections = mutableMapOf<String, Long>()
    private val udpDiscovery = UdpDiscoveryHelper(app, app.deviceId)

    companion object {
        const val DEFAULT_PORT = 43213
    }

    override fun start() {
        isIntentionalDisconnect = false
        startServer()
        startDiscoveryLoop()
    }

    private fun startServer() {
        scope.launch(Dispatchers.IO) {
            try {
                val ss = try {
                    ServerSocket(DEFAULT_PORT).apply { reuseAddress = true }
                } catch (_: Exception) {
                    ServerSocket(0).apply { reuseAddress = true }
                }
                serverSocket = ss
                val port = ss.localPort
                withContext(Dispatchers.Main) {
                    app.syncController.onServerPortReady(port)
                    updateStatus(ConnectionStatus.ServerListening(port))
                }
                udpDiscovery.startServer(port, android.os.Build.MODEL)

                while (isActive && !isIntentionalDisconnect && !ss.isClosed) {
                    val socket = try {
                        ss.accept()
                    } catch (e: Exception) {
                        if (isActive && !isIntentionalDisconnect && !ss.isClosed) {
                            Log.e("UnifiedSyncEngine", "Accept failed, retrying in 1s...", e)
                            delay(1000)
                            continue
                        } else break
                    }
                    Log.d("UnifiedSyncEngine", "Accepted connection from ${socket.inetAddress?.hostAddress}")
                    launch { handleConnection(socket) }
                }
            } catch (e: Exception) {
                if (!isIntentionalDisconnect) {
                    Log.e("UnifiedSyncEngine", "Server error", e)
                    withContext(Dispatchers.Main) {
                        updateStatus(ConnectionStatus.Error(e.message ?: "Unknown server error"))
                    }
                }
            }
        }
    }

    private fun startDiscoveryLoop() {
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            Log.d("UnifiedSyncEngine", "Starting continuous discovery loop")

            while (isActive && !isIntentionalDisconnect) {
                if (connectionStatus.value is ConnectionStatus.Connected) {
                    delay(3.seconds)
                    continue
                }

                if (connectionStatus.value !is ConnectionStatus.Connecting && connectionStatus.value !is ConnectionStatus.ServerListening) {
                    updateStatus(ConnectionStatus.Scanning)
                }
                failedConnections.clear()

                // 1. Direct gateway & Hotspot IP probe
                val gateway = NetworkUtils.getGatewayIp(app)
                val candidates = mutableSetOf<String>()
                if (!gateway.isNullOrEmpty()) candidates.add(gateway)
                candidates.add("192.168.43.1")
                candidates.add("192.168.49.1")
                candidates.add("192.168.50.1")

                for (ip in candidates) {
                    if (connectionStatus.value is ConnectionStatus.Connected) break
                    tryConnectDirectly(ip, DEFAULT_PORT, timeoutMs = 800)
                }

                if (connectionStatus.value is ConnectionStatus.Connected) {
                    delay(3.seconds)
                    continue
                }

                // 2. Emulator Host special port forwarding probes (43213, 43214, 43215)
                val emulatorPorts = listOf(43213, 43214, 43215)
                for (port in emulatorPorts) {
                    if (connectionStatus.value is ConnectionStatus.Connected) break
                    tryConnectDirectly("10.0.2.2", port, timeoutMs = 800)
                }

                if (connectionStatus.value is ConnectionStatus.Connected) {
                    delay(3.seconds)
                    continue
                }

                // 3. Subnet Active Scan (Concurrent probing of subnet IPs e.g. .1 - .254)
                val subnetPrefixes = NetworkUtils.getSubnetPrefixes(app)
                val localIps = NetworkUtils.getLocalIpAddresses()
                if (subnetPrefixes.isNotEmpty()) {
                    coroutineScope {
                        val scanJobs = mutableListOf<Job>()
                        for (prefix in subnetPrefixes) {
                            for (i in 1..254) {
                                if (connectionStatus.value is ConnectionStatus.Connected) break
                                val ip = "$prefix.$i"
                                if (candidates.contains(ip) || localIps.contains(ip)) continue
                                scanJobs.add(launch(Dispatchers.IO) {
                                    tryConnectDirectly(ip, DEFAULT_PORT, timeoutMs = 250)
                                })
                            }
                        }
                        val startTime = System.currentTimeMillis()
                        while (isActive && System.currentTimeMillis() - startTime < 4000) {
                            if (connectionStatus.value is ConnectionStatus.Connected) break
                            delay(100)
                        }
                        scanJobs.forEach { it.cancel() }
                    }
                }

                if (connectionStatus.value is ConnectionStatus.Connected) {
                    delay(3.seconds)
                    continue
                }

                // 4. Start UDP Discovery & NSD Discovery
                udpDiscovery.startClient { host, port, peerId, peerName ->
                    if (peerId == app.deviceId) return@startClient
                    val key = "$host:$port"
                    val lastFail = failedConnections[key] ?: 0L
                    if (System.currentTimeMillis() - lastFail < 3000) return@startClient

                    val isAuthorized = app.securityManager.isDeviceAuthorized(peerId)
                    Log.d("UnifiedSyncEngine", "UDP Discovered device $peerName at $host:$port (Authorized: $isAuthorized). Connecting...")
                    connectTo(host, port, peerName)
                }

                app.nsdHelper.discoverServices(
                    onServiceResolved = { host, port, peerId, peerName ->
                        if (peerId == app.deviceId) return@discoverServices
                        val key = "$host:$port"
                        val lastFail = failedConnections[key] ?: 0L
                        if (System.currentTimeMillis() - lastFail < 3000) return@discoverServices

                        val isAuthorized = app.securityManager.isDeviceAuthorized(peerId)
                        Log.d("UnifiedSyncEngine", "NSD Discovered device $peerName at $host:$port (Authorized: $isAuthorized). Connecting...")
                        connectTo(host, port, peerName)
                    },
                    onError = { e ->
                        Log.e("UnifiedSyncEngine", "NSD Discovery error: $e")
                    },
                )

                // Active scan phase for 10 seconds
                delay(10000)

                udpDiscovery.stop()
                app.nsdHelper.stopDiscovery()

                if (connectionStatus.value !is ConnectionStatus.Connected && !isIntentionalDisconnect) {
                    delay(3.seconds)
                }
            }
        }
    }

    private suspend fun tryConnectDirectly(host: String, port: Int, timeoutMs: Int = 1200) {
        if (connectionStatus.value is ConnectionStatus.Connected || connectionStatus.value is ConnectionStatus.Connecting) return
        withContext(Dispatchers.IO) {
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                Log.d("UnifiedSyncEngine", "Direct probe connected successfully to $host:$port")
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

                Log.d("UnifiedSyncEngine", "Connected to $host:$port")
                failedConnections.remove("$host:$port")
                udpDiscovery.stop()
                app.nsdHelper.stopDiscovery()
                handleConnection(socket, peerName)
            } catch (e: Exception) {
                if (!isIntentionalDisconnect) {
                    Log.w("UnifiedSyncEngine", "Connection attempt failed to $host:$port: ${e.message}")

                    // Fallback for Android Emulator environment
                    if (host.startsWith("10.0.2.") && host != "10.0.2.2") {
                        Log.d("UnifiedSyncEngine", "Attempting emulator fallback to 10.0.2.2:$port")
                        try {
                            val fallbackSocket = Socket()
                            withContext(Dispatchers.IO) {
                                fallbackSocket.connect(InetSocketAddress("10.0.2.2", port), 3000)
                            }
                            Log.d("UnifiedSyncEngine", "Connected via emulator fallback to 10.0.2.2:$port")
                            failedConnections.remove("$host:$port")
                            udpDiscovery.stop()
                            app.nsdHelper.stopDiscovery()
                            handleConnection(fallbackSocket, peerName)
                            return@launch
                        } catch (fallbackEx: Exception) {
                            Log.w("UnifiedSyncEngine", "Emulator fallback to 10.0.2.2:$port also failed: ${fallbackEx.message}")
                        }
                    }

                    failedConnections["$host:$port"] = System.currentTimeMillis()
                }
            }
        }
    }

    override fun stop() {
        isIntentionalDisconnect = true
        discoveryJob?.cancel()
        udpDiscovery.stop()
        app.nsdHelper.unregisterService()
        app.nsdHelper.stopDiscovery()
        scope.launch(Dispatchers.IO) {
            try {
                serverSocket?.close()
                serverSocket = null
                disconnect()
            } catch (e: Exception) {
                Log.e("UnifiedSyncEngine", "Stop error", e)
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
        if (!isIntentionalDisconnect) {
            startDiscoveryLoop()
        }
    }
}
