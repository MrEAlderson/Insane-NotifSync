package de.marcely.notifsyncer.network

import android.util.Base64
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.SyncEvent
import de.marcely.notifsyncer.network.serializers.ImplSerializersModule
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import javax.crypto.SecretKey
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalSerializationApi::class)
abstract class SyncEngine(protected val app: MessengerApp, private val testDeviceId: String? = null) {
    companion object {
        private const val MAX_FRAME_SIZE = 10 * 1024 * 1024
    }

    protected val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    protected open val effectiveDeviceId: String get() = app.testDeviceId ?: app.deviceId
    
    private val _connectionStatus = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Idle)
    val connectionStatus = _connectionStatus.asStateFlow()

    private val _incomingEvents = MutableSharedFlow<SyncEvent>()
    val incomingEvents = _incomingEvents.asSharedFlow()

    private val _connectedPeers = MutableStateFlow<Set<String>>(emptySet())
    val connectedPeers = _connectedPeers.asStateFlow()

    @Volatile protected var clientSocket: Socket? = null
    @Volatile protected var dataWriter: DataOutputStream? = null
    @Volatile protected var dataReader: DataInputStream? = null

    @Volatile
    var currentPeerId: String? = null
        protected set
    @Volatile protected var currentPeerKey: SecretKey? = null
    @Volatile protected var pendingKey: ByteArray? = null

    @Volatile protected var sentNonce: String? = null
    @Volatile protected var isPeerVerified = false
    @Volatile protected var isMeVerified = false

    protected val sendChannel = Channel<ByteArray>(Channel.UNLIMITED)
    @Volatile protected var isIntentionalDisconnect = false
    private var keepAliveJob: Job? = null

    protected val protobuf = ProtoBuf {
        serializersModule = ImplSerializersModule.construct(app)
        encodeDefaults = false
    }

    init {
        scope.launch {
            for (bytes in sendChannel) {
                try {
                    dataWriter?.apply {
                        writeInt(bytes.size)
                        write(bytes)
                        flush()
                    }
                } catch (e: Exception) {
                    Log.e("SyncEngine", "Send failed", e)
                }
            }
        }
    }

    abstract fun start()
    abstract fun stop()

    fun shutdown() {
        sendChannel.close()
    }

    fun updateStatus(status: ConnectionStatus) {
        _connectionStatus.value = status
    }

    @Synchronized
    protected fun checkAndAcquireSocket(socket: Socket): Boolean {
        if (clientSocket != null && clientSocket?.isClosed == false && (isPeerVerified || connectionStatus.value is ConnectionStatus.Handshaking)) {
            Log.w("SyncEngine", "Rejecting incoming connection from ${socket.inetAddress?.hostAddress}: an active connection is already established.")
            try { socket.close() } catch (_: Exception) {}
            return false
        }
        val oldSocket = clientSocket
        clientSocket = socket
        try { oldSocket?.close() } catch (_: Exception) {}
        return true
    }

    protected suspend fun handleConnection(socket: Socket, peerName: String? = null, isInitiator: Boolean = false) {
        if (!checkAndAcquireSocket(socket)) {
            return
        }

        try {
            socket.keepAlive = true
            socket.soTimeout = 30000 
            
            dataWriter = DataOutputStream(java.io.BufferedOutputStream(withContext(Dispatchers.IO) { socket.getOutputStream() }))
            dataReader = DataInputStream(java.io.BufferedInputStream(withContext(Dispatchers.IO) { socket.getInputStream() }))

            resetState()

            updateStatus(ConnectionStatus.Handshaking(peerName ?: socket.inetAddress.hostAddress ?: "Unknown", isAuthorized = false))

            sendEventInternal(SyncEvent.Handshake(ConnectionManager.PROTOCOL_MAGIC, ConnectionManager.PROTOCOL_VERSION, app.effectiveDeviceId, android.os.Build.MODEL))

            val ctx = currentCoroutineContext()
            val reader = dataReader ?: return
            var handshakeReceived = false

            while (ctx.isActive) {
                val bytes = withContext(Dispatchers.IO) {
                    try {
                        val length = reader.readInt()
                        if ((length <= 0) || (length > MAX_FRAME_SIZE)) return@withContext null
                        val buffer = ByteArray(length)
                        reader.readFully(buffer)
                        buffer
                    } catch (_: Exception) { null }
                }
                
                if (bytes == null) break
                
                try {
                    val event = protobuf.decodeFromByteArray<SyncEvent>(bytes)
                    if (!handshakeReceived) {
                        if (event is SyncEvent.Handshake) {
                            if (event.deviceId == app.effectiveDeviceId) {
                                Log.w("SyncEngine", "Rejecting self-connection (device ID matches ours)")
                                break
                            }
                            if (event.magic != ConnectionManager.PROTOCOL_MAGIC) break
                            if (event.version != ConnectionManager.PROTOCOL_VERSION) {
                                withContext(Dispatchers.Main) {
                                    app.syncController.onProtocolVersionMismatch(event.deviceName)
                                }
                                break
                            }
                            handshakeReceived = true
                            currentPeerId = event.deviceId
                            
                            val key = app.securityManager.getDeviceKey(event.deviceId)
                            if (key != null) {
                                currentPeerKey = key
                                updateStatus(ConnectionStatus.Handshaking(event.deviceName, isAuthorized = true))
                                sentNonce = app.securityManager.generateNonce()
                                sendEventInternal(SyncEvent.AuthChallenge(app.effectiveDeviceId, android.os.Build.MODEL, sentNonce!!))
                            } else {
                                currentPeerKey = null
                                isPeerVerified = false
                                isMeVerified = false
                                updateStatus(ConnectionStatus.Handshaking(event.deviceName, isAuthorized = false))
                                if (isInitiator) {
                                    initiatePairing()
                                }
                            }

                            startKeepAlive()
                        } else break
                    } else {
                        if (event !is SyncEvent.Ping) handleIncomingEvent(event)
                    }
                } catch (e: Exception) {
                    Log.w("SyncEngine", "Failed to decode event", e)
                }
            }
        } catch (e: Exception) {
            if (!isIntentionalDisconnect) Log.e("SyncEngine", "Receive error", e)
        } finally {
            if (clientSocket === socket) {
                disconnect()
            } else {
                try { socket.close() } catch (_: Exception) {}
            }
        }
    }

    private fun resetState() {
        currentPeerId = null
        currentPeerKey = null
        pendingKey = null
        isPeerVerified = false
        isMeVerified = false
        sentNonce = app.securityManager.generateNonce()
    }

    protected fun startKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive) {
                delay(10.seconds)
                if (clientSocket?.isConnected == true) {
                    sendEventInternal(SyncEvent.Ping)
                }
            }
        }
    }

    protected open suspend fun handleIncomingEvent(event: SyncEvent) {
        when (event) {
            is SyncEvent.AuthChallenge -> {
                if (event.deviceId == app.effectiveDeviceId) {
                    disconnect()
                    return
                }
                currentPeerId = event.deviceId
                val key = currentPeerKey ?: app.securityManager.getDeviceKey(event.deviceId)
                if (key != null) {
                    currentPeerKey = key
                    val signature = app.securityManager.signNonce(event.nonce, key)
                    sendEventInternal(SyncEvent.AuthResponse(app.effectiveDeviceId, signature))
                    isMeVerified = true
                    checkFullConnected()
                } else {
                    Log.w("SyncEngine", "Received AuthChallenge from unauthorized device ${event.deviceId}")
                    sendEventInternal(SyncEvent.NotAuthorized(app.effectiveDeviceId))
                }
            }
            is SyncEvent.AuthResponse -> {
                val key = currentPeerKey ?: app.securityManager.getDeviceKey(event.deviceId)
                val nonce = sentNonce
                if (key != null && nonce != null) {
                    val expectedSig = app.securityManager.signNonce(nonce, key)
                    if (event.signature == expectedSig) {
                        currentPeerId = event.deviceId
                        currentPeerKey = key
                        isPeerVerified = true
                        checkFullConnected()
                    } else {
                        Log.w("SyncEngine", "Invalid auth response signature from ${event.deviceId}")
                        sendEventInternal(SyncEvent.NotAuthorized(app.effectiveDeviceId))
                        disconnect()
                    }
                }
            }
            is SyncEvent.NotAuthorized -> {
                val id = event.deviceId
                val name = app.securityManager.getDeviceName(id)
                app.securityManager.removeDevice(id)
                withContext(Dispatchers.Main) {
                    app.syncController.onPeerRemovedUs(name)
                    _incomingEvents.emit(SyncEvent.Ping)
                    if (app.securityManager.getAuthorizedDevices().isEmpty()) {
                        app.connectionManager.stop()
                    }
                }
                disconnect()
            }
            is SyncEvent.PairingRequest -> {
                val keyBytes = Base64.decode(event.publicKey, Base64.NO_WRAP)
                pendingKey = keyBytes
                currentPeerId = event.deviceId
                val pin = app.securityManager.computePin(keyBytes)
                updateStatus(ConnectionStatus.PairingRequested(event, pin))
            }
            is SyncEvent.PairingResponse -> {
                if (event.accepted && (pendingKey != null)) {
                    app.securityManager.saveDeviceKey(event.deviceId, event.deviceName, pendingKey!!)
                    currentPeerId = event.deviceId
                    currentPeerKey = app.securityManager.getDeviceKey(event.deviceId)
                    pendingKey = null
                    _incomingEvents.tryEmit(SyncEvent.Ping) 
                    updateStatus(ConnectionStatus.Handshaking(event.deviceName, isAuthorized = true))
                    sentNonce = app.securityManager.generateNonce()
                    sendEventInternal(SyncEvent.AuthChallenge(app.effectiveDeviceId, android.os.Build.MODEL, sentNonce!!))
                } else if (!event.accepted) {
                    pendingKey = null
                    val peerName = (connectionStatus.value as? ConnectionStatus.Handshaking)?.peer ?: event.deviceName
                    updateStatus(ConnectionStatus.Handshaking(peerName, isAuthorized = false, pin = null))
                    app.syncController.onProtocolEvent("Pairing was declined by ${event.deviceName}.")
                }
                _incomingEvents.tryEmit(event)
            }
            is SyncEvent.Deauthorize -> {
                val id = currentPeerId
                if (id != null) {
                    val name = app.securityManager.getDeviceName(id)
                    app.securityManager.removeDevice(id)
                    withContext(Dispatchers.Main) {
                        app.syncController.onPeerRemovedUs(name)
                        _incomingEvents.emit(SyncEvent.Ping)
                        if (app.securityManager.getAuthorizedDevices().isEmpty()) {
                            app.connectionManager.stop()
                        }
                    }
                }
                disconnect()
            }
            is SyncEvent.SyncSettings -> {
                currentPeerId?.let { id ->
                    app.securityManager.setPeerSyncEnabled(id, event.isEnabled)
                    withContext(Dispatchers.Main) { _incomingEvents.emit(event) }
                }
            }
            is SyncEvent.SecureWrapper -> {
                val key = currentPeerKey
                if (key != null && isPeerVerified && isMeVerified) {
                    try {
                        val decryptedBytes = app.securityManager.decrypt(event.data, key)
                        val innerEvent = protobuf.decodeFromByteArray<SyncEvent>(decryptedBytes)
                        if (innerEvent is SyncEvent.SyncSettings) {
                            handleIncomingEvent(innerEvent)
                        } else {
                            withContext(Dispatchers.Main) {
                                _incomingEvents.emit(innerEvent)
                            }
                        }
                    } catch (_: Exception) {
                        sendEventInternal(SyncEvent.NotAuthorized(app.effectiveDeviceId))
                    }
                } else {
                    sendEventInternal(SyncEvent.NotAuthorized(app.effectiveDeviceId))
                }
            }
            else -> { }
        }
    }

    private suspend fun checkFullConnected() {
        if (isPeerVerified && isMeVerified) {
            val peerId = currentPeerId ?: return
            val deviceName = app.securityManager.getDeviceName(peerId)
            _connectedPeers.update { it + peerId }
            
            val devices = app.securityManager.getAuthorizedDevices()
            val selfInfo = devices.find { it.id == peerId }
            if (selfInfo != null) {
                sendEvent(SyncEvent.SyncSettings(selfInfo.isSyncEnabled))
            }

            updateStatus(ConnectionStatus.Connected(peerId, deviceName))
            
            sendEvent(SyncEvent.RequestAll)
        }
    }

    fun acceptPairing(request: SyncEvent.PairingRequest) {
        scope.launch {
            val keyBytes = pendingKey ?: Base64.decode(request.publicKey, Base64.NO_WRAP)
            app.securityManager.saveDeviceKey(request.deviceId, request.deviceName, keyBytes)
            currentPeerId = request.deviceId
            currentPeerKey = app.securityManager.getDeviceKey(request.deviceId)
            pendingKey = null
            updateStatus(ConnectionStatus.Handshaking(request.deviceName, isAuthorized = true))
            sendEventInternal(SyncEvent.PairingResponse(true, app.effectiveDeviceId, android.os.Build.MODEL))
            sentNonce = app.securityManager.generateNonce()
            sendEventInternal(SyncEvent.AuthChallenge(app.effectiveDeviceId, android.os.Build.MODEL, sentNonce!!))
        }
    }

    fun declinePairing() {
        scope.launch {
            sendEventInternal(SyncEvent.PairingResponse(accepted = false, deviceId = app.effectiveDeviceId, deviceName = android.os.Build.MODEL))
            pendingKey = null
            val peerName = (connectionStatus.value as? ConnectionStatus.PairingRequested)?.request?.deviceName
                ?: (connectionStatus.value as? ConnectionStatus.Handshaking)?.peer
                ?: "Peer Device"
            updateStatus(ConnectionStatus.Handshaking(peerName, isAuthorized = false))
            delay(300.milliseconds)
            disconnect()
        }
    }

    fun initiatePairing() {
        scope.launch {
            val peerId = currentPeerId
            if (peerId != null && app.securityManager.isDeviceAuthorized(peerId)) {
                Log.d("SyncEngine", "Device $peerId is already authorized, skipping pairing initiation.")
                return@launch
            }

            val sharedKey = app.securityManager.generateSharedKey()
            pendingKey = sharedKey
            val pin = app.securityManager.computePin(sharedKey)
            
            val current = connectionStatus.value
            val peer = (current as? ConnectionStatus.Handshaking)?.peer
                ?: (current as? ConnectionStatus.PairingRequested)?.request?.deviceName
                ?: "Peer Device"
            updateStatus(ConnectionStatus.Handshaking(peer, isAuthorized = false, pin = pin))
            
            val publicKeyStr = Base64.encodeToString(sharedKey, Base64.NO_WRAP)
            sendEventInternal(SyncEvent.PairingRequest(app.effectiveDeviceId, android.os.Build.MODEL, publicKeyStr))
        }
    }

    fun sendDeauthorize() {
        sendEventInternal(SyncEvent.Deauthorize)
    }

    fun sendEvent(event: SyncEvent) {
        val key = currentPeerKey
        val isFullConnected = isPeerVerified && isMeVerified
        val isProtocolEvent = isProtocolEvent(event)

        if (isProtocolEvent) {
            sendEventInternal(event)
        } else if (key != null && isFullConnected) {
            val bytes = protobuf.encodeToByteArray(event)
            val encrypted = app.securityManager.encrypt(bytes, key)
            sendEventInternal(SyncEvent.SecureWrapper(encrypted))
        } else if (!isFullConnected) {
            Log.w("SyncEngine", "Blocked sensitive event before authorization.")
        } else {
            sendEventInternal(event)
        }
    }

    private fun isProtocolEvent(event: SyncEvent): Boolean {
        return event is SyncEvent.SecureWrapper ||
            event is SyncEvent.PairingRequest ||
            event is SyncEvent.PairingResponse ||
            event is SyncEvent.AuthChallenge ||
            event is SyncEvent.AuthResponse ||
            event is SyncEvent.Ping ||
            event is SyncEvent.Deauthorize ||
            event is SyncEvent.NotAuthorized ||
            event is SyncEvent.Handshake
    }

    protected fun sendEventInternal(event: SyncEvent) {
        val bytes = protobuf.encodeToByteArray(event)
        sendChannel.trySend(bytes)
    }

    open fun disconnect() {
        isIntentionalDisconnect = true
        pendingKey = null
        sentNonce = null
        keepAliveJob?.cancel()
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    dataWriter?.close()
                    dataReader?.close()
                    clientSocket?.close()
                }
            } catch (_: Exception) {
            } finally {
                dataWriter = null
                dataReader = null
                clientSocket = null
                val oldPeer = currentPeerId
                if (oldPeer != null) {
                    _connectedPeers.update { it - oldPeer }
                }
                currentPeerId = null
                currentPeerKey = null
                isPeerVerified = false
                isMeVerified = false
                onDisconnected()
                delay(500.milliseconds)
                isIntentionalDisconnect = false
            }
        }
    }

    protected abstract fun onDisconnected()
}
