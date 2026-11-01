package de.marcely.notifsyncer.network

import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import kotlinx.coroutines.*
import java.net.InetSocketAddress
import java.net.Socket

class ClientSyncEngine(app: MessengerApp) : SyncEngine(app) {
    private var discoveryJob: Job? = null
    private val failedConnections = mutableMapOf<String, Long>() // host:port to timestamp

    override fun start() {
        startManualDiscovery()
    }

    override fun stop() {
        isIntentionalDisconnect = true
        discoveryJob?.cancel()
        app.nsdHelper.stopDiscovery()
        disconnect()
    }

    private fun startManualDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            Log.d("ClientSyncEngine", "Starting manual discovery (Clearing fail cache)")
            failedConnections.clear()
            updateStatus(ConnectionStatus.Scanning)

            app.nsdHelper.discoverServices(
                onServiceResolved = { host, port, peerId, peerName ->
                    val key = "$host:$port"
                    val lastFail = failedConnections[key] ?: 0L
                    if (System.currentTimeMillis() - lastFail < 5000) {
                        Log.d("ClientSyncEngine", "Ignoring recently failed service: $key")
                        return@discoverServices
                    }
                    
                    val isAuthorized = app.securityManager.isDeviceAuthorized(peerId)
                    Log.d("ClientSyncEngine", "Found device $peerName (Authorized: $isAuthorized). Connecting...")
                    connectTo(host, port, peerName)
                    app.nsdHelper.stopDiscovery()
                },
                onError = { e -> 
                    Log.e("ClientSyncEngine", "Discovery error: $e")
                },
            )
            
            delay(30000)
            if (connectionStatus.value is ConnectionStatus.Scanning) {
                app.nsdHelper.stopDiscovery()
                updateStatus(ConnectionStatus.Idle)
            }
        }
    }

    fun connectTo(host: String, port: Int, peerName: String? = null) {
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
                handleConnection(socket, peerName)
            } catch (e: Exception) {
                if (!isIntentionalDisconnect) {
                    Log.w("ClientSyncEngine", "Connection attempt failed to $host:$port: ${e.message}")
                    
                    // Fallback for Android Emulator environment:
                    // If connecting to 10.0.2.x fails, attempt 10.0.2.2 (host loopback gateway)
                    if (host.startsWith("10.0.2.") && host != "10.0.2.2") {
                        Log.d("ClientSyncEngine", "Attempting emulator fallback to 10.0.2.2:$port")
                        try {
                            val fallbackSocket = Socket()
                            withContext(Dispatchers.IO) {
                                fallbackSocket.connect(InetSocketAddress("10.0.2.2", port), 3000)
                            }
                            Log.d("ClientSyncEngine", "Connected via emulator fallback to 10.0.2.2:$port")
                            failedConnections.remove("$host:$port")
                            handleConnection(fallbackSocket, peerName)
                            return@launch
                        } catch (fallbackEx: Exception) {
                            Log.w("ClientSyncEngine", "Emulator fallback to 10.0.2.2:$port also failed: ${fallbackEx.message}")
                        }
                    }

                    val failCount = failedConnections.size
                    if (failCount > 5) failedConnections.clear() // Prevent bloat
                    
                    failedConnections["$host:$port"] = System.currentTimeMillis()
                    
                    // Only show error if we've tried multiple times without any success
                    if (connectionStatus.value !is ConnectionStatus.Connected) {
                         Log.d("ClientSyncEngine", "Connection failed, retrying discovery in 3s...")
                         delay(3000)
                         startManualDiscovery()
                    }
                }
            }
        }
    }

    override fun onDisconnected() {
        updateStatus(ConnectionStatus.Idle)
    }
}
