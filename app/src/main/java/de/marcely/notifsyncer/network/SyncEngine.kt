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
import io.ktor.network.sockets.toJavaAddress
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.close
import io.ktor.utils.io.readAvailable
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private suspend fun ByteWriteChannel.writeFrame(bytes: ByteArray) {
    writeInt(bytes.size)
    writeFully(bytes, 0, bytes.size)
    flush()
}

private suspend fun ByteReadChannel.readFrame(maxSize: Int): ByteArray? {
    return try {
        readFrameBody(readInt(), maxSize)
    } catch (_: Exception) {
        null
    }
}

private suspend fun ByteReadChannel.readFrameBody(length: Int, maxSize: Int): ByteArray? {
    return try {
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
        private val HANDSHAKE_TIMEOUT = 20.seconds
        /** How often a ping is sent on an idle connection. */
        private val KEEP_ALIVE_INTERVAL = 3.seconds
        /**
         * A connection that received nothing (not even a ping) for this long is considered dead.
         * Without it, a peer that vanished without closing the socket (hotspot off, out of range,
         * phone asleep) stayed "connected" for many minutes until TCP itself gave up.
         *
         * A hotspot can stall for several seconds without dropping its clients, e.g. while the
         * phone running it leaves a Wi-Fi network and its radio changes channel and scans. TCP
         * doubles its retransmit pause (0.2, 0.6, 1.4, 3, 6.2, 12.6 s after the loss), so after a
         * stall of just over 6 s the next data only arrives after 12.6 s: wait a bit longer than that.
         * Both devices need this version: older ones only ping every 30 s and would be dropped.
         */
        private val LIVENESS_TIMEOUT = 14.seconds
        /**
         * An established connection this silent (more than two missed pings) gives way to a new one
         * from the same device: it noticed the loss before us and is reconnecting.
         */
        private const val STALE_AFTER_MS = 7_000L
        /** Upper bound for receiving the body of one frame (up to [MAX_FRAME_SIZE]) once its length arrived. */
        private val FRAME_BODY_TIMEOUT = 120.seconds
        /** Outgoing queue bounds for non-protocol frames (notifications); the newest frame is dropped past either. */
        private const val MAX_QUEUED_FRAMES = 128
        private const val MAX_QUEUED_BYTES = 16L * 1024 * 1024
    }

    /**
     * Everything that belongs to one socket. A connection is replaced as a whole, so a stale
     * socket's read loop, replies and cleanup can only ever touch its own state, never the state
     * of a newer connection to the same or another peer.
     */
    protected class Connection(
        val socket: Socket,
        val out: ByteWriteChannel,
        val inp: ByteReadChannel,
        peerId: String,
        /** [DuplicateSocketPolicy.socketKey] of this socket, the same on both ends. */
        val socketKey: Long = 0L
    ) {
        @Volatile var peerId: String? = peerId
        @Volatile var peerKey: SecretKey? = null
        @Volatile var sentNonce: String? = null
        @Volatile var isPeerVerified = false
        @Volatile var isMeVerified = false
        @Volatile var pendingKey: ByteArray? = null
        @Volatile var pendingLocalEcKeyPair: java.security.KeyPair? = null
        /** Optional packets the peer understands, from its Handshake. */
        @Volatile var peerFeatures: Set<String> = emptySet()

        /** The peer's user asked for this connection (from its Handshake). */
        @Volatile var requestedByPeerUser = false

        /** SystemClock.elapsedRealtime() when data last arrived. */
        @Volatile var lastReceivedAt = android.os.SystemClock.elapsedRealtime()
        private val closing = java.util.concurrent.atomic.AtomicBoolean(false)

        /** True for the first caller only: a connection is torn down once. */
        fun beginClose(): Boolean = closing.compareAndSet(false, true)

        val isFullyVerified: Boolean get() = isPeerVerified && isMeVerified

        fun close() {
            try { out.close() } catch (_: Exception) {}
            try { inp.cancel(null) } catch (_: Exception) {}
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private val tieBreakRandom = java.security.SecureRandom()

    private class OutgoingFrame(val connection: Connection, val bytes: ByteArray, val counted: Boolean)

    protected val scope = CoroutineScope(Dispatchers.IO + SupervisorJob() + CoroutineExceptionHandler { _, t ->
        Log.e("SyncEngine", "Uncaught coroutine error", t)
    })
    /** This engine's own ID: the per-engine test ID if one was given (two engines in one process), else the app's. */
    protected open val effectiveDeviceId: String get() = testDeviceId ?: app.effectiveDeviceId

    private val _connectionStatus = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Idle)
    val connectionStatus = _connectionStatus.asStateFlow()

    // Roomy: dropping the oldest loses notification packets, e.g. the burst of the full sync after
    // connecting while the receive pipeline is still busy rendering the first ones.
    private val _incomingEvents = MutableSharedFlow<NetPacket>(
        extraBufferCapacity = 1024,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val incomingEvents = _incomingEvents.asSharedFlow()

    private val _connectedPeers = MutableStateFlow<Set<String>>(emptySet())
    val connectedPeers = _connectedPeers.asStateFlow()

    /** The active connection, or null. Only replaced under the engine's monitor. */
    @Volatile protected var connection: Connection? = null

    val currentPeerId: String? get() = connection?.peerId

    /** Whether the connected, verified peer understands the optional packets of [feature]. */
    fun peerSupports(feature: String): Boolean {
        val c = connection ?: return false
        return c.isFullyVerified && feature in c.peerFeatures
    }

    @Volatile protected open var isPairingDiscoveryActive = false
    /** Whether connections made now were asked for by the user. */
    protected open val isConnectingByUser: Boolean get() = false
    /** Engine-level: the user started or accepted a pairing (also admits unknown peers). */
    @Volatile protected var isPairingUserInitiated = false

    private val sendChannel = Channel<OutgoingFrame>(Channel.UNLIMITED)
    private val queuedFrames = AtomicInteger(0)
    private val queuedBytes = AtomicLong(0)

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
            for (frame in sendChannel) {
                releaseQueued(frame)
                try {
                    if (!frame.connection.socket.isClosed) {
                        frame.connection.out.writeFrame(frame.bytes)
                    }
                } catch (e: Exception) {
                    Log.e("SyncEngine", "Send failed", e)
                }
            }
        }
    }

    private fun releaseQueued(frame: OutgoingFrame) {
        if (frame.counted) {
            queuedFrames.decrementAndGet()
            queuedBytes.addAndGet(-frame.bytes.size.toLong())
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

    /**
     * Drops the active connection if the local address it runs over no longer exists (Wi-Fi
     * left, hotspot switched off). Such a socket is dead but would otherwise only be noticed by
     * the liveness timeout, so the UI kept showing the device as connected for a while.
     */
    fun dropIfNetworkGone() {
        val c = connection ?: return
        val local = try {
            (c.socket.localAddress.toJavaAddress() as? java.net.InetSocketAddress)?.address?.hostAddress
        } catch (_: Exception) {
            null
        }?.removePrefix("::ffff:") ?: return
        if (local == "0.0.0.0" || local == "::" || app.nsdManagerHelper.isOwnAddress(local, ifUnknown = true)) return
        Log.d("SyncEngine", "Local address $local of the connection to ${c.peerId} is gone, dropping it")
        disconnect(c)
    }

    /** Returns the new connection if this socket may be used, or null if it was rejected (and closed). */
    @Synchronized
    private fun acquireSocketForPeer(
        socket: Socket,
        out: ByteWriteChannel,
        inp: ByteReadChannel,
        peerDeviceId: String,
        isIncoming: Boolean,
        socketKey: Long
    ): Connection? {
        fun reject(): Connection? {
            try { out.close() } catch (_: Exception) {}
            try { inp.cancel(null) } catch (_: Exception) {}
            try { socket.close() } catch (_: Exception) {}
            return null
        }

        val active = connection
        if (active != null && !active.socket.isClosed) {
            val activePeer = active.peerId
            val silentMs = android.os.SystemClock.elapsedRealtime() - active.lastReceivedAt
            if (active.isFullyVerified && activePeer == peerDeviceId && silentMs > STALE_AFTER_MS) {
                Log.d("SyncEngine", "Replacing silent connection ($silentMs ms) to $peerDeviceId with its new one")
                active.beginClose()
                active.close()
            } else if (active.isFullyVerified) {
                Log.d("SyncEngine", "Rejecting connection from $peerDeviceId: active verified connection already established with $activePeer")
                return reject()
            } else if (activePeer == peerDeviceId) {
                val newWins = DuplicateSocketPolicy.newSocketWins(
                    effectiveDeviceId, peerDeviceId, active.socketKey, socketKey, isIncoming
                )
                return if (newWins) {
                    Log.d("SyncEngine", "Replacing pending socket with higher-priority socket (isIncoming=$isIncoming) for peer $peerDeviceId")
                    val replacement = Connection(socket, out, inp, peerDeviceId, socketKey)
                    connection = replacement
                    active.close()
                    replacement
                } else {
                    Log.d("SyncEngine", "Rejecting lower-priority duplicate socket (isIncoming=$isIncoming) for peer $peerDeviceId")
                    reject()
                }
            } else {
                Log.w("SyncEngine", "Rejecting connection from $peerDeviceId: active connection already in progress with $activePeer")
                return reject()
            }
        }

        // A replaced connection doesn't run its own cleanup anymore. Without this its device
        // would count as connected until the engine restarts.
        active?.peerId?.let { old -> _connectedPeers.update { it - old } }

        // Frames still queued for an earlier connection are useless now.
        while (true) {
            val frame = sendChannel.tryReceive().getOrNull() ?: break
            releaseQueued(frame)
        }

        return Connection(socket, out, inp, peerDeviceId, socketKey).also { connection = it }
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
        var conn: Connection? = null

        try {
            val out = socket.openWriteChannel(autoFlush = true)
            val inp = socket.openReadChannel()
            localOut = out
            localIn = inp

            val ourTieBreak = generateSequence { tieBreakRandom.nextLong() }.first { it != 0L }
            val handshakeEvent: NetPacket = NetPacket.Handshake(
                ConnectionManager.PROTOCOL_MAGIC,
                ConnectionManager.PROTOCOL_VERSION,
                effectiveDeviceId,
                Build.MODEL.trim(),
                isProbe = false,
                features = ConnectionManager.SUPPORTED_FEATURES +
                    listOfNotNull(
                        ConnectionManager.FEATURE_PAIRING_OPEN.takeIf { isPairingDiscoveryActive },
                        ConnectionManager.FEATURE_HAS_DRIVEBY_AUTO.takeIf { app.assistantActionsManager.driveByAutoHere() }
                    ),
                userRequested = !isIncoming && isConnectingByUser,
                socketTieBreak = ourTieBreak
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

            if (firstEvent.deviceId == effectiveDeviceId) {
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
            if (remotePeerId in app.connectionManager.userClosedPeers) {
                Log.d("SyncEngine", "Not connecting to $remotePeerId: closed by the user")
                return
            }
            val isAuthorized = app.securityManager.isDeviceAuthorized(remotePeerId)
            val isPairingActive = isPairingDiscoveryActive || isPairingUserInitiated ||
                    connectionStatus.value is ConnectionStatus.PairingRequested ||
                    connectionStatus.value is ConnectionStatus.Handshaking

            if (!isAuthorized && !isPairingActive) {
                Log.w("SyncEngine", "Rejecting connection from unauthorized peer $remotePeerId (${firstEvent.deviceName})")
                return
            }

            // Pairing is always the user's doing, so it isn't filtered.
            val isPairingByUser = isPairingDiscoveryActive || isPairingUserInitiated ||
                    connectionStatus.value is ConnectionStatus.PairingRequested
            val requestedByPeerUser = isIncoming && firstEvent.userRequested
            if (isAuthorized && !isPairingByUser && !requestedByPeerUser &&
                app.connectionManager.isLeftOutByHotspot(remotePeerId)) {
                Log.d("SyncEngine", "Not connecting to $remotePeerId: not on the Hotspot Detection list")
                return
            }

            val resolvedPeerName = peerName ?: firstEvent.deviceName

            val acquired = acquireSocketForPeer(
                socket, out, inp, remotePeerId, isIncoming,
                DuplicateSocketPolicy.socketKey(ourTieBreak, firstEvent.socketTieBreak)
            ) ?: return
            conn = acquired
            acquired.peerFeatures = firstEvent.features.toSet()
            acquired.requestedByPeerUser = requestedByPeerUser

            val nonce = app.securityManager.generateNonce()
            acquired.sentNonce = nonce

            val key = app.securityManager.getDeviceKey(remotePeerId)
            if (key != null) {
                acquired.peerKey = key
                updateStatus(ConnectionStatus.Handshaking(resolvedPeerName, isAuthorized = true))
                sendEventInternal(NetPacket.AuthChallenge(effectiveDeviceId, Build.MODEL.trim(), nonce), acquired)
            } else {
                acquired.peerKey = null
                updateStatus(ConnectionStatus.Handshaking(resolvedPeerName, isAuthorized = false, pin = null))
                onConnected?.invoke()
            }

            startKeepAlive()

            val ctx = currentCoroutineContext()
            while (ctx.isActive) {
                val maxSize = if (acquired.isPeerVerified) MAX_FRAME_SIZE else PRE_AUTH_MAX_FRAME_SIZE
                val bytes = withContext(Dispatchers.IO) {
                    // The peer pings every few seconds: silence this long means it is gone.
                    val length = try {
                        withTimeoutOrNull(LIVENESS_TIMEOUT) { inp.readInt() }?.also {
                            acquired.lastReceivedAt = android.os.SystemClock.elapsedRealtime()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (length == null) {
                        if (connection === acquired && !isIntentionalDisconnect) {
                            Log.w("SyncEngine", "No data from ${acquired.peerId} for $LIVENESS_TIMEOUT, dropping the connection")
                        }
                        return@withContext null
                    }
                    withTimeoutOrNull(FRAME_BODY_TIMEOUT) { inp.readFrameBodyWhileAlive(length, maxSize, acquired) }
                } ?: break

                try {
                    val event = protobuf.decodeFromByteArray<NetPacket>(bytes)
                    if (event !is NetPacket.Ping) handleIncomingEvent(acquired, event)
                } catch (e: Exception) {
                    Log.w("SyncEngine", "Failed to decode event", e)
                }
            }
        } catch (e: Exception) {
            if (!isIntentionalDisconnect) Log.e("SyncEngine", "Receive error", e)
        } finally {
            val c = conn
            if (c != null && connection === c) {
                disconnect(c)
            } else {
                try { localOut?.close() } catch (_: Exception) {}
                try { localIn?.cancel(null) } catch (_: Exception) {}
                try { socket.close() } catch (_: Exception) {}
            }
        }
    }

    /**
     * Reads a frame body, giving up once no more of it arrives for [LIVENESS_TIMEOUT]: a peer that
     * vanishes in the middle of a large frame must not stay "connected" until [FRAME_BODY_TIMEOUT].
     */
    private suspend fun ByteReadChannel.readFrameBodyWhileAlive(length: Int, maxSize: Int, conn: Connection): ByteArray? {
        if (length <= 0 || length > maxSize) return null
        return try {
            val buffer = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val read = withTimeoutOrNull(LIVENESS_TIMEOUT) { readAvailable(buffer, offset, length - offset) } ?: return null
                if (read < 0) return null
                if (read > 0) conn.lastReceivedAt = android.os.SystemClock.elapsedRealtime()
                offset += read
            }
            buffer
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    protected fun startKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive) {
                delay(KEEP_ALIVE_INTERVAL)
                val c = connection
                if (c != null && !c.socket.isClosed) {
                    sendEventInternal(NetPacket.Ping, c)
                }
            }
        }
    }

    protected open suspend fun handleIncomingEvent(conn: Connection, event: NetPacket) {
        when (event) {
            is NetPacket.AuthChallenge -> {
                if (event.deviceId == effectiveDeviceId) {
                    disconnect(conn)
                    return
                }
                conn.peerId = event.deviceId
                val key = conn.peerKey ?: app.securityManager.getDeviceKey(event.deviceId)
                if (key != null) {
                    conn.peerKey = key
                    val signature = app.securityManager.signNonce(event.nonce, key)
                    sendEventInternal(NetPacket.AuthResponse(effectiveDeviceId, signature), conn)
                    conn.isMeVerified = true
                    checkFullConnected(conn)
                } else {
                    Log.w("SyncEngine", "Received AuthChallenge from unauthorized device ${event.deviceId}")
                    sendEventInternal(NetPacket.NotAuthorized(effectiveDeviceId), conn)
                }
            }
            is NetPacket.AuthResponse -> {
                val key = conn.peerKey ?: app.securityManager.getDeviceKey(event.deviceId)
                val nonce = conn.sentNonce
                conn.sentNonce = null // Consume nonce immediately to prevent replay
                if (key != null && nonce != null) {
                    val expectedSig = app.securityManager.signNonce(nonce, key)
                    val sigBytes = event.signature.toByteArray(Charsets.UTF_8)
                    val expectedBytes = expectedSig.toByteArray(Charsets.UTF_8)
                    if (java.security.MessageDigest.isEqual(sigBytes, expectedBytes)) {
                        conn.peerId = event.deviceId
                        conn.peerKey = key
                        conn.isPeerVerified = true
                        checkFullConnected(conn)
                    } else {
                        Log.w("SyncEngine", "Invalid auth response signature from ${event.deviceId}")
                        sendEventInternal(NetPacket.NotAuthorized(effectiveDeviceId), conn)
                        disconnect(conn)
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
                disconnect(conn)
            }
            is NetPacket.PairingRequest -> {
                val remotePubKeyBytes = Base64.decode(event.publicKey, Base64.NO_WRAP)
                conn.peerId = event.deviceId

                val localKeyPair = conn.pendingLocalEcKeyPair ?: app.securityManager.generateEcKeyPair().also {
                    conn.pendingLocalEcKeyPair = it
                }

                val derivedAesKey = app.securityManager.deriveEcdhSharedKey(
                    localPrivateKey = localKeyPair.private,
                    remotePublicKeyBytes = remotePubKeyBytes,
                    deviceIdA = effectiveDeviceId,
                    deviceIdB = event.deviceId
                )
                conn.pendingKey = derivedAesKey

                val pin = app.securityManager.computePin(derivedAesKey)
                updateStatus(ConnectionStatus.PairingRequested(event, pin))
                // Let the initiator show the same PIN while the user here compares it.
                val localPubKeyStr = Base64.encodeToString(localKeyPair.public.encoded, Base64.NO_WRAP)
                sendEventInternal(NetPacket.PairingKey(effectiveDeviceId, Build.MODEL.trim(), localPubKeyStr), conn)
            }
            is NetPacket.PairingKey -> {
                val localKeyPair = conn.pendingLocalEcKeyPair
                if (localKeyPair == null) {
                    Log.w("SyncEngine", "PairingKey received without a pending pairing request")
                    return
                }
                val derivedKey = app.securityManager.deriveEcdhSharedKey(
                    localPrivateKey = localKeyPair.private,
                    remotePublicKeyBytes = Base64.decode(event.publicKey, Base64.NO_WRAP),
                    deviceIdA = effectiveDeviceId,
                    deviceIdB = event.deviceId
                )
                conn.pendingKey = derivedKey
                val pin = app.securityManager.computePin(derivedKey)
                updateStatus(ConnectionStatus.Handshaking(event.deviceName, isAuthorized = false, pin = pin))
            }
            is NetPacket.PairingResponse -> {
                if (event.accepted) {
                    val remotePubKeyStr = event.publicKey
                    val localKeyPair = conn.pendingLocalEcKeyPair
                    val derivedKey = if (remotePubKeyStr != null && localKeyPair != null) {
                        val remotePubKeyBytes = Base64.decode(remotePubKeyStr, Base64.NO_WRAP)
                        app.securityManager.deriveEcdhSharedKey(
                            localPrivateKey = localKeyPair.private,
                            remotePublicKeyBytes = remotePubKeyBytes,
                            deviceIdA = effectiveDeviceId,
                            deviceIdB = event.deviceId
                        )
                    } else {
                        conn.pendingKey
                    }

                    if (derivedKey != null) {
                        app.securityManager.saveDeviceKey(event.deviceId, event.deviceName, derivedKey)
                        conn.peerId = event.deviceId
                        conn.peerKey = app.securityManager.getDeviceKey(event.deviceId)
                        conn.pendingKey = null
                        conn.pendingLocalEcKeyPair = null
                        _incomingEvents.tryEmit(NetPacket.Ping)
                        updateStatus(ConnectionStatus.Handshaking(event.deviceName, isAuthorized = true))
                        val nonce = app.securityManager.generateNonce()
                        conn.sentNonce = nonce
                        sendEventInternal(NetPacket.AuthChallenge(effectiveDeviceId, Build.MODEL.trim(), nonce), conn)
                    } else {
                        Log.e("SyncEngine", "PairingResponse accepted but derived key is null!")
                    }
                } else {
                    conn.pendingKey = null
                    conn.pendingLocalEcKeyPair = null
                    isPairingUserInitiated = false
                    val peerName = (connectionStatus.value as? ConnectionStatus.Handshaking)?.peer ?: event.deviceName
                    updateStatus(ConnectionStatus.Handshaking(peerName, isAuthorized = false, pin = null))
                    app.syncController.onProtocolEvent("Pairing was declined by ${event.deviceName}.")
                }
                _incomingEvents.tryEmit(event)
            }
            is NetPacket.Deauthorize -> {
                val id = conn.peerId
                if (id != null) {
                    val name = app.securityManager.getDeviceName(id)
                    app.securityManager.removeDevice(id)
                    withContext(Dispatchers.Main) {
                        app.syncController.onPeerRemovedUs(name)
                    }
                    _incomingEvents.tryEmit(NetPacket.Ping)
                    if (app.securityManager.getAuthorizedDevices().isEmpty()) {
                        // stop() cancels this engine's scope, i.e. the coroutine running this
                        // handler; post it so the disconnect below still runs first.
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            app.connectionManager.stop()
                        }
                    }
                }
                disconnect(conn)
            }
            is NetPacket.SyncSettings -> {
                if (conn.isFullyVerified) {
                    conn.peerId?.let { id ->
                        app.securityManager.setPeerSyncEnabled(id, event.isEnabled)
                        _incomingEvents.tryEmit(event)
                    }
                } else {
                    Log.w("SyncEngine", "Rejected unencrypted SyncSettings before authorization.")
                }
            }
            is NetPacket.SecureWrapper -> {
                val key = conn.peerKey
                if (key != null && conn.isFullyVerified) {
                    // Only a payload that doesn't decrypt says something about the key.
                    val decryptedBytes = try {
                        app.securityManager.decrypt(event.data, key)
                    } catch (e: Exception) {
                        Log.w("SyncEngine", "Decryption failed", e)
                        sendEventInternal(NetPacket.NotAuthorized(effectiveDeviceId), conn)
                        return
                    }
                    // One that can't be read is dropped; the connection stays.
                    try {
                        val innerEvent = protobuf.decodeFromByteArray<NetPacket>(decryptedBytes)
                        if (innerEvent is NetPacket.SyncSettings) {
                            conn.peerId?.let { id ->
                                app.securityManager.setPeerSyncEnabled(id, innerEvent.isEnabled)
                                _incomingEvents.tryEmit(innerEvent)
                            }
                        } else {
                            _incomingEvents.tryEmit(innerEvent)
                        }
                    } catch (e: Exception) {
                        Log.w("SyncEngine", "Failed to read a decrypted event", e)
                    }
                } else {
                    sendEventInternal(NetPacket.NotAuthorized(effectiveDeviceId), conn)
                }
            }
            else -> { }
        }
    }

    private suspend fun checkFullConnected(conn: Connection) {
        if (!conn.isFullyVerified || connection !== conn) return
        val peerId = conn.peerId ?: return
        val deviceName = app.securityManager.getDeviceName(peerId)
        // Only now that it has proven its key: so it can also reconnect after a drop.
        if (conn.requestedByPeerUser) app.connectionManager.userRequestedPeers.add(peerId)
        // Together with the check: a connection that ends right now must not be added after its
        // cleanup, or the device would show as connected forever.
        synchronized(this) {
            if (connection !== conn) return
            _connectedPeers.update { it + peerId }
        }

        val devices = app.securityManager.getAuthorizedDevices()
        val selfInfo = devices.find { it.id == peerId }
        if (selfInfo != null) {
            sendEvent(NetPacket.SyncSettings(selfInfo.isSyncEnabled), conn)
        }

        synchronized(this) {
            if (connection !== conn) return
            updateStatus(ConnectionStatus.Connected(peerId, deviceName))
        }

        sendEvent(NetPacket.RequestAll, conn)
    }

    fun acceptPairing(request: NetPacket.PairingRequest) {
        scope.launch {
            val conn = connection ?: return@launch
            isPairingUserInitiated = true
            val remotePubKeyBytes = Base64.decode(request.publicKey, Base64.NO_WRAP)
            val localKeyPair = conn.pendingLocalEcKeyPair ?: app.securityManager.generateEcKeyPair().also {
                conn.pendingLocalEcKeyPair = it
            }

            val derivedAesKey = conn.pendingKey ?: app.securityManager.deriveEcdhSharedKey(
                localPrivateKey = localKeyPair.private,
                remotePublicKeyBytes = remotePubKeyBytes,
                deviceIdA = effectiveDeviceId,
                deviceIdB = request.deviceId
            )

            app.securityManager.saveDeviceKey(request.deviceId, request.deviceName, derivedAesKey)
            conn.peerId = request.deviceId
            conn.peerKey = app.securityManager.getDeviceKey(request.deviceId)
            conn.pendingKey = null

            val localPubKeyBytes = localKeyPair.public.encoded
            val localPubKeyStr = Base64.encodeToString(localPubKeyBytes, Base64.NO_WRAP)
            conn.pendingLocalEcKeyPair = null

            updateStatus(ConnectionStatus.Handshaking(request.deviceName, isAuthorized = true))
            sendEventInternal(NetPacket.PairingResponse(accepted = true, deviceId = effectiveDeviceId, deviceName = Build.MODEL.trim(), publicKey = localPubKeyStr), conn)
            val nonce = app.securityManager.generateNonce()
            conn.sentNonce = nonce
            sendEventInternal(NetPacket.AuthChallenge(effectiveDeviceId, Build.MODEL.trim(), nonce), conn)
        }
    }

    fun declinePairing() {
        scope.launch {
            val conn = connection
            sendEventInternal(NetPacket.PairingResponse(accepted = false, deviceId = effectiveDeviceId, deviceName = Build.MODEL.trim()), conn)
            conn?.pendingKey = null
            conn?.pendingLocalEcKeyPair = null
            isPairingUserInitiated = false
            val peerName = (connectionStatus.value as? ConnectionStatus.PairingRequested)?.request?.deviceName
                ?: (connectionStatus.value as? ConnectionStatus.Handshaking)?.peer
                ?: "Peer Device"
            updateStatus(ConnectionStatus.Handshaking(peerName, isAuthorized = false, pin = null))
            delay(300.milliseconds)
            disconnect(conn)
        }
    }

    fun initiatePairing() {
        scope.launch {
            val conn = connection
            val peerId = conn?.peerId
            if (peerId != null && app.securityManager.isDeviceAuthorized(peerId)) {
                Log.d("SyncEngine", "Device $peerId is already authorized, skipping pairing initiation.")
                return@launch
            }

            isPairingUserInitiated = true

            val ecKeyPair = app.securityManager.generateEcKeyPair()
            conn?.pendingLocalEcKeyPair = ecKeyPair
            val localPubKeyBytes = ecKeyPair.public.encoded
            val localPubKeyStr = Base64.encodeToString(localPubKeyBytes, Base64.NO_WRAP)

            val current = connectionStatus.value
            val peer = (current as? ConnectionStatus.Handshaking)?.peer
                ?: (current as? ConnectionStatus.PairingRequested)?.request?.deviceName
                ?: "Peer Device"
            updateStatus(ConnectionStatus.Handshaking(peer, isAuthorized = false, pin = null))

            sendEventInternal(NetPacket.PairingRequest(effectiveDeviceId, Build.MODEL.trim(), localPubKeyStr), conn)
        }
    }

    fun sendDeauthorize() {
        sendEventInternal(NetPacket.Deauthorize, connection)
    }

    /**
     * Queues [event] for the active connection. False if it was dropped (no verified connection,
     * queue full, too large): the caller must not count it as delivered.
     */
    fun sendEvent(event: NetPacket): Boolean = sendEvent(event, connection)

    private fun sendEvent(event: NetPacket, conn: Connection?): Boolean {
        val key = conn?.peerKey
        val isFullConnected = conn?.isFullyVerified == true
        val isProtocolEvent = event.isProtocolEvent()

        return if (isProtocolEvent) {
            sendEventInternal(event, conn)
        } else if (key != null && isFullConnected) {
            val bytes = encodeLeavingOutBroken(event) { protobuf.encodeToByteArray<NetPacket>(it) }
            // Encryption adds a little overhead; checking here avoids encrypting something that
            // sendEventInternal would drop anyway.
            if (bytes.size > MAX_FRAME_SIZE) {
                Log.w("SyncEngine", "Dropping oversized ${event::class.simpleName} (${bytes.size} bytes)")
                return false
            }
            val encrypted = app.securityManager.encrypt(bytes, key)
            sendEventInternal(NetPacket.SecureWrapper(encrypted), conn)
        } else if (!isFullConnected) {
            Log.w("SyncEngine", "Blocked sensitive event before authorization.")
            false
        } else {
            sendEventInternal(event, conn)
        }
    }

    /**
     * Queues [event] for [conn]; frames for a connection that has since closed are skipped by the
     * writer. False if it wasn't queued.
     */
    private fun sendEventInternal(event: NetPacket, conn: Connection?): Boolean {
        if (conn == null) return false
        val bytes = protobuf.encodeToByteArray<NetPacket>(event)
        // The receiver treats a frame above MAX_FRAME_SIZE as a broken stream and disconnects, so
        // sending one would cause a reconnect loop. Drop it instead.
        if (bytes.size > MAX_FRAME_SIZE) {
            Log.w("SyncEngine", "Dropping oversized ${event::class.simpleName} frame (${bytes.size} bytes)")
            return false
        }

        // Handshake/auth/pairing frames are tiny and must never be dropped. Everything else
        // (notification payloads, wrapped in SecureWrapper) is bounded by count and total bytes so
        // a slow link can't make the queue grow without limit.
        val counted = !event.isProtocolEvent()
        if (counted) {
            if (queuedFrames.get() >= MAX_QUEUED_FRAMES || queuedBytes.get() + bytes.size > MAX_QUEUED_BYTES) {
                Log.w("SyncEngine", "Send queue full (${queuedFrames.get()} frames, ${queuedBytes.get()} bytes), dropping ${event::class.simpleName}")
                return false
            }
            queuedFrames.incrementAndGet()
            queuedBytes.addAndGet(bytes.size.toLong())
        }
        val frame = OutgoingFrame(conn, bytes, counted)
        if (sendChannel.trySend(frame).isFailure) {
            releaseQueued(frame)
            return false
        }
        return true
    }

    /** Disconnects the active connection. */
    open fun disconnect() = disconnect(connection)

    /**
     * Tears down [conn]. Shared engine state is only reset if [conn] is still the active
     * connection, so a delayed cleanup of a stale socket can't wipe out a newer connection.
     */
    protected fun disconnect(conn: Connection?) {
        // E.g. the network check and the read loop both notice the same loss: the first one counts.
        if (conn != null && !conn.beginClose()) return
        val wasIntentional = isIntentionalDisconnect || stopped
        val wasVerified = conn?.isFullyVerified == true
        val peerToClear = conn?.peerId

        // Right away, not only after the socket was closed: the UI must not show the device as
        // connected meanwhile. All under the monitor, so it can't hit a connection acquired next.
        val cleared = synchronized(this) {
            if (connection === conn) {
                connection = null
                if (peerToClear != null) _connectedPeers.update { it - peerToClear }
                val isExplicitPairing = connectionStatus.value is ConnectionStatus.PairingRequested || isPairingUserInitiated
                if (isExplicitPairing && !wasVerified && !isIntentionalDisconnect) {
                    scope.launch {
                        app.syncController.onProtocolEvent("Pairing failed: Connection lost or handshake failed.")
                    }
                }
                isPairingUserInitiated = false
                keepAliveJob?.cancel()
                onDisconnected()
                true
            } else false
        }
        conn?.pendingKey = null
        conn?.pendingLocalEcKeyPair = null
        conn?.sentNonce = null

        scope.launch {
            try {
                withContext(Dispatchers.IO) { conn?.close() }
            } catch (_: Exception) {
            }
            if (cleared && peerToClear != null) onPeerLost(peerToClear, wasVerified, wasIntentional)
            delay(500.milliseconds)
            // What couldn't be flushed by now never will be; frees a writer stuck on it.
            try { conn?.out?.cancel(java.io.IOException("Connection closed")) } catch (_: Exception) {}
        }
    }

    protected abstract fun onDisconnected()

    /** The connection to [peerId] ended; [intentional] if we closed it ourselves (or the engine stopped). */
    protected open fun onPeerLost(peerId: String, wasVerified: Boolean, intentional: Boolean) {}
}
