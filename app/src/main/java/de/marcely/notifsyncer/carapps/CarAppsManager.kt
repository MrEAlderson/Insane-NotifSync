package de.marcely.notifsyncer.carapps

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import android.widget.Toast
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.network.ConnectionManager
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An app in the overlay's Apps view. */
data class CarAppEntry(
    val packageName: String,
    val name: String,
    val icon: Bitmap?,
    val kinds: Set<CarAppKind>,
    /** From this device's catalog rather than the connected one's. */
    val isLocal: Boolean = false
)

/**
 * Experimental car apps (see [de.marcely.notifsyncer.settings.SettingsManager.experimentalCarAppsEnabled]).
 *
 * - Receiving side: asks the other device for its catalog when the Apps view opens, and keeps it
 *   while that device stays connected.
 * - Sending side: answers such a request with [CarAppCatalog], if its user allows sharing
 *   ([de.marcely.notifsyncer.settings.SettingsManager.carAppsShareEnabled]). It does nothing on its
 *   own, so a device that never receives a request never scans its apps.
 *
 * Media works the same way: the receiving side subscribes while its Apps view is open (renewing
 * it every minute), and the sending side reports its media sessions ([MediaBridge]) only while
 * subscribed. A subscription that isn't renewed runs out.
 *
 * Messengers' conversations that leave the notification center are kept for a while
 * ([RecentConversations]) so their page can still show and answer them.
 */
class CarAppsManager(private val app: MessengerApp) {

    companion object {
        private const val TAG = "CarAppsManager"
        /** How long a catalog counts as fresh; reopening the Apps view within it asks for nothing. */
        private const val REFRESH_INTERVAL_MS = 60_000L
        /** Minimum gap between requests while there's no catalog yet (e.g. the answer was lost). */
        private const val RETRY_INTERVAL_MS = 5_000L
        /** The sending side reuses its last scan for this long, so repeated requests stay cheap. */
        private const val SCAN_CACHE_MS = 15_000L
        /**
         * A browse request without an answer by then counts as failed. Longer than the sending
         * side's worst case: connect, a slow first list, then the recent-root retry.
         */
        private const val BROWSE_TIMEOUT_MS = 90_000L
        /** A loaded library level is reused for this long before it's asked for again. */
        private const val BROWSE_FRESH_MS = 60_000L
        private const val MAX_BROWSE_PAGES = 40
        /** The receiving side renews its media subscription this often ... */
        private const val RENEW_INTERVAL_MS = 60_000L
        /** ... and the sending side stops reporting once it wasn't renewed for this long. */
        private const val SUBSCRIPTION_TTL_MS = 150_000L
        private const val EXPIRY_CHECK_MS = 30_000L

        const val SHARING_OFF = "Sharing is off on the other device: turn on “Share Apps & Media” there"
    }

    private class RemoteCatalog(val peerId: String?, val apps: List<CarAppEntry>, val sharingDisabled: Boolean = false)

    private val scope = app.connectionManagerScope
    private val catalog by lazy { CarAppCatalog(app) }
    private val images by lazy { MediaImages(app) { app.settingsManager.carAppsImagesOnMobileData } }
    private val scanMutex = Mutex()
    private var lastScan: List<NetPacket.CarAppInfo>? = null
    private var lastScanAt = 0L

    /** This device lets the connected one see and control its apps. */
    private val sharing: Boolean get() = app.settingsManager.carAppsShareEnabled

    private val remoteCatalog = MutableStateFlow(RemoteCatalog(null, emptyList()))

