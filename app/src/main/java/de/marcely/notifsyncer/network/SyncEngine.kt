package de.marcely.notifsyncer.network

import android.os.Build
import android.util.Base64
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.network.serializers.ImplSerializersModule
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.isClosed
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.close
import io.ktor.utils.io.readFully
import io.ktor.utils.io.readInt
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writeInt
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import javax.crypto.SecretKey
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private suspend fun ByteWriteChannel.writeFrame(bytes: ByteArray) {
    writeInt(bytes.size)
    writeFully(bytes, 0, bytes.size)
    flush()
}

private suspend fun ByteReadChannel.readFrame(maxSize: Int): ByteArray? {
    return try {
        val length = readInt()
        if (length <= 0 || length > maxSize) return null
        val buffer = ByteArray(length)
        readFully(buffer, 0, length)
        buffer
    } catch (_: Exception) {
        null
    }
}

@OptIn(ExperimentalSerializationApi::class)
abstract class SyncEngine(protected val app: MessengerApp, private val testDeviceId: String? = null) {
    companion object {
        const val MAX_FRAME_SIZE = 10 * 1024 * 1024
        /** Frames from a peer that hasn't proven its key yet are only handshake/pairing packets, all tiny. */
        const val PRE_AUTH_MAX_FRAME_SIZE = 64 * 1024
        private val HANDSHAKE_TIMEOUT = 10.seconds
    }

    protected val scope = CoroutineScope(Dispatchers.IO + SupervisorJob() + CoroutineExceptionHandler { _, t ->
        Log.e("SyncEngine", "Uncaught coroutine error", t)
    })
    protected open val effectiveDeviceId: String get() = app.testDeviceId ?: app.deviceId
    
