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
    @Volatile private var serverSocket: ServerSocket? = null

    companion object {
        const val DEFAULT_PORT = 43213
    }

    override fun start() {
        scope.launch(Dispatchers.IO) {
            try {
                isIntentionalDisconnect = false
                val ss = try {
                    bindServerSocket()
                } catch (e: Exception) {
                    Log.w("ServerSyncEngine", "Port $DEFAULT_PORT in use, retrying binding...", e)
                    delay(500)
                    bindServerSocket()
                }
                serverSocket = ss

                val port = ss.localPort
                withContext(Dispatchers.Main) {
                    app.syncController.onServerPortReady(port)
                    updateStatus(ConnectionStatus.ServerListening(port))
                }
                Log.d("ServerSyncEngine", "Server listening successfully on port $port")

                while (isActive && !isIntentionalDisconnect) {
                    val socket = try {
                        ss.accept()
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
        app.jmDnsHelper.unregisterService()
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