    /** The connected device's apps; empty once it disconnects. */
    val remoteApps: StateFlow<List<CarAppEntry>> =
        combine(remoteCatalog, app.connectionManager.connectedPeers) { catalog, peers ->
            if (catalog.peerId != null && catalog.peerId in peers) catalog.apps else emptyList()
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** The connected device said its user doesn't share apps and media. */
    val remoteSharingDisabled: StateFlow<Boolean> =
        combine(remoteCatalog, app.connectionManager.connectedPeers) { catalog, peers ->
            catalog.peerId != null && catalog.peerId in peers && catalog.sharingDisabled
        }.stateIn(scope, SharingStarted.Eagerly, false)

    private val _localApps = MutableStateFlow<List<CarAppEntry>>(emptyList())
    /** This device's apps; only loaded when the overlay includes this device's notifications. */
    val localApps: StateFlow<List<CarAppEntry>> = _localApps.asStateFlow()

    @Volatile private var lastRemoteRequest = 0L
    @Volatile private var lastLocalLoad = 0L

    /** For apps on both devices: which one the user picked (package → this device). */
    private val _preferLocal = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val preferLocal: StateFlow<Map<String, Boolean>> = _preferLocal.asStateFlow()

    // ---- Media: sending side (main thread) ----
    private var reportBridge: MediaBridge? = null
    /** The device we report media to, while it's subscribed. */
    private var reportingTo: String? = null
    private var lastSubscribeAt = 0L
    private var expiryJob: Job? = null

    // ---- Media: receiving side ----
    /** The device we're subscribed to (written on the main thread). */
    @Volatile private var subscribedPeer: String? = null
    private var renewJob: Job? = null
    private var localBridge: MediaBridge? = null
    /** This device's media is watched (written on the main thread). */
    @Volatile private var localWatching = false

    private class RemoteMedia(val peerId: String?, val states: List<MediaUiState>)
    private class MediaInbox(val peerId: String?, val states: List<NetPacket.MediaStateInfo>, val isLocal: Boolean, val receivedAt: Long)

    private val remoteMedia = MutableStateFlow(RemoteMedia(null, emptyList()))
    private val localMedia = MutableStateFlow<List<MediaUiState>>(emptyList())
    /** Artwork by its key; each one arrives only once per subscription. */
    private val artCache = LruCache<String, Bitmap>(24)
    /** The last queue per app and device ("L|pkg" / "R|pkg"); queues only come when they changed. Decoder thread. */
    private val queueCache = HashMap<String, Pair<String?, List<MediaQueueItemUi>>>()
    /** States are decoded one at a time, in the order they arrived. */
    private val mediaInbox = Channel<MediaInbox>(Channel.UNLIMITED)

    /** Media playing on the connected device (and on this one, if included), one per app. */
    val mediaStates: StateFlow<Map<String, MediaUiState>> =
        combine(remoteMedia, localMedia, app.connectionManager.connectedPeers, _preferLocal) { remote, local, peers, prefer ->
            mergeMediaStates(if (remote.peerId != null && remote.peerId in peers) remote.states else emptyList(), local, prefer)
        }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private val _mediaError = MutableStateFlow<MediaError?>(null)
    /** The last media command that failed. */
    val mediaError: StateFlow<MediaError?> = _mediaError.asStateFlow()

    // ---- Recent conversations (main thread) ----
    private val recentStore = RecentConversations()
    private val _recent = MutableStateFlow<List<OverlayNotificationItem>>(emptyList())

    /**
     * Conversations that left the notification center, newest first, ready to show and answer.
     * The other device's only while it's connected (replies go to it).
     */
    val recentConversations: StateFlow<List<OverlayNotificationItem>> =
        combine(_recent, app.connectionManager.connectedPeers) { recent, peers ->
            recent.filter { !it.isRemote || it.remotePeerId in peers }
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        scope.launch(Dispatchers.Default) {
            for (item in mediaInbox) {
                try { decodeMedia(item) } catch (e: Exception) { Log.w(TAG, "Couldn't read media states", e) }
            }
        }
        // A device left: stop reporting to it, and forget the subscription to it.
        scope.launch {
            app.connectionManager.connectedPeers.collect { peers ->
                if (reportingTo != null && reportingTo !in peers) stopReporting()
                if (subscribedPeer != null && subscribedPeer !in peers) {
                    subscribedPeer = null
                    renewJob?.cancel()
                }
                // Browse pages of a device that left (or was replaced) are stale.
                pendingBrowse.clear()
                if (_browsePages.value.values.any { !it.isLocal }) {
                    _browsePages.update { pages -> pages.filterValues { it.isLocal } }
                }
            }
        }
        // Sharing turned off: stop at once.
        scope.launch {
            app.settingsManager.carAppsShareEnabledFlow.collect { enabled ->
                if (!enabled) {
                    stopReporting()
                    browseBridge?.release()
                }
            }
        }
        // Recent conversations, only while the feature is on.
        scope.launch {
            combine(app.settingsManager.experimentalCarAppsEnabledFlow, app.overlayManager.filteredNotifications) { enabled, items ->
                enabled to items
            }.collect { (enabled, items) ->
                if (!enabled) {
                    recentStore.clear()
                    if (_recent.value.isNotEmpty()) _recent.value = emptyList()
                } else if (recentStore.update(items)) {
                    publishRecent()
                }
            }
        }
    }

    /** The Apps view was opened: fetch what's missing or stale. No-op while the feature is off. */
    fun refresh(includeLocal: Boolean) {
        if (!app.settingsManager.experimentalCarAppsEnabled) return
        val now = SystemClock.elapsedRealtime()

        val connection = app.connectionManager
        if (connection.peerSupports(ConnectionManager.FEATURE_CAR_APPS)) {
            val interval = if (remoteApps.value.isEmpty()) RETRY_INTERVAL_MS else REFRESH_INTERVAL_MS
            if (now - lastRemoteRequest >= interval || lastRemoteRequest == 0L) {
                lastRemoteRequest = now
                connection.sendEvent(NetPacket.CarAppsRequest)
            }
        }

        if (includeLocal) {
            val interval = if (_localApps.value.isEmpty()) RETRY_INTERVAL_MS else REFRESH_INTERVAL_MS
            if (now - lastLocalLoad >= interval || lastLocalLoad == 0L) {
                lastLocalLoad = now
                scope.launch(Dispatchers.IO) {
                    _localApps.value = scan().map { it.toEntry(isLocal = true) }
                }
            }
        }
    }

    /** Sending side: the other device asked for our catalog. */
    fun handleRequest() {
        // Only a peer that announced the feature can read the answer.
        if (!app.connectionManager.peerSupports(ConnectionManager.FEATURE_CAR_APPS)) return
        if (!sharing) {
            app.connectionManager.sendEvent(NetPacket.CarAppsList(emptyList(), sharingDisabled = true))
            return
        }
        scope.launch(Dispatchers.IO) {
            val apps = scan()
            app.connectionManager.sendEvent(NetPacket.CarAppsList(apps))
        }
    }

    /** Receiving side: the other device's catalog arrived. */
    fun handleList(packet: NetPacket.CarAppsList) {
        if (!app.settingsManager.experimentalCarAppsEnabled) return
        val peerId = app.connectionManager.currentPeerId
        remoteCatalog.value = RemoteCatalog(peerId, packet.apps.map { it.toEntry(isLocal = false) }, packet.sharingDisabled)
    }

    /** For an app on both devices: show and control the one on this device ([isLocal]) or the other. */
    fun setPreferredDevice(packageName: String, isLocal: Boolean) {
        _preferLocal.update { it + (packageName to isLocal) }
        _mediaError.value = null
    }

    // ---- Media: sending side ------------------------------------------------------------------

    /** The other device opened, renewed or closed its Apps view. */
    fun handleMediaSubscribe(packet: NetPacket.MediaSubscribe) {
        scope.launch {
            val connection = app.connectionManager
            if (!packet.active || !connection.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA) || !sharing) {
                stopReporting()
                return@launch
            }
            val peer = connection.currentPeerId
            lastSubscribeAt = SystemClock.elapsedRealtime()
            // A renewal of a running subscription: nothing to resend.
            if (packet.renew && reportingTo == peer && reportBridge?.isRunning == true) return@launch
            reportingTo = peer
            // (Re)starting resends everything, the artwork included: the other side may have none.
            val bridge = reportBridge()
            bridge.stop()
            bridge.start()
            watchExpiry()
        }
    }

