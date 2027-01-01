package de.marcely.notifsyncer.network

import android.content.Context
import de.marcely.notifsyncer.R

sealed class ConnectionStatus {
    object Idle : ConnectionStatus()
    object Scanning : ConnectionStatus()
    data class ServerListening(val port: Int) : ConnectionStatus()
    data class Connecting(val host: String, val port: Int) : ConnectionStatus()
    data class Handshaking(val peer: String, val isAuthorized: Boolean = true, val pin: String? = null) : ConnectionStatus()
    data class PairingRequested(val request: NetPacket.PairingRequest, val pin: String) : ConnectionStatus()
    data class Connected(val peerId: String, val peerName: String) : ConnectionStatus()
    data class Error(val message: String) : ConnectionStatus()
}

fun ConnectionStatus.toDisplayString(context: Context): String = when (this) {
    is ConnectionStatus.Idle -> context.getString(R.string.status_idle)
    is ConnectionStatus.Scanning -> context.getString(R.string.pairing_searching)
    is ConnectionStatus.ServerListening -> context.getString(R.string.status_listening)
    is ConnectionStatus.Connecting -> context.getString(R.string.pairing_connecting_to, host)
    is ConnectionStatus.Handshaking -> if (pin != null) context.getString(R.string.status_verify_pin, pin) else if (isAuthorized) context.getString(R.string.status_authorizing) else context.getString(R.string.status_key_required)
    is ConnectionStatus.PairingRequested -> context.getString(R.string.status_comparing_pin, pin)
    is ConnectionStatus.Connected -> context.getString(R.string.status_connected_to, peerName)
    is ConnectionStatus.Error -> context.getString(R.string.status_error, message)
}
