package de.marcely.notifsyncer.network

import android.os.Build
import android.util.Base64
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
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

    private val _incomingEvents = MutableSharedFlow<NetPacket>()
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
    @Volatile protected var pendingLocalEcKeyPair: java.security.KeyPair? = null
    @Volatile protected var isPairingUserInitiated = false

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
    protected fun acquireSocketForPeer(
        socket: Socket,
        out: DataOutputStream,
        inp: DataInputStream,
        peerDeviceId: String,
        isIncoming: Boolean
    ): Boolean {
        val active = clientSocket
        if (active != null && active.isConnected && !active.isClosed) {
            val activePeer = currentPeerId
            if (activePeer == peerDeviceId) {
                // Duplicate connection for the SAME peer - apply deterministic tie-breaking:
                // The device with the lexicographically higher device ID prefers INCOMING.
                // The device with the lower device ID prefers OUTGOING.
                val preferIncoming = app.effectiveDeviceId > peerDeviceId
                if (isIncoming == preferIncoming) {
                    Log.d("SyncEngine", "Replacing active socket with preferred socket (isIncoming=$isIncoming) for peer $peerDeviceId")
                    try { dataWriter?.close() } catch (_: Exception) {}
                    try { dataReader?.close() } catch (_: Exception) {}
                    try { active.close() } catch (_: Exception) {}
                } else {
                    Log.d("SyncEngine", "Rejecting duplicate socket (isIncoming=$isIncoming) for peer $peerDeviceId")
                    try { out.close() } catch (_: Exception) {}
                    try { inp.close() } catch (_: Exception) {}
                    try { socket.close() } catch (_: Exception) {}
                    return false
                }
            } else if (activePeer != null && (isPeerVerified || connectionStatus.value is ConnectionStatus.Handshaking || connectionStatus.value is ConnectionStatus.PairingRequested)) {
                Log.w("SyncEngine", "Rejecting connection from $peerDeviceId: active connection already established with $activePeer")
                try { out.close() } catch (_: Exception) {}
                try { inp.close() } catch (_: Exception) {}
                try { socket.close() } catch (_: Exception) {}
                return false
            }
        }

        while (sendChannel.tryReceive().isSuccess) {
            // drain channel
        }

        clientSocket = socket
        dataWriter = out
        dataReader = inp
        currentPeerId = peerDeviceId
        return true
    }

    protected suspend fun handleConnection(socket: Socket, peerName: String? = null, isIncoming: Boolean = false) {
        var localOut: DataOutputStream? = null
        var localIn: DataInputStream? = null
        var isAcquired = false

        try {
            socket.keepAlive = true
            socket.soTimeout = 30000

            val out = DataOutputStream(java.io.BufferedOutputStream(withContext(Dispatchers.IO) { socket.getOutputStream() }))
            val inp = DataInputStream(java.io.BufferedInputStream(withContext(Dispatchers.IO) { socket.getInputStream() }))
            localOut = out
            localIn = inp

            val handshakeEvent: NetPacket = NetPacket.Handshake(
                ConnectionManager.PROTOCOL_MAGIC,
                ConnectionManager.PROTOCOL_VERSION,
                app.effectiveDeviceId,
                Build.MODEL
            )
            val ourHandshake = protobuf.encodeToByteArray<NetPacket>(handshakeEvent)
            withContext(Dispatchers.IO) {
                out.writeInt(ourHandshake.size)
                out.write(ourHandshake)
                out.flush()
            }

            val handshakeBytes = withContext(Dispatchers.IO) {
                try {
                    val length = inp.readInt()
                    if (length <= 0 || length > MAX_FRAME_SIZE) return@withContext null
                    val buffer = ByteArray(length)
                    inp.readFully(buffer)
                    buffer
                } catch (_: Exception) { null }
            }

            if (handshakeBytes == null) return

            val firstEvent = try {
                protobuf.decodeFromByteArray<NetPacket>(handshakeBytes)
            } catch (e: Exception) {
                Log.w("SyncEngine", "Failed to decode initial handshake", e)
                return
            }

            if (firstEvent !is NetPacket.Handshake) {
                Log.w("SyncEngine", "Expected Handshake event, got: ${firstEvent::class.simpleName}")
                return
            }

            if (firstEvent.deviceId == app.effectiveDeviceId) {
                Log.w("SyncEngine", "Rejecting self-connection (device ID matches ours)")
                return
            }

            if (firstEvent.magic != ConnectionManager.PROTOCOL_MAGIC) {
                Log.w("SyncEngine", "Protocol magic mismatch")
                return
            }

            if (firstEvent.version != ConnectionManager.PROTOCOL_VERSION) {
                withContext(Dispatchers.Main) {
                    app.syncController.onProtocolVersionMismatch(firstEvent.deviceName)
                }
                return
            }

            val remotePeerId = firstEvent.deviceId
            val resolvedPeerName = peerName ?: firstEvent.deviceName

            if (!acquireSocketForPeer(socket, out, inp, remotePeerId, isIncoming)) {
                return
            }
            isAcquired = true

            isPeerVerified = false
            isMeVerified = false
            sentNonce = app.securityManager.generateNonce()

            val key = app.securityManager.getDeviceKey(remotePeerId)
            if (key != null) {
                currentPeerKey = key
                updateStatus(ConnectionStatus.Handshaking(resolvedPeerName, isAuthorized = true))
                sendEventInternal(NetPacket.AuthChallenge(app.effectiveDeviceId, Build.MODEL, sentNonce!!))
            } else {
                currentPeerKey = null
                updateStatus(ConnectionStatus.Handshaking(resolvedPeerName, isAuthorized = false, pin = null))
            }

            startKeepAlive()

            val ctx = currentCoroutineContext()
            while (ctx.isActive) {
                val bytes = withContext(Dispatchers.IO) {
                    try {
                        val length = inp.readInt()
                        if (length <= 0 || length > MAX_FRAME_SIZE) return@withContext null
                        val buffer = ByteArray(length)
                        inp.readFully(buffer)
                        buffer
                    } catch (_: Exception) { null }
                }

                if (bytes == null) break

                try {
                    val event = protobuf.decodeFromByteArray<NetPacket>(bytes)
                    if (event !is NetPacket.Ping) handleIncomingEvent(event)
                } catch (e: Exception) {
                    Log.w("SyncEngine", "Failed to decode event", e)
                }
            }
        } catch (e: Exception) {
            if (!isIntentionalDisconnect) Log.e("SyncEngine", "Receive error", e)
        } finally {
            if (isAcquired && clientSocket === socket) {
                disconnect()
            } else {
                try { localOut?.close() } catch (_: Exception) {}
                try { localIn?.close() } catch (_: Exception) {}
                try { socket.close() } catch (_: Exception) {}
            }
        }
    }

    protected fun startKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive) {
                delay(10.seconds)
                if (clientSocket?.isConnected == true) {
                    sendEventInternal(NetPacket.Ping)
                }
            }
        }
    }

    protected open suspend fun handleIncomingEvent(event: NetPacket) {
        when (event) {
            is NetPacket.AuthChallenge -> {
                if (event.deviceId == app.effectiveDeviceId) {
                    disconnect()
                    return
                }
                currentPeerId = event.deviceId
                val key = currentPeerKey ?: app.securityManager.getDeviceKey(event.deviceId)
                if (key != null) {
                    currentPeerKey = key
                    val signature = app.securityManager.signNonce(event.nonce, key)
                    sendEventInternal(NetPacket.AuthResponse(app.effectiveDeviceId, signature))
                    isMeVerified = true
                    checkFullConnected()
                } else {
                    Log.w("SyncEngine", "Received AuthChallenge from unauthorized device ${event.deviceId}")
                    sendEventInternal(NetPacket.NotAuthorized(app.effectiveDeviceId))
                }
            }
            is NetPacket.AuthResponse -> {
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
                        sendEventInternal(NetPacket.NotAuthorized(app.effectiveDeviceId))
                        disconnect()
                    }
                }
            }
            is NetPacket.NotAuthorized -> {
                val id = event.deviceId
                val name = app.securityManager.getDeviceName(id)
                app.securityManager.removeDevice(id)
                withContext(Dispatchers.Main) {
                    app.syncController.onPeerRemovedUs(name)
                    _incomingEvents.emit(NetPacket.Ping)
                    if (app.securityManager.getAuthorizedDevices().isEmpty()) {
                        app.connectionManager.stop()
                    }
                }
                disconnect()
            }
            is NetPacket.PairingRequest -> {
                val remotePubKeyBytes = Base64.decode(event.publicKey, Base64.NO_WRAP)
                currentPeerId = event.deviceId

                val localKeyPair = pendingLocalEcKeyPair ?: app.securityManager.generateEcKeyPair().also {
                    pendingLocalEcKeyPair = it
                }

                val derivedAesKey = app.securityManager.deriveEcdhSharedKey(
                    localPrivateKey = localKeyPair.private,
                    remotePublicKeyBytes = remotePubKeyBytes,
                    deviceIdA = app.effectiveDeviceId,
                    deviceIdB = event.deviceId
                )
                pendingKey = derivedAesKey

                val pin = app.securityManager.computePin(derivedAesKey)
                updateStatus(ConnectionStatus.PairingRequested(event, pin))
            }
            is NetPacket.PairingResponse -> {
                if (event.accepted) {
                    val remotePubKeyStr = event.publicKey
                    val localKeyPair = pendingLocalEcKeyPair
                    val derivedKey = if (remotePubKeyStr != null && localKeyPair != null) {
                        val remotePubKeyBytes = Base64.decode(remotePubKeyStr, Base64.NO_WRAP)
                        app.securityManager.deriveEcdhSharedKey(
                            localPrivateKey = localKeyPair.private,
                            remotePublicKeyBytes = remotePubKeyBytes,
                            deviceIdA = app.effectiveDeviceId,
                            deviceIdB = event.deviceId
                        )
                    } else {
                        pendingKey
                    }

                    if (derivedKey != null) {
                        app.securityManager.saveDeviceKey(event.deviceId, event.deviceName, derivedKey)
                        currentPeerId = event.deviceId
                        currentPeerKey = app.securityManager.getDeviceKey(event.deviceId)
                        pendingKey = null
                        pendingLocalEcKeyPair = null
                        _incomingEvents.tryEmit(NetPacket.Ping)
                        updateStatus(ConnectionStatus.Handshaking(event.deviceName, isAuthorized = true))
                        sentNonce = app.securityManager.generateNonce()
                        sendEventInternal(NetPacket.AuthChallenge(app.effectiveDeviceId, Build.MODEL, sentNonce!!))
                    } else {
                        Log.e("SyncEngine", "PairingResponse accepted but derived key is null!")
                    }
                } else {
                    pendingKey = null
                    pendingLocalEcKeyPair = null
                    isPairingUserInitiated = false
                    val peerName = (connectionStatus.value as? ConnectionStatus.Handshaking)?.peer ?: event.deviceName
                    updateStatus(ConnectionStatus.Handshaking(peerName, isAuthorized = false, pin = null))
                    app.syncController.onProtocolEvent("Pairing was declined by ${event.deviceName}.")
                }
                _incomingEvents.tryEmit(event)
            }
            is NetPacket.Deauthorize -> {
                val id = currentPeerId
                if (id != null) {
                    val name = app.securityManager.getDeviceName(id)
                    app.securityManager.removeDevice(id)
                    withContext(Dispatchers.Main) {
                        app.syncController.onPeerRemovedUs(name)
                        _incomingEvents.emit(NetPacket.Ping)
                        if (app.securityManager.getAuthorizedDevices().isEmpty()) {
                            app.connectionManager.stop()
                        }
                    }
                }
                disconnect()
            }
            is NetPacket.SyncSettings -> {
                currentPeerId?.let { id ->
                    app.securityManager.setPeerSyncEnabled(id, event.isEnabled)
                    withContext(Dispatchers.Main) { _incomingEvents.emit(event) }
                }
            }
            is NetPacket.SecureWrapper -> {
                val key = currentPeerKey
                if (key != null && isPeerVerified && isMeVerified) {
                    try {
                        val decryptedBytes = app.securityManager.decrypt(event.data, key)
                        val innerEvent = protobuf.decodeFromByteArray<NetPacket>(decryptedBytes)
                        if (innerEvent is NetPacket.SyncSettings) {
                            handleIncomingEvent(innerEvent)
                        } else {
                            withContext(Dispatchers.Main) {
                                _incomingEvents.emit(innerEvent)
                            }
                        }
                    } catch (_: Exception) {
                        sendEventInternal(NetPacket.NotAuthorized(app.effectiveDeviceId))
                    }
                } else {
                    sendEventInternal(NetPacket.NotAuthorized(app.effectiveDeviceId))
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
                sendEvent(NetPacket.SyncSettings(selfInfo.isSyncEnabled))
            }

            updateStatus(ConnectionStatus.Connected(peerId, deviceName))
            
            sendEvent(NetPacket.RequestAll)
        }
    }

    fun acceptPairing(request: NetPacket.PairingRequest) {
        scope.launch {
            isPairingUserInitiated = true
            val remotePubKeyBytes = Base64.decode(request.publicKey, Base64.NO_WRAP)
            val localKeyPair = pendingLocalEcKeyPair ?: app.securityManager.generateEcKeyPair().also {
                pendingLocalEcKeyPair = it
            }

            val derivedAesKey = pendingKey ?: app.securityManager.deriveEcdhSharedKey(
                localPrivateKey = localKeyPair.private,
                remotePublicKeyBytes = remotePubKeyBytes,
                deviceIdA = app.effectiveDeviceId,
                deviceIdB = request.deviceId
            )

            app.securityManager.saveDeviceKey(request.deviceId, request.deviceName, derivedAesKey)
            currentPeerId = request.deviceId
            currentPeerKey = app.securityManager.getDeviceKey(request.deviceId)
            pendingKey = null

            val localPubKeyBytes = localKeyPair.public.encoded
            val localPubKeyStr = Base64.encodeToString(localPubKeyBytes, Base64.NO_WRAP)
            pendingLocalEcKeyPair = null

            updateStatus(ConnectionStatus.Handshaking(request.deviceName, isAuthorized = true))
            sendEventInternal(NetPacket.PairingResponse(accepted = true, deviceId = app.effectiveDeviceId, deviceName = Build.MODEL, publicKey = localPubKeyStr))
            sentNonce = app.securityManager.generateNonce()
            sendEventInternal(NetPacket.AuthChallenge(app.effectiveDeviceId, Build.MODEL, sentNonce!!))
        }
    }

    fun declinePairing() {
        scope.launch {
            sendEventInternal(NetPacket.PairingResponse(accepted = false, deviceId = app.effectiveDeviceId, deviceName = Build.MODEL))
            pendingKey = null
            pendingLocalEcKeyPair = null
            isPairingUserInitiated = false
            val peerName = (connectionStatus.value as? ConnectionStatus.PairingRequested)?.request?.deviceName
                ?: (connectionStatus.value as? ConnectionStatus.Handshaking)?.peer
                ?: "Peer Device"
            updateStatus(ConnectionStatus.Handshaking(peerName, isAuthorized = false, pin = null))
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

            isPairingUserInitiated = true

            val ecKeyPair = app.securityManager.generateEcKeyPair()
            pendingLocalEcKeyPair = ecKeyPair
            val localPubKeyBytes = ecKeyPair.public.encoded
            val localPubKeyStr = Base64.encodeToString(localPubKeyBytes, Base64.NO_WRAP)

            val current = connectionStatus.value
            val peer = (current as? ConnectionStatus.Handshaking)?.peer
                ?: (current as? ConnectionStatus.PairingRequested)?.request?.deviceName
                ?: "Peer Device"
            updateStatus(ConnectionStatus.Handshaking(peer, isAuthorized = false, pin = null))

            sendEventInternal(NetPacket.PairingRequest(app.effectiveDeviceId, Build.MODEL, localPubKeyStr))
        }
    }

    fun sendDeauthorize() {
        sendEventInternal(NetPacket.Deauthorize)
    }

    fun sendEvent(event: NetPacket) {
        val key = currentPeerKey
        val isFullConnected = isPeerVerified && isMeVerified
        val isProtocolEvent = isProtocolEvent(event)

        if (isProtocolEvent) {
            sendEventInternal(event)
        } else if (key != null && isFullConnected) {
            val bytes = protobuf.encodeToByteArray<NetPacket>(event)
            val encrypted = app.securityManager.encrypt(bytes, key)
            sendEventInternal(NetPacket.SecureWrapper(encrypted))
        } else if (!isFullConnected) {
            Log.w("SyncEngine", "Blocked sensitive event before authorization.")
        } else {
            sendEventInternal(event)
        }
    }

    private fun isProtocolEvent(event: NetPacket): Boolean {
        return event is NetPacket.SecureWrapper ||
            event is NetPacket.PairingRequest ||
            event is NetPacket.PairingResponse ||
            event is NetPacket.AuthChallenge ||
            event is NetPacket.AuthResponse ||
            event is NetPacket.Ping ||
            event is NetPacket.Deauthorize ||
            event is NetPacket.NotAuthorized ||
            event is NetPacket.Handshake
    }

    protected fun sendEventInternal(event: NetPacket) {
        val bytes = protobuf.encodeToByteArray<NetPacket>(event)
        sendChannel.trySend(bytes)
    }

    open fun disconnect() {
        val isExplicitPairing = connectionStatus.value is ConnectionStatus.PairingRequested || isPairingUserInitiated
        if (isExplicitPairing && (!isPeerVerified || !isMeVerified) && !isIntentionalDisconnect) {
            scope.launch {
                app.syncController.onProtocolEvent("Pairing failed: Connection lost or handshake failed.")
            }
        }
        isIntentionalDisconnect = true
        pendingKey = null
        pendingLocalEcKeyPair = null
        isPairingUserInitiated = false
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
