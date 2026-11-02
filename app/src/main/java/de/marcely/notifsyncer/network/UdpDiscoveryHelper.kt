package de.marcely.notifsyncer.network

import android.content.Context
import android.util.Log
import de.marcely.notifsyncer.utils.NetworkUtils
import kotlinx.coroutines.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

class UdpDiscoveryHelper(private val context: Context, private val deviceId: String) {
    private var socket: DatagramSocket? = null
    private var discoveryJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    companion object {
        const val UDP_PORT = 43214
        private const val DISCOVER_PREFIX = "INSN_DISCOVER:"
        private const val OFFER_PREFIX = "INSN_OFFER:"
        private const val BEACON_PREFIX = "INSN_BEACON:"
    }

    fun startServer(tcpPort: Int, deviceModel: String) {
        stop()
        discoveryJob = scope.launch {
            try {
                val udpSocket = DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(UDP_PORT))
                    broadcast = true
                }
                socket = udpSocket
                Log.d("UdpDiscoveryHelper", "UDP Server listening on port $UDP_PORT")

                // Listener for incoming discovery requests
                launch {
                    val buffer = ByteArray(1024)
                    while (isActive && !udpSocket.isClosed) {
                        try {
                            val packet = DatagramPacket(buffer, buffer.size)
                            udpSocket.receive(packet)
                            val message = String(packet.data, 0, packet.length, Charsets.UTF_8)
                            if (message.startsWith(DISCOVER_PREFIX)) {
                                val senderId = message.removePrefix(DISCOVER_PREFIX)
                                if (senderId != deviceId) {
                                    val response = "$OFFER_PREFIX$tcpPort:$deviceId:$deviceModel"
                                    val responseBytes = response.toByteArray(Charsets.UTF_8)
                                    val replyPacket = DatagramPacket(
                                        responseBytes,
                                        responseBytes.size,
                                        packet.address,
                                        packet.port
                                    )
                                    udpSocket.send(replyPacket)
                                }
                            }
                        } catch (e: Exception) {
                            if (!isActive || udpSocket.isClosed) break
                        }
                    }
                }

                // Periodic beacon broadcast
                launch {
                    val beaconMsg = "$BEACON_PREFIX$tcpPort:$deviceId:$deviceModel"
                    val beaconBytes = beaconMsg.toByteArray(Charsets.UTF_8)
                    while (isActive && !udpSocket.isClosed) {
                        try {
                            val broadcastAddresses = NetworkUtils.getBroadcastAddresses()
                            for (addr in broadcastAddresses) {
                                try {
                                    val packet = DatagramPacket(beaconBytes, beaconBytes.size, addr, UDP_PORT)
                                    udpSocket.send(packet)
                                } catch (_: Exception) {}
                            }
                        } catch (_: Exception) {}
                        delay(4000)
                    }
                }
            } catch (e: Exception) {
                Log.e("UdpDiscoveryHelper", "Failed to start UDP Server", e)
            }
        }
    }

    fun startClient(onDiscovered: (host: String, port: Int, peerId: String, peerName: String) -> Unit) {
        stop()
        discoveryJob = scope.launch {
            try {
                val udpSocket = try {
                    DatagramSocket(null).apply {
                        reuseAddress = true
                        bind(InetSocketAddress(UDP_PORT))
                        broadcast = true
                    }
                } catch (_: Exception) {
                    DatagramSocket().apply { broadcast = true }
                }
                socket = udpSocket
                Log.d("UdpDiscoveryHelper", "UDP Client bound on port ${udpSocket.localPort}")

                // Listener for incoming offers and beacons
                launch {
                    val buffer = ByteArray(1024)
                    while (isActive && !udpSocket.isClosed) {
                        try {
                            val packet = DatagramPacket(buffer, buffer.size)
                            udpSocket.receive(packet)
                            val message = String(packet.data, 0, packet.length, Charsets.UTF_8)
                            val hostAddress = packet.address.hostAddress ?: continue

                            val isOffer = message.startsWith(OFFER_PREFIX)
                            val isBeacon = message.startsWith(BEACON_PREFIX)

                            if (isOffer || isBeacon) {
                                val content = if (isOffer) message.removePrefix(OFFER_PREFIX) else message.removePrefix(BEACON_PREFIX)
                                val parts = content.split(":", limit = 3)
                                if (parts.size == 3) {
                                    val tcpPort = parts[0].toIntOrNull() ?: continue
                                    val peerId = parts[1]
                                    val peerName = parts[2]
                                    if (peerId != deviceId) {
                                        onDiscovered(hostAddress, tcpPort, peerId, peerName)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            if (!isActive || udpSocket.isClosed) break
                        }
                    }
                }

                // Transmitter for discovery probe requests
                launch {
                    val discoverMsg = "$DISCOVER_PREFIX$deviceId"
                    val discoverBytes = discoverMsg.toByteArray(Charsets.UTF_8)
                    while (isActive && !udpSocket.isClosed) {
                        try {
                            val addresses = NetworkUtils.getBroadcastAddresses().toMutableList()
                            val gateway = NetworkUtils.getGatewayIp(context)
                            if (!gateway.isNullOrEmpty()) {
                                try { addresses.add(InetAddress.getByName(gateway)) } catch (_: Exception) {}
                            }
                            try { addresses.add(InetAddress.getByName("10.0.2.2")) } catch (_: Exception) {}
                            try { addresses.add(InetAddress.getByName("127.0.0.1")) } catch (_: Exception) {}
                            for (prefix in NetworkUtils.getSubnetPrefixes(context)) {
                                try { addresses.add(InetAddress.getByName("$prefix.255")) } catch (_: Exception) {}
                            }
                            for (addr in addresses) {
                                try {
                                    val packet = DatagramPacket(discoverBytes, discoverBytes.size, addr, UDP_PORT)
                                    udpSocket.send(packet)
                                } catch (_: Exception) {}
                            }
                        } catch (_: Exception) {}
                        delay(3000)
                    }
                }
            } catch (e: Exception) {
                Log.e("UdpDiscoveryHelper", "Failed to start UDP Client", e)
            }
        }
    }

    fun stop() {
        discoveryJob?.cancel()
        discoveryJob = null
        try {
            socket?.close()
        } catch (_: Exception) {}
        socket = null
    }
}
