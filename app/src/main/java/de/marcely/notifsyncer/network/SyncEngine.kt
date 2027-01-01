package de.marcely.notifsyncer.network

import android.os.Build
import android.util.Base64
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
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
        /** What encrypting adds to a packet, generously: the wrapper packet's name and fields. */
        private const val WRAPPER_OVERHEAD = 1024
        /**
         * Several sockets to one device are opened at once (it is probed on all its addresses). For
         * this long the tie-break between them holds even if one is logged in already: the other
         * side may not be that far, and would pick by the tie-break, ending up with the other one.
         */
        private const val DUPLICATE_WINDOW_MS = 3_000L
        /** From a connection's start (or from accepting a pairing) until both sides have proven the key. */
        private const val LOGIN_TIMEOUT_MS = 20_000L
        /** The same while a pairing waits for the users to compare the PIN. */
        private const val PAIRING_TIMEOUT_MS = 180_000L
        /** What was queued before a disconnect (e.g. "not authorized") gets this long to go out. */
        private const val FLUSH_TIMEOUT_MS = 300L
    }

    protected class OutgoingFrame(
        val bytes: ByteArray,
        /** Encrypted by the writer, right before it goes out: that numbers the packets in order. */
        val encrypt: Boolean,
        /** Counts towards the queue's limits. */
        val counted: Boolean
    )

    /**
     * Everything that belongs to one socket. A connection is replaced as a whole, so a stale
     * socket's read loop, replies and cleanup can only ever touch its own state, never the state
     * of a newer connection to the same or another peer.
     */
    protected class Connection(
        val socket: Socket,
        val out: ByteWriteChannel,
        val inp: ByteReadChannel,
        ownId: String,
        peerId: String,
        /** [DuplicateSocketPolicy.socketKey] of this socket, the same on both ends. */
        val socketKey: Long = 0L
    ) {
        /** Who the peer is, or before [isFullyVerified] only claims to be. */
        internal val session = PeerSession(ownId, peerId)
        val peerId: String get() = session.peerId
        /** Optional packets the peer understands, from its Handshake. */
        @Volatile var peerFeatures: Set<String> = emptySet()

        /** The peer's user asked for this connection (from its Handshake). */
        @Volatile var requestedByPeerUser = false

        private val createdAt = android.os.SystemClock.elapsedRealtime()
        val ageMs: Long get() = android.os.SystemClock.elapsedRealtime() - createdAt

        /** SystemClock.elapsedRealtime() when data last arrived. */
        @Volatile var lastReceivedAt = android.os.SystemClock.elapsedRealtime()
        /** SystemClock.elapsedRealtime() by which both sides must have proven the key. */
        @Volatile var loginDeadline = Long.MAX_VALUE

        // A queue of its own: a writer stuck on a dead connection can't hold up the next one.
        val outbox = Channel<OutgoingFrame>(Channel.UNLIMITED)
        val queuedFrames = AtomicInteger(0)
        val queuedBytes = AtomicLong(0)
        @Volatile var writer: Job? = null

        private val closing = java.util.concurrent.atomic.AtomicBoolean(false)

        /** True for the first caller only: a connection is torn down once. */
        fun beginClose(): Boolean = closing.compareAndSet(false, true)
        val isClosing: Boolean get() = closing.get()

        val isFullyVerified: Boolean get() = session.isVerified

        fun close() {
            try { out.close() } catch (_: Exception) {}
            try { inp.cancel(null) } catch (_: Exception) {}
            try { socket.close() } catch (_: Exception) {}
        }

        /** Frees a writer stuck on it: what couldn't be flushed by now never will be. */
        fun cancelOutput() {
            try { out.cancel(java.io.IOException("Connection closed")) } catch (_: Exception) {}
        }

        /** Drops it at once, with whatever is still queued: another one takes its place. */
        fun abandon() {
            beginClose()
            outbox.close()
            writer?.cancel()
            close()
            cancelOutput()
        }
    }

    private val tieBreakRandom = java.security.SecureRandom()

    protected val scope = CoroutineScope(Dispatchers.IO + SupervisorJob() + CoroutineExceptionHandler { _, t ->
        Log.e("SyncEngine", "Uncaught coroutine error", t)
    })
    /** This engine's own ID: the per-engine test ID if one was given (two engines in one process), else the app's. */
    protected open val effectiveDeviceId: String get() = testDeviceId ?: app.effectiveDeviceId

    private val _connectionStatus = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Idle)
    val connectionStatus = _connectionStatus.asStateFlow()

    // When it is full, reading from the peer pauses until the receivers catch up: nothing is lost,
    // and a burst of pictures can't fill the memory (the peer's own queue is limited as well).
    private val _incomingEvents = MutableSharedFlow<NetPacket>(extraBufferCapacity = 16)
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

    @Volatile protected var isIntentionalDisconnect = false
    /** Set only when the whole engine is stopped; unlike [isIntentionalDisconnect] it is never reset by a per-connection cooldown. */
    @Volatile protected var stopped = false
    private var keepAliveJob: Job? = null

    protected val protobuf = ProtoBuf {
        serializersModule = ImplSerializersModule.construct(app)
        encodeDefaults = false
    }

    /** Sends what is queued for [conn], in order, for as long as it lives. */
    private fun startWriter(conn: Connection) {
        conn.writer = scope.launch {
            for (frame in conn.outbox) {
                releaseQueued(conn, frame)
                val bytes = try {
                    if (frame.encrypt) wrap(conn, frame.bytes) else frame.bytes
                } catch (e: Exception) {
                    Log.e("SyncEngine", "Encrypting failed", e)
                    continue
                }
                try {
                    conn.out.writeFrame(bytes)
                } catch (e: Exception) {
                    // Abandoned meanwhile: nothing went wrong.
                    currentCoroutineContext().ensureActive()
                    // Half a frame may be out: nothing after it could be read.
                    if (!conn.isClosing) Log.w("SyncEngine", "Send failed, dropping the connection", e)
                    disconnect(conn)
                    break
                }
            }
        }
    }

    private fun wrap(conn: Connection, plain: ByteArray): ByteArray {
        val (number, data) = conn.session.seal(plain)
        return protobuf.encodeToByteArray<NetPacket>(NetPacket.SecureWrapper(number, data))
    }

    private fun releaseQueued(conn: Connection, frame: OutgoingFrame) {
        if (frame.counted) {
            conn.queuedFrames.decrementAndGet()
            conn.queuedBytes.addAndGet(-frame.bytes.size.toLong())
        }
    }

    abstract fun start()
    abstract fun stop()

    fun shutdown() {
        keepAliveJob?.cancel()
        scope.cancel()
    }

    fun updateStatus(status: ConnectionStatus) {
        _connectionStatus.value = status
    }

    /**
     * Shows what [conn] is doing, unless another connection has taken its place: a late word from
     * the old one would hide what the new one asks the user.
     */
    private fun updateStatus(conn: Connection, status: ConnectionStatus) = synchronized(this) {
        if (connection === conn) updateStatus(status)
    }

    /** A search started: shown unless a device is connecting (or connected) already. */
    protected fun showScanning() = synchronized(this) {
        if (connection == null) updateStatus(ConnectionStatus.Scanning)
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
                active.abandon()
            } else if (active.isFullyVerified && !(activePeer == peerDeviceId && active.ageMs < DUPLICATE_WINDOW_MS)) {
                Log.d("SyncEngine", "Rejecting connection from $peerDeviceId: active verified connection already established with $activePeer")
                return reject()
            } else if (activePeer == peerDeviceId) {
                val newWins = DuplicateSocketPolicy.newSocketWins(
                    effectiveDeviceId, peerDeviceId, active.socketKey, socketKey, isIncoming
                )
                return if (newWins) {
                    Log.d("SyncEngine", "Replacing socket with higher-priority socket (isIncoming=$isIncoming) for peer $peerDeviceId")
                    active.abandon()
                    // It may have been logged in already, see DUPLICATE_WINDOW_MS.
                    _connectedPeers.update { it - activePeer }
                    newConnection(socket, out, inp, peerDeviceId, socketKey)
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
        active?.let { old -> _connectedPeers.update { it - old.peerId } }

        return newConnection(socket, out, inp, peerDeviceId, socketKey)
    }

    /** Makes this the active connection. Under the engine's monitor. */
    private fun newConnection(socket: Socket, out: ByteWriteChannel, inp: ByteReadChannel, peerId: String, socketKey: Long): Connection {
        val conn = Connection(socket, out, inp, effectiveDeviceId, peerId, socketKey)
        connection = conn
        startWriter(conn)
        return conn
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
        var loginWatch: Job? = null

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
                app.syncController.onProtocolVersionMismatch(firstEvent.deviceId, firstEvent.deviceName)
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
            val key = app.securityManager.getDeviceKey(remotePeerId)
            val isAuthorized = key != null
            // Only our user's doing: what another connection is up to doesn't let strangers in.
            val isPairingByUser = isPairingDiscoveryActive || isPairingUserInitiated

            if (!isAuthorized && !isPairingByUser) {
                Log.w("SyncEngine", "Rejecting connection from unauthorized peer $remotePeerId (${firstEvent.deviceName})")
                return
            }

            // Pairing is always the user's doing, so it isn't filtered.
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

            val now = android.os.SystemClock.elapsedRealtime()
            if (key != null) {
                acquired.loginDeadline = now + LOGIN_TIMEOUT_MS
                updateStatus(acquired, ConnectionStatus.Handshaking(resolvedPeerName, isAuthorized = true))
                beginLogin(acquired, key.encoded)
            } else {
                acquired.loginDeadline = now + PAIRING_TIMEOUT_MS
                updateStatus(acquired, ConnectionStatus.Handshaking(resolvedPeerName, isAuthorized = false, pin = null))
                onConnected?.invoke()
            }
            loginWatch = watchLogin(acquired)

            startKeepAlive()

            val ctx = currentCoroutineContext()
            while (ctx.isActive && !acquired.isClosing) {
                val maxSize = if (acquired.session.isPeerVerified) MAX_FRAME_SIZE else PRE_AUTH_MAX_FRAME_SIZE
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
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SyncEngine", "Failed to decode event", e)
                }
            }
        } catch (e: Exception) {
            if (!isIntentionalDisconnect) Log.e("SyncEngine", "Receive error", e)
        } finally {
            loginWatch?.cancel()
            val c = conn
            if (c != null) {
                // Does nothing if it is being closed already (that lets the last packets out first).
                disconnect(c)
                // The engine is gone, and with it the coroutine that would have closed it.
                if (stopped) c.close()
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

    /**
     * Proves the pairing's [key] to the peer and has it do the same. [announce] goes out first, but
     * only once we are ready for what the peer answers to it.
     */
    private fun beginLogin(conn: Connection, key: ByteArray, announce: NetPacket? = null) {
        val nonce = conn.session.beginLogin(key)
        announce?.let { sendPlain(it, conn) }
        sendPlain(NetPacket.AuthChallenge(effectiveDeviceId, Build.MODEL.trim(), encodeBase64(nonce)), conn)
    }

    /**
     * Ends [conn] if it isn't logged in by its deadline. Only one connection is held at a time, so
     * a peer that never finishes, but keeps sending pings, would keep every other device out.
     */
    private fun watchLogin(conn: Connection): Job = scope.launch {
        while (!conn.isFullyVerified && !conn.isClosing) {
            val left = conn.loginDeadline - android.os.SystemClock.elapsedRealtime()
            if (left <= 0) {
                Log.w("SyncEngine", "${conn.peerId} didn't log in in time, dropping the connection")
                disconnect(conn)
                return@launch
            }
            // The deadline moves when a pairing is accepted.
            delay(left.coerceAtMost(1_000L).milliseconds)
        }
    }

    private fun encodeBase64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decodeBase64(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    protected fun startKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive) {
                delay(KEEP_ALIVE_INTERVAL)
                val c = connection
                if (c != null && !c.socket.isClosed) {
                    sendPlain(NetPacket.Ping, c)
                }
            }
        }
    }

    protected open suspend fun handleIncomingEvent(conn: Connection, event: NetPacket) {
        val session = conn.session
        when (event) {
            is NetPacket.AuthChallenge -> {
                if (!session.hasKey) {
                    Log.w("SyncEngine", "Received AuthChallenge from unauthorized device ${conn.peerId}")
                    sendPlain(NetPacket.NotAuthorized(effectiveDeviceId), conn)
                    return
                }
                val proof = session.onChallenge(event.deviceId, decodeBase64(event.nonce))
                if (proof == null) {
                    Log.w("SyncEngine", "Unacceptable login challenge from ${conn.peerId}")
                    disconnect(conn)
                    return
                }
                // The proof goes out before anything encrypted, which the peer refuses until then.
                sendPlain(NetPacket.AuthResponse(effectiveDeviceId, encodeBase64(proof)), conn)
                session.ownProofSent()
                checkFullConnected(conn)
            }
            is NetPacket.AuthResponse -> {
                if (session.onProof(event.deviceId, decodeBase64(event.signature))) {
                    checkFullConnected(conn)
                } else {
                    Log.w("SyncEngine", "Invalid login proof from ${conn.peerId}")
                    sendPlain(NetPacket.NotAuthorized(effectiveDeviceId), conn)
                    disconnect(conn)
                }
            }
            is NetPacket.NotAuthorized -> {
                val name = app.securityManager.getDeviceName(conn.peerId)
                Log.w("SyncEngine", "Received NotAuthorized from $name (${conn.peerId})")
                app.syncController.onProtocolEvent(app.getString(R.string.event_auth_failed, name))
                disconnect(conn)
            }
            is NetPacket.PairingRequest -> {
                val publicKey = decodeBase64(event.publicKey)
                // With the status in one step: our user may be tapping "Pair" at the same moment.
                val answer = synchronized(this) {
                    session.onPairingRequest(event.deviceId, publicKey, isWanted = isPairingDiscoveryActive).also {
                        if (it is PeerSession.RequestAnswer.AskUser) updateStatus(conn, ConnectionStatus.PairingRequested(event, it.pin))
                    }
                }
                when (answer) {
                    is PeerSession.RequestAnswer.AskUser -> {
                        conn.loginDeadline = android.os.SystemClock.elapsedRealtime() + PAIRING_TIMEOUT_MS
                        // Let the initiator show the same PIN while the user here compares it.
                        sendPlain(NetPacket.PairingKey(effectiveDeviceId, Build.MODEL.trim(), encodeBase64(answer.ownPublicKey)), conn)
                    }
                    PeerSession.RequestAnswer.Ignore -> {}
                    PeerSession.RequestAnswer.Refuse -> {
                        Log.w("SyncEngine", "Refusing a pairing request from ${conn.peerId}")
                        disconnect(conn)
                    }
                }
            }
            is NetPacket.PairingKey -> {
                val publicKey = decodeBase64(event.publicKey)
                val pin = synchronized(this) {
                    session.onPairingKey(event.deviceId, publicKey)?.also {
                        updateStatus(conn, ConnectionStatus.Handshaking(event.deviceName, isAuthorized = false, pin = it))
                    }
                }
                if (pin == null) Log.w("SyncEngine", "PairingKey received without a pending pairing request")
            }
            is NetPacket.PairingResponse -> when (val answer = session.onPairingResponse(event.deviceId, event.accepted)) {
                is PeerSession.ResponseAnswer.Paired -> completePairing(conn, event.deviceName, answer.key)
                PeerSession.ResponseAnswer.Declined -> {
                    isPairingUserInitiated = false
                    val peerName = (connectionStatus.value as? ConnectionStatus.Handshaking)?.peer ?: event.deviceName
                    updateStatus(conn, ConnectionStatus.Handshaking(peerName, isAuthorized = false, pin = null))
                    app.syncController.onProtocolEvent(app.getString(R.string.event_pairing_declined, event.deviceName))
                }
                PeerSession.ResponseAnswer.Ignore ->
                    Log.w("SyncEngine", "Ignoring a pairing answer from ${conn.peerId} that nobody asked for")
            }
            is NetPacket.SecureWrapper -> {
                val plain = session.open(event.number, event.data)
                if (plain == null) {
                    // Not logged in, changed on the way or sent before: nothing after it is to be trusted.
                    Log.w("SyncEngine", "Unacceptable encrypted packet from ${conn.peerId}, dropping the connection")
                    disconnect(conn)
                    return
                }
                val inner = try {
                    protobuf.decodeFromByteArray<NetPacket>(plain)
                } catch (e: Exception) {
                    // One that can't be read is dropped; the connection stays.
                    Log.w("SyncEngine", "Failed to read a decrypted event", e)
                    return
                }
                handleVerifiedEvent(conn, inner)
            }
            // Everything else only counts encrypted, from a peer that has proven the key.
            else -> Log.w("SyncEngine", "Ignoring unencrypted ${event::class.simpleName} from ${conn.peerId}")
        }
    }

    /** A packet that arrived encrypted, so it is from the paired device and no other. */
    private suspend fun handleVerifiedEvent(conn: Connection, event: NetPacket) {
        when {
            event is NetPacket.Deauthorize -> {
                val name = app.securityManager.getDeviceName(conn.peerId)
                app.securityManager.removeDevice(conn.peerId)
                app.syncController.onPeerRemovedUs(name)
                if (app.securityManager.getAuthorizedDevices().isEmpty()) {
                    // stop() cancels this engine's scope, i.e. the coroutine running this
                    // handler; post it so the disconnect below still runs first.
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        app.connectionManager.stop()
                    }
                }
                disconnect(conn)
            }
            // Pairing and login have no place in here.
            event.isProtocolEvent() -> Log.w("SyncEngine", "Ignoring encrypted ${event::class.simpleName}")
            else -> {
                if (event is NetPacket.SyncSettings) app.securityManager.setPeerSyncEnabled(conn.peerId, event.isEnabled)
                _incomingEvents.emit(event)
            }
        }
    }

    /** Saves the pairing both users agreed to, tells the peer with [announce] and logs in with it. */
    private fun completePairing(conn: Connection, deviceName: String, key: ByteArray, announce: NetPacket? = null) {
        if (!app.securityManager.saveDeviceKey(conn.peerId, deviceName, key)) {
            Log.e("SyncEngine", "The pairing couldn't be saved")
            app.syncController.onProtocolEvent(app.getString(R.string.event_pairing_not_saved))
            disconnect(conn)
            return
        }
        conn.loginDeadline = android.os.SystemClock.elapsedRealtime() + LOGIN_TIMEOUT_MS
        updateStatus(conn, ConnectionStatus.Handshaking(deviceName, isAuthorized = true))
        beginLogin(conn, key, announce)
    }

    private suspend fun checkFullConnected(conn: Connection) {
        if (!conn.isFullyVerified || connection !== conn) return
        val peerId = conn.peerId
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
            // A pairing is complete: from now on it takes a new one to let an unknown device in.
            isPairingUserInitiated = false
            updateStatus(ConnectionStatus.Connected(peerId, deviceName))
        }

        sendEvent(NetPacket.RequestAll, conn)
    }

    fun acceptPairing(request: NetPacket.PairingRequest) {
        scope.launch {
            // The connection the user was asked about, not another one that came up since.
            val conn = connection?.takeIf { it.peerId == request.deviceId } ?: return@launch
            val key = conn.session.acceptRequest() ?: return@launch
            isPairingUserInitiated = true
            completePairing(
                conn, request.deviceName, key,
                announce = NetPacket.PairingResponse(accepted = true, deviceId = effectiveDeviceId, deviceName = Build.MODEL.trim())
            )
        }
    }

    fun declinePairing() {
        scope.launch {
            val conn = connection ?: return@launch
            sendPlain(NetPacket.PairingResponse(accepted = false, deviceId = effectiveDeviceId, deviceName = Build.MODEL.trim()), conn)
            conn.session.endPairing()
            isPairingUserInitiated = false
            val peerName = (connectionStatus.value as? ConnectionStatus.PairingRequested)?.request?.deviceName
                ?: (connectionStatus.value as? ConnectionStatus.Handshaking)?.peer
                ?: app.getString(R.string.device_remote)
            updateStatus(conn, ConnectionStatus.Handshaking(peerName, isAuthorized = false, pin = null))
            delay(300.milliseconds)
            disconnect(conn)
        }
    }

    fun initiatePairing() {
        scope.launch {
            val conn = connection ?: return@launch
            // With the status in one step: the peer's own request may arrive at the same moment.
            val publicKey = synchronized(this@SyncEngine) {
                conn.session.startPairing()?.also {
                    isPairingUserInitiated = true
                    val current = connectionStatus.value as? ConnectionStatus.Handshaking
                    // Not over a PIN that is shown already.
                    if (current?.pin == null) {
                        updateStatus(conn, ConnectionStatus.Handshaking(current?.peer ?: app.getString(R.string.device_remote), isAuthorized = false, pin = null))
                    }
                }
            }
            if (publicKey == null) {
                Log.d("SyncEngine", "Not asking ${conn.peerId} to pair: it is paired already, or asks us")
                return@launch
            }

            sendPlain(NetPacket.PairingRequest(effectiveDeviceId, Build.MODEL.trim(), encodeBase64(publicKey)), conn)
        }
    }

    /** Tells the connected device that it was removed here. */
    fun sendDeauthorize() {
        sendEvent(NetPacket.Deauthorize)
    }

    /**
     * Queues [event] for the active connection. False if it was dropped (no verified connection,
     * queue full, too large): the caller must not count it as delivered.
     */
    fun sendEvent(event: NetPacket): Boolean = sendEvent(event, connection)

    private fun sendEvent(event: NetPacket, conn: Connection?): Boolean {
        if (conn == null) return false
        if (event.isProtocolEvent()) return sendPlain(event, conn)
        if (!conn.isFullyVerified) {
            Log.w("SyncEngine", "Blocked sensitive event before authorization.")
            return false
        }
        val bytes = encodeLeavingOutBroken(event) { protobuf.encodeToByteArray<NetPacket>(it) }
        // The receiver treats a frame above MAX_FRAME_SIZE as a broken stream and disconnects, so
        // sending one would cause a reconnect loop. Drop it instead.
        if (bytes.size > MAX_FRAME_SIZE - WRAPPER_OVERHEAD) {
            Log.w("SyncEngine", "Dropping oversized ${event::class.simpleName} (${bytes.size} bytes)")
            return false
        }
        // Notifications and the like are bounded by count and total bytes, so a slow link can't
        // make the queue grow without limit. That the pairing ended must get through.
        val counted = event !is NetPacket.Deauthorize
        if (counted && (conn.queuedFrames.get() >= MAX_QUEUED_FRAMES || conn.queuedBytes.get() + bytes.size > MAX_QUEUED_BYTES)) {
            Log.w("SyncEngine", "Send queue full (${conn.queuedFrames.get()} frames, ${conn.queuedBytes.get()} bytes), dropping ${event::class.simpleName}")
            return false
        }
        return enqueue(conn, OutgoingFrame(bytes, encrypt = true, counted = counted))
    }

    /** Queues a pairing, login or ping packet: tiny, unencrypted and never dropped. */
    private fun sendPlain(event: NetPacket, conn: Connection): Boolean =
        enqueue(conn, OutgoingFrame(protobuf.encodeToByteArray<NetPacket>(event), encrypt = false, counted = false))

    /** False if [conn] has closed since. */
    private fun enqueue(conn: Connection, frame: OutgoingFrame): Boolean {
        if (frame.counted) {
            conn.queuedFrames.incrementAndGet()
            conn.queuedBytes.addAndGet(frame.bytes.size.toLong())
        }
        if (conn.outbox.trySend(frame).isFailure) {
            releaseQueued(conn, frame)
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
                        app.syncController.onProtocolEvent(app.getString(R.string.event_pairing_failed))
                    }
                }
                isPairingUserInitiated = false
                keepAliveJob?.cancel()
                onDisconnected()
                true
            } else false
        }
        if (conn == null) return
        conn.session.endPairing()
        // Nothing new gets in; what is queued already still goes out.
        conn.outbox.close()

        scope.launch {
            withTimeoutOrNull(FLUSH_TIMEOUT_MS.milliseconds) { conn.writer?.join() }
            withContext(Dispatchers.IO) { conn.close() }
            if (cleared) onPeerLost(conn.peerId, wasVerified, wasIntentional)
            delay(500.milliseconds)
            conn.writer?.cancel()
            conn.cancelOutput()
        }
    }

    protected abstract fun onDisconnected()

    /** The connection to [peerId] ended; [intentional] if we closed it ourselves (or the engine stopped). */
    protected open fun onPeerLost(peerId: String, wasVerified: Boolean, intentional: Boolean) {}
}