    private val _connectionStatus = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Idle)
    val connectionStatus = _connectionStatus.asStateFlow()

    private val _incomingEvents = MutableSharedFlow<NetPacket>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val incomingEvents = _incomingEvents.asSharedFlow()

    private val _connectedPeers = MutableStateFlow<Set<String>>(emptySet())
    val connectedPeers = _connectedPeers.asStateFlow()

    @Volatile protected var clientSocket: Socket? = null
    @Volatile protected var writeChannel: ByteWriteChannel? = null
    @Volatile protected var readChannel: ByteReadChannel? = null

    @Volatile
    var currentPeerId: String? = null
        protected set
    @Volatile protected var currentPeerKey: SecretKey? = null
    @Volatile protected var pendingKey: ByteArray? = null
    @Volatile protected var pendingLocalEcKeyPair: java.security.KeyPair? = null
    @Volatile protected open var isPairingDiscoveryActive = false
    @Volatile protected var isPairingUserInitiated = false

    @Volatile protected var sentNonce: String? = null
    @Volatile protected var isPeerVerified = false
    @Volatile protected var isMeVerified = false

    protected val sendChannel = Channel<ByteArray>(
        capacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    @Volatile protected var isIntentionalDisconnect = false
    /** Set only when the whole engine is stopped; unlike [isIntentionalDisconnect] it is never reset by a per-connection cooldown. */
    @Volatile protected var stopped = false
    private var keepAliveJob: Job? = null

    protected val protobuf = ProtoBuf {
        serializersModule = ImplSerializersModule.construct(app)
        encodeDefaults = false
    }

    init {
        scope.launch {
            for (bytes in sendChannel) {
                try {
                    writeChannel?.writeFrame(bytes)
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
        keepAliveJob?.cancel()
        scope.cancel()
    }

    fun updateStatus(status: ConnectionStatus) {
        _connectionStatus.value = status
    }

    @Synchronized
    protected fun acquireSocketForPeer(
        socket: Socket,
        out: ByteWriteChannel,
        inp: ByteReadChannel,
        peerDeviceId: String,
        isIncoming: Boolean
    ): Boolean {
        val active = clientSocket
        if (active != null && !active.isClosed) {
            val activePeer = currentPeerId
            if (isPeerVerified && isMeVerified) {
                Log.d("SyncEngine", "Rejecting connection from $peerDeviceId: active verified connection already established with $activePeer")
                try { out.close() } catch (_: Exception) {}
                try { inp.cancel(null) } catch (_: Exception) {}
                try { socket.close() } catch (_: Exception) {}
                return false
            }

            if (activePeer == peerDeviceId) {
                val winnerIsIncoming = peerDeviceId > app.effectiveDeviceId
                if (isIncoming == winnerIsIncoming) {
                    Log.d("SyncEngine", "Replacing pending socket with higher-priority socket (isIncoming=$isIncoming) for peer $peerDeviceId")
                    val oldSocket = clientSocket
                    val oldOut = writeChannel
                    val oldIn = readChannel

                    clientSocket = socket
                    writeChannel = out
                    readChannel = inp
                    currentPeerId = peerDeviceId

                    try { oldOut?.close() } catch (_: Exception) {}
                    try { oldIn?.cancel(null) } catch (_: Exception) {}
                    try { oldSocket?.close() } catch (_: Exception) {}
                    return true
                } else {
                    Log.d("SyncEngine", "Rejecting lower-priority duplicate socket (isIncoming=$isIncoming) for peer $peerDeviceId")
                    try { out.close() } catch (_: Exception) {}
                    try { inp.cancel(null) } catch (_: Exception) {}
                    try { socket.close() } catch (_: Exception) {}
                    return false
                }
            } else {
                Log.w("SyncEngine", "Rejecting connection from $peerDeviceId: active connection already in progress with $activePeer")
                try { out.close() } catch (_: Exception) {}
                try { inp.cancel(null) } catch (_: Exception) {}
                try { socket.close() } catch (_: Exception) {}
                return false
            }
        }

        while (sendChannel.tryReceive().isSuccess) {
            // drain channel
        }

        clientSocket = socket
        writeChannel = out
        readChannel = inp
        currentPeerId = peerDeviceId
        return true
    }

    protected suspend fun handleConnection(
        socket: Socket,
        peerName: String? = null,
        isIncoming: Boolean = false,
        targetDeviceId: String? = null,
        onConnected: (() -> Unit)? = null
    ) {
        var localOut: ByteWriteChannel? = null
        var localIn: ByteReadChannel? = null
        var isAcquired = false

        try {
            val out = socket.openWriteChannel(autoFlush = true)
            val inp = socket.openReadChannel()
            localOut = out
            localIn = inp

            val handshakeEvent: NetPacket = NetPacket.Handshake(
                ConnectionManager.PROTOCOL_MAGIC,
                ConnectionManager.PROTOCOL_VERSION,
                app.effectiveDeviceId,
                Build.MODEL,
                isProbe = false
            )
            val ourHandshake = protobuf.encodeToByteArray<NetPacket>(handshakeEvent)
            withContext(Dispatchers.IO) {
                out.writeFrame(ourHandshake)
            }

            // Bounded in time and size: an unauthenticated peer must not be able to park this
            // coroutine forever or make us allocate a large buffer before it even says hello.
            val handshakeBytes = withTimeoutOrNull(HANDSHAKE_TIMEOUT) {
                inp.readFrame(PRE_AUTH_MAX_FRAME_SIZE)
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

            if (firstEvent.isProbe) {
                Log.d("SyncEngine", "Received probe Handshake from ${firstEvent.deviceId} (${firstEvent.deviceName}). Closing probe socket.")
                delay(100.milliseconds)
                return
            }

            val remotePeerId = firstEvent.deviceId
            val isAuthorized = app.securityManager.isDeviceAuthorized(remotePeerId)
            val isPairingActive = isPairingDiscoveryActive || isPairingUserInitiated ||
                    connectionStatus.value is ConnectionStatus.PairingRequested ||
                    connectionStatus.value is ConnectionStatus.Handshaking

            if (!isAuthorized && !isPairingActive) {
                Log.w("SyncEngine", "Rejecting connection from unauthorized peer $remotePeerId (${firstEvent.deviceName})")
                return
            }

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
                onConnected?.invoke()
            }

            startKeepAlive()

            val ctx = currentCoroutineContext()
            while (ctx.isActive) {
                val maxSize = if (isPeerVerified) MAX_FRAME_SIZE else PRE_AUTH_MAX_FRAME_SIZE
                val bytes = withContext(Dispatchers.IO) {
                    inp.readFrame(maxSize)
                } ?: break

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
                try { localIn?.cancel(null) } catch (_: Exception) {}
                try { socket.close() } catch (_: Exception) {}
            }
        }
    }

    protected fun startKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive) {
                delay(30.seconds)
                if (clientSocket?.isClosed == false) {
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
                sentNonce = null // Consume nonce immediately to prevent replay
                if (key != null && nonce != null) {
                    val expectedSig = app.securityManager.signNonce(nonce, key)
                    val sigBytes = event.signature.toByteArray(Charsets.UTF_8)
                    val expectedBytes = expectedSig.toByteArray(Charsets.UTF_8)
                    if (java.security.MessageDigest.isEqual(sigBytes, expectedBytes)) {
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
                Log.w("SyncEngine", "Received NotAuthorized from $name ($id)")
                withContext(Dispatchers.Main) {
                    app.syncController.onProtocolEvent("Authentication failed with $name.")
                }
                _incomingEvents.tryEmit(NetPacket.Ping)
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
                    }
                    _incomingEvents.tryEmit(NetPacket.Ping)
                    if (app.securityManager.getAuthorizedDevices().isEmpty()) {
                        withContext(Dispatchers.Main) {
                            app.connectionManager.stop()
                        }
                    }
                }
                disconnect()
            }
            is NetPacket.SyncSettings -> {
                if (isPeerVerified && isMeVerified) {
                    currentPeerId?.let { id ->
                        app.securityManager.setPeerSyncEnabled(id, event.isEnabled)
                        _incomingEvents.tryEmit(event)
                    }
                } else {
                    Log.w("SyncEngine", "Rejected unencrypted SyncSettings before authorization.")
                }
            }
            is NetPacket.SecureWrapper -> {
                val key = currentPeerKey
                if (key != null && isPeerVerified && isMeVerified) {
                    try {
                        val decryptedBytes = app.securityManager.decrypt(event.data, key)
                        val innerEvent = protobuf.decodeFromByteArray<NetPacket>(decryptedBytes)
                        if (innerEvent is NetPacket.SyncSettings) {
                            currentPeerId?.let { id ->
                                app.securityManager.setPeerSyncEnabled(id, innerEvent.isEnabled)
                                _incomingEvents.tryEmit(innerEvent)
                            }
                        } else {
                            _incomingEvents.tryEmit(innerEvent)
                        }
                    } catch (e: Exception) {
                        Log.w("SyncEngine", "Decryption failed or payload corrupt", e)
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
        val isProtocolEvent = event.isProtocolEvent()

        if (isProtocolEvent) {
            sendEventInternal(event)
        } else if (key != null && isFullConnected) {
            val bytes = protobuf.encodeToByteArray<NetPacket>(event)
            // Encryption adds a little overhead; checking here avoids encrypting something that
            // sendEventInternal would drop anyway.
            if (bytes.size > MAX_FRAME_SIZE) {
                Log.w("SyncEngine", "Dropping oversized ${event::class.simpleName} (${bytes.size} bytes)")
                return
            }
            val encrypted = app.securityManager.encrypt(bytes, key)
            sendEventInternal(NetPacket.SecureWrapper(encrypted))
        } else if (!isFullConnected) {
            Log.w("SyncEngine", "Blocked sensitive event before authorization.")
        } else {
            sendEventInternal(event)
        }
    }

    protected fun sendEventInternal(event: NetPacket) {
        val bytes = protobuf.encodeToByteArray<NetPacket>(event)
        // The receiver treats a frame above MAX_FRAME_SIZE as a broken stream and disconnects, so
        // sending one would cause a reconnect loop. Drop it instead.
        if (bytes.size > MAX_FRAME_SIZE) {
            Log.w("SyncEngine", "Dropping oversized ${event::class.simpleName} frame (${bytes.size} bytes)")
            return
        }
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

        // Snapshot the connection being torn down now, synchronously, so that if a newer
        // connection replaces clientSocket/currentPeerId before this coroutine's finally
        // block runs, we don't wipe the newer connection's state out from under it.
        val socketToClose = clientSocket
        val writeToClose = writeChannel
        val readToClose = readChannel
        val peerToClear = currentPeerId

        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    try { writeToClose?.close() } catch (_: Exception) {}
                    try { readToClose?.cancel(null) } catch (_: Exception) {}
                    socketToClose?.close()
                }
            } catch (_: Exception) {
            } finally {
                if (clientSocket === socketToClose) {
                    writeChannel = null
                    readChannel = null
                    clientSocket = null
                    if (peerToClear != null) {
                        _connectedPeers.update { it - peerToClear }
                    }
                    currentPeerId = null
                    currentPeerKey = null
                    isPeerVerified = false
                    isMeVerified = false
                    onDisconnected()
                }
                delay(500.milliseconds)
                isIntentionalDisconnect = false
            }
        }
    }

    protected abstract fun onDisconnected()
}
