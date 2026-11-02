package de.marcely.notifsyncer.network

import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.ServerSocket

class ServerSyncEngine(app: MessengerApp) : SyncEngine(app) {
    private var serverSocket: ServerSocket? = null
    private val udpDiscovery = UdpDiscoveryHelper(app, app.deviceId)

    companion object {
        const val DEFAULT_PORT = 43213
    }

    override fun start() {
        scope.launch(Dispatchers.IO) {
            try {
                isIntentionalDisconnect = false
                val ss = ServerSocket()
                ss.reuseAddress = true
                try {
                    ss.bind(InetSocketAddress(DEFAULT_PORT))
                    serverSocket = ss
                } catch (e: Exception) {
                    Log.w("ServerSyncEngine", "Port $DEFAULT_PORT in use, retrying binding...", e)
                    try { ss.close() } catch (_: Exception) {}
                    delay(500)
                    serverSocket = ServerSocket(DEFAULT_PORT).apply { reuseAddress = true }
                }

                val port = serverSocket!!.localPort
                withContext(Dispatchers.Main) {
                    app.syncController.onServerPortReady(port)
                    updateStatus(ConnectionStatus.ServerListening(port))
                }
                udpDiscovery.startServer(port, android.os.Build.MODEL)
                Log.d("ServerSyncEngine", "Server listening successfully on port $port")

                while (isActive && !isIntentionalDisconnect) {
                    val socket = try { 
                        serverSocket!!.accept() 
                    } catch (e: Exception) { 
                        if (isActive && !isIntentionalDisconnect) {
                            Log.e("ServerSyncEngine", "Accept failed, retrying in 1s...", e)
                            delay(1000)
                            continue
                        } else break 
                    }
                    Log.d("ServerSyncEngine", "Accepted connection from ${socket.inetAddress?.hostAddress}")
                    launch { handleConnection(socket) }
                }
            } catch (e: Exception) {
                if (!isIntentionalDisconnect) {
                    Log.e("ServerSyncEngine", "Server error", e)
                    withContext(Dispatchers.Main) {
                        updateStatus(ConnectionStatus.Error(e.message ?: "Unknown server error"))
                    }
                }
            }
        }
    }

    override fun stop() {
        isIntentionalDisconnect = true
        app.nsdHelper.unregisterService()
        udpDiscovery.stop()
        scope.launch(Dispatchers.IO) {
            try {
                serverSocket?.close()
                serverSocket = null
                disconnect()
            } catch (e: Exception) {
                Log.e("ServerSyncEngine", "Stop error", e)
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