    fun handleMediaCommand(packet: NetPacket.MediaCommand) {
        scope.launch {
            val connection = app.connectionManager
            if (!connection.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA)) return@launch
            if (!sharing) {
                connection.sendEvent(NetPacket.MediaCommandFailed(packet.packageName, SHARING_OFF))
                return@launch
            }
            val command = MediaCommandType.fromName(packet.command) ?: return@launch
            reportBridge().execute(
                packet.packageName, command,
                query = packet.query,
                mediaId = packet.mediaId,
                customAction = packet.customAction,
                positionMs = packet.positionMs,
                queueItemId = packet.queueItemId
            )
        }
    }

    private fun stopReporting() {
        reportingTo = null
        reportBridge?.stop()
        expiryJob?.cancel()
        expiryJob = null
    }

    /** Stops reporting when the other device stops renewing (it crashed, its overlay was killed …). */
    private fun watchExpiry() {
        expiryJob?.cancel()
        expiryJob = scope.launch {
            while (reportingTo != null) {
                delay(EXPIRY_CHECK_MS)
                if (SystemClock.elapsedRealtime() - lastSubscribeAt > SUBSCRIPTION_TTL_MS) {
                    Log.d(TAG, "Media subscription wasn't renewed, stopping")
                    reportingTo = null
                    reportBridge?.stop()
                    break
                }
            }
        }
    }

    private fun reportBridge(): MediaBridge = reportBridge ?: MediaBridge(
        context = app,
        scope = scope,
        onStates = { states ->
            if (reportingTo != null && app.connectionManager.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA)) {
                app.connectionManager.sendEvent(NetPacket.MediaStates(states))
            }
        },
        onFailure = { pkg, reason ->
            if (app.connectionManager.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA)) {
                app.connectionManager.sendEvent(NetPacket.MediaCommandFailed(pkg, reason))
            }
        },
        images = images,
        browseSession = { pkg -> browseBridge?.sessionToken(pkg) }
    ).also { reportBridge = it }

    // ---- Media: receiving side ----------------------------------------------------------------

    /**
     * Whether the overlay shows media right now (its Apps view is open). Subscribes to the other
     * device's media and, with [includeLocal], watches this device's. Call on the main thread.
     */
    fun setMediaWanted(wanted: Boolean, includeLocal: Boolean) {
        val on = wanted && app.settingsManager.experimentalCarAppsEnabled
        val connection = app.connectionManager
        val peer = connection.currentPeerId
        val peerHasMedia = connection.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA)

        if (on && peerHasMedia && peer != null) {
            if (subscribedPeer != peer) {
                subscribedPeer = peer
                connection.sendEvent(NetPacket.MediaSubscribe(true))
                renewJob?.cancel()
                renewJob = scope.launch {
                    while (true) {
                        delay(RENEW_INTERVAL_MS)
                        if (subscribedPeer != peer || !connection.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA)) break
                        connection.sendEvent(NetPacket.MediaSubscribe(active = true, renew = true))
                    }
                }
            }
        } else if (subscribedPeer != null) {
            if (peerHasMedia && subscribedPeer == peer) connection.sendEvent(NetPacket.MediaSubscribe(false))
            subscribedPeer = null
            renewJob?.cancel()
            remoteMedia.value = RemoteMedia(null, emptyList())
        }

        if (on && includeLocal) {
            localWatching = true
            localBridge().start()
        } else if (localWatching) {
            localWatching = false
            localBridge?.stop()
            localMedia.value = emptyList()
        }
    }

    fun handleMediaStates(packet: NetPacket.MediaStates) {
        val peer = app.connectionManager.currentPeerId
        mediaInbox.trySend(MediaInbox(peer, packet.states, isLocal = false, receivedAt = SystemClock.elapsedRealtime()))
    }

    fun handleMediaCommandFailed(packet: NetPacket.MediaCommandFailed) {
        _mediaError.value = MediaError(packet.packageName, packet.reason, SystemClock.elapsedRealtime())
    }

    /** Whether [packageName] is shown and controlled on this device rather than the connected one. */
    private fun isLocalApp(packageName: String): Boolean {
        _preferLocal.value[packageName]?.let { return it }
        val state = mediaStates.value[packageName]
        return when {
            state != null -> state.isLocal
            remoteApps.value.any { it.packageName == packageName } -> false
            else -> _localApps.value.any { it.packageName == packageName }
        }
    }

    /** A media command for [packageName], on whichever device it belongs to. Main thread. */
    fun sendMediaCommand(
        packageName: String,
        command: MediaCommandType,
        query: String? = null,
        mediaId: String? = null,
        customAction: String? = null,
        positionMs: Long = -1,
        queueItemId: Long = -1
    ) {
        if (!app.settingsManager.experimentalCarAppsEnabled) return
        _mediaError.value = null
        val connection = app.connectionManager
        val feature = if (command == MediaCommandType.PLAY_ITEM) ConnectionManager.FEATURE_CAR_MEDIA_BROWSE
            else ConnectionManager.FEATURE_CAR_MEDIA
        when {
            isLocalApp(packageName) -> localBridge().execute(packageName, command, query, mediaId, customAction, positionMs, queueItemId)
            connection.peerSupports(feature) -> connection.sendEvent(
                NetPacket.MediaCommand(packageName, command.name, query, mediaId, customAction, positionMs, queueItemId)
            )
            else -> _mediaError.value = MediaError(
                packageName,
                "Update the app on the other device to control its media",
                SystemClock.elapsedRealtime()
            )
        }
    }

    private fun localBridge(): MediaBridge = localBridge ?: MediaBridge(
        context = app,
        scope = scope,
        onStates = { states ->
            mediaInbox.trySend(MediaInbox(null, states, isLocal = true, receivedAt = SystemClock.elapsedRealtime()))
        },
        onFailure = { pkg, reason ->
            _mediaError.value = MediaError(pkg, reason, SystemClock.elapsedRealtime())
        },
        images = images,
        browseSession = { pkg -> browseBridge?.sessionToken(pkg) }
    ).also { localBridge = it }

    private fun decodeMedia(item: MediaInbox) {
        val states = item.states.map { info ->
            val key = info.artKey
            val bytes = info.art
            val art = when {
                key == null -> null
                bytes != null -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { artCache.put(key, it) }
                else -> artCache.get(key)
            }

            val queueSlot = (if (item.isLocal) "L|" else "R|") + info.packageName
            val queue = if (info.queueIncluded) {
                info.queue.map { MediaQueueItemUi(it.id, it.title, it.subtitle) }.also { queueCache[queueSlot] = info.queueKey to it }
            } else {
                queueCache[queueSlot]?.takeIf { it.first == info.queueKey }?.second.orEmpty()
            }

            MediaUiState(
                packageName = info.packageName,
                appName = info.appName,
                title = info.title,
                subtitle = info.subtitle,
                album = info.album,
                durationMs = info.durationMs,
                state = info.state,
                positionMs = info.positionMs,
                speed = info.speed,
                actions = info.actions,
                art = art,
                receivedAt = item.receivedAt,
                isLocal = item.isLocal,
                customActions = info.customActions.map { action ->
                    MediaCustomActionUi(
                        action = action.action,
                        name = action.name,
                        icon = action.icon?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    )
                },
                queue = queue,
                queueTitle = info.queueTitle,
                activeQueueItemId = info.activeQueueItemId
            )
        }
        if (item.isLocal) {
            // Stopped in the meantime: don't bring the states back.
            if (localWatching) localMedia.value = states
        } else if (item.peerId != null && item.peerId == subscribedPeer) {
            remoteMedia.value = RemoteMedia(item.peerId, states)
        }
    }

    // ---- Browsing: sending side -----------------------------------------------------------------

    /** One bridge for this device's apps, serving both the other device and this one's overlay. */
    private var browseBridge: MediaBrowseBridge? = null

    private fun browseBridge(): MediaBrowseBridge =
        browseBridge ?: MediaBrowseBridge(app, scope, images).also { browseBridge = it }

    fun handleBrowseRequest(packet: NetPacket.MediaBrowseRequest) {
        scope.launch {
            val connection = app.connectionManager
            if (!connection.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA_BROWSE)) return@launch
            if (!sharing) {
                connection.sendEvent(NetPacket.MediaBrowseResult(packet.requestId, packet.packageName, error = SHARING_OFF, offset = packet.offset))
                return@launch
            }
            browseBridge().browse(packet.packageName, packet.parentId, packet.query, packet.offset) { result ->
                if (connection.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA_BROWSE)) {
                    connection.sendEvent(
                        NetPacket.MediaBrowseResult(
                            requestId = packet.requestId,
                            packageName = packet.packageName,
                            items = result.items,
                            offset = result.offset,
                            hasMore = result.hasMore,
                            error = result.error,
                            recentOnly = result.recentOnly,
                            searchSupported = result.searchSupported,
                            grid = result.grid
                        )
                    )
                }
            }
        }
    }

    // ---- Browsing: receiving side ---------------------------------------------------------------

    private class PendingBrowse(val key: String, val peerId: String?, val parentId: String?, val query: String?, val offset: Int)

    /** Remote requests waiting for their answer (main thread). */
    private val pendingBrowse = HashMap<Int, PendingBrowse>()
    private var nextBrowseRequestId = 1

    private val _browsePages = MutableStateFlow<Map<String, MediaBrowsePage>>(emptyMap())
    /** Library levels and search results by [mediaBrowseKey], as far as they have arrived. */
    val browsePages: StateFlow<Map<String, MediaBrowsePage>> = _browsePages.asStateFlow()

    /** Whether [packageName]'s library can be browsed from here at all. */
    fun canBrowse(packageName: String): Boolean =
        app.settingsManager.experimentalCarAppsEnabled &&
            (isLocalApp(packageName) || app.connectionManager.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA_BROWSE))

    /** Whether [packageName]'s pages and commands go to this device (see [setPreferredDevice]). */
    fun isShownLocally(packageName: String): Boolean = isLocalApp(packageName)

    /**
     * Loads a level of [packageName]'s library (null: its root), or its search results for [query].
     * Fresh pages and requests already underway are reused unless [force]. Main thread.
     */
    fun requestBrowse(packageName: String, parentId: String?, query: String?, force: Boolean = false) {
        if (!app.settingsManager.experimentalCarAppsEnabled) return
        val key = mediaBrowseKey(packageName, parentId, query)
        val now = SystemClock.elapsedRealtime()
        val isLocal = isLocalApp(packageName)
        // A page of the other device (after switching device) doesn't count.
        val existing = _browsePages.value[key]?.takeIf { it.isLocal == isLocal }
        if (!force && existing != null) {
            when (existing.status) {
                MediaBrowsePage.Status.LOADING -> if (now - existing.updatedAt < BROWSE_TIMEOUT_MS) return
                MediaBrowsePage.Status.READY -> if (now - existing.updatedAt < BROWSE_FRESH_MS) return
                MediaBrowsePage.Status.ERROR -> {}
            }
        }

        // Keep what's there while it reloads.
        putPage(key, MediaBrowsePage(
            packageName, parentId, query, MediaBrowsePage.Status.LOADING,
            items = existing?.items.orEmpty(),
            recentOnly = existing?.recentOnly == true,
            searchSupported = existing?.searchSupported == true,
            grid = existing?.grid == true,
            updatedAt = now,
            isLocal = isLocal,
            hasMore = existing?.hasMore == true
        ))
        startBrowse(key, packageName, parentId, query, offset = 0, isLocal = isLocal)
    }

    /** The next items of a level that has more ("Load more"). Main thread. */
    fun loadMoreBrowse(packageName: String, parentId: String?, query: String?) {
        if (!app.settingsManager.experimentalCarAppsEnabled) return
        val key = mediaBrowseKey(packageName, parentId, query)
        val page = _browsePages.value[key] ?: return
        if (page.status != MediaBrowsePage.Status.READY || !page.hasMore || page.loadingMore) return
        putPage(key, page.copy(loadingMore = true, updatedAt = SystemClock.elapsedRealtime()))
        startBrowse(key, packageName, parentId, query, offset = page.items.size, isLocal = page.isLocal)
    }

    private fun startBrowse(key: String, packageName: String, parentId: String?, query: String?, offset: Int, isLocal: Boolean) {
        val connection = app.connectionManager
        when {
            isLocal -> browseBridge().browse(packageName, parentId, query, offset) { result ->
                scope.launch(Dispatchers.Default) {
                    deliverBrowse(key, packageName, parentId, query, offset, isLocal = true, result)
                }
            }
            connection.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA_BROWSE) -> {
                val id = nextBrowseRequestId++
                pendingBrowse[id] = PendingBrowse(key, connection.currentPeerId, parentId, query, offset)
                connection.sendEvent(NetPacket.MediaBrowseRequest(id, packageName, parentId, query, offset))
                scope.launch {
                    delay(BROWSE_TIMEOUT_MS)
                    if (pendingBrowse.remove(id) != null) {
                        val result = MediaBrowseBridge.Result(error = "No answer from the other device")
                        launch(Dispatchers.Default) { deliverBrowse(key, packageName, parentId, query, offset, isLocal = false, result) }
                    }
                }
            }
            else -> scope.launch(Dispatchers.Default) {
                val result = MediaBrowseBridge.Result(error = "Update the app on the other device to browse its media")
                deliverBrowse(key, packageName, parentId, query, offset, isLocal = false, result)
            }
        }
    }

    fun handleBrowseResult(packet: NetPacket.MediaBrowseResult) {
        scope.launch {
            val pending = pendingBrowse.remove(packet.requestId) ?: return@launch
            if (pending.peerId != app.connectionManager.currentPeerId) return@launch
            val result = MediaBrowseBridge.Result(
                packet.items, packet.error, packet.recentOnly, packet.searchSupported, packet.grid, packet.offset, packet.hasMore
            )
            launch(Dispatchers.Default) {
                deliverBrowse(pending.key, packet.packageName, pending.parentId, pending.query, pending.offset, isLocal = false, result)
            }
        }
    }

    /** Decodes the icons and stores the page: call off the main thread. */
    private fun deliverBrowse(
        key: String, packageName: String, parentId: String?, query: String?, offset: Int, isLocal: Boolean,
        result: MediaBrowseBridge.Result
    ) {
        val items = result.items.map { item ->
            val bytes = item.icon
            MediaBrowseItemUi(
                mediaId = item.mediaId,
                title = item.title,
                subtitle = item.subtitle,
                browsable = item.browsable,
                playable = item.playable,
                icon = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) },
                childrenGrid = when (item.childrenStyle) { 1 -> false; 2 -> true; else -> null }
            )
        }
        val now = SystemClock.elapsedRealtime()
        if (offset > 0) {
            // "Load more": append to what's shown; a failure only ends the loading.
            val current = _browsePages.value[key] ?: return
            putPage(key, if (result.error != null) current.copy(loadingMore = false)
                else appendBrowseItems(current, offset, items, result.hasMore, now))
            return
        }
        putPage(key, MediaBrowsePage(
            packageName = packageName,
            parentId = parentId,
            query = query,
            status = if (result.error != null) MediaBrowsePage.Status.ERROR else MediaBrowsePage.Status.READY,
            items = items,
            error = result.error,
            recentOnly = result.recentOnly,
            searchSupported = result.searchSupported,
            grid = result.grid,
            updatedAt = now,
            isLocal = isLocal,
            hasMore = result.hasMore
        ))
    }

    /** Thread-safe; keeps the cache to the most recent [MAX_BROWSE_PAGES] pages. */
    private fun putPage(key: String, page: MediaBrowsePage) {
        _browsePages.update { pages ->
            val updated = LinkedHashMap(pages)
            updated.remove(key)
            updated[key] = page
            while (updated.size > MAX_BROWSE_PAGES) updated.remove(updated.keys.first())
            updated
        }
    }

    // ---- Recent conversations ---------------------------------------------------------------------

    /** Swiped away on its messenger's page. Main thread. */
    fun dismissRecent(item: OverlayNotificationItem) {
        if (recentStore.remove(item.getConversationKey())) publishRecent()
    }

    private fun publishRecent() {
        _recent.value = recentStore.entries.map { toRecentItem(it.item) }
    }

    /**
     * A recent conversation as its page shows it. The other device's replies are sent as "recent"
     * requests: only that exact conversation may receive them, never another one of the app.
     */
    private fun toRecentItem(item: OverlayNotificationItem): OverlayNotificationItem {
        val conversationKey = item.getConversationKey()
        val actions = item.actions.mapIndexed { index, action ->
            action.copy(onPerform = { text ->
                val isSent = if (item.isRemote) sendRecentAction(item, index, text) else action.onPerform(text)
                if (isSent && text != null && recentStore.recordReply(conversationKey, text)) publishRecent()
                isSent
            })
        }
        // By conversation, as the list needs unique keys: apps reuse one notification for several.
        return item.copy(key = "recent|$conversationKey", actions = actions, isRetained = true)
    }

    private fun sendRecentAction(item: OverlayNotificationItem, index: Int, text: String?): Boolean {
        val connection = app.connectionManager
        if (connection.currentPeerId != item.remotePeerId ||
            !connection.peerSupports(ConnectionManager.FEATURE_CAR_RECENT_REPLIES)) {
            Toast.makeText(app, "Can't reach the device of this conversation", Toast.LENGTH_SHORT).show()
            return false
        }
        return connection.sendEvent(NetPacket.NotificationActionRequest(item.packageName, item.notificationId, index, text, fromRecent = true))
    }

    // ---- Catalog ----------------------------------------------------------------------------------

    private suspend fun scan(): List<NetPacket.CarAppInfo> = scanMutex.withLock {
        val now = SystemClock.elapsedRealtime()
        lastScan?.let { if (now - lastScanAt < SCAN_CACHE_MS) return@withLock it }
        val result = try {
            catalog.load()
        } catch (e: Exception) {
            Log.w(TAG, "Scanning car apps failed", e)
            emptyList()
        }
        lastScan = result
        lastScanAt = now
        result
    }

    private fun NetPacket.CarAppInfo.toEntry(isLocal: Boolean) = CarAppEntry(
        packageName = branding.pkgName,
        name = branding.name,
        icon = branding.icon,
        kinds = CarAppKind.fromNames(kinds),
        isLocal = isLocal
    )
}
