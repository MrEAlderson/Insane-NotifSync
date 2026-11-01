package de.marcely.notifsyncer.network

import de.marcely.notifsyncer.SyncEvent

sealed class ConnectionStatus {
    object Idle : ConnectionStatus()
    object Scanning : ConnectionStatus()
    data class ServerListening(val port: Int) : ConnectionStatus()
    data class Connecting(val host: String, val port: Int) : ConnectionStatus()
    data class Handshaking(val peer: String, val isAuthorized: Boolean = true, val pin: String? = null) : ConnectionStatus()
    data class PairingRequested(val request: SyncEvent.PairingRequest, val pin: String) : ConnectionStatus()
    data class Connected(val peerId: String, val peerName: String) : ConnectionStatus()
    data class Error(val message: String) : ConnectionStatus()
}

fun ConnectionStatus.toDisplayString(): String = when (this) {
    is ConnectionStatus.Idle -> "Idle"
    is ConnectionStatus.Scanning -> "Searching for nearby devices..."
    is ConnectionStatus.ServerListening -> "Server active (waiting for connections)"
    is ConnectionStatus.Connecting -> "Connecting to $host..."
    is ConnectionStatus.Handshaking -> if (pin != null) "Verify PIN: $pin" else if (isAuthorized) "Authorizing..." else "Security key required to pair."
    is ConnectionStatus.PairingRequested -> "Comparing security PIN: $pin"
    is ConnectionStatus.Connected -> "Connected to $peerName"
    is ConnectionStatus.Error -> "Error: $message"
}
