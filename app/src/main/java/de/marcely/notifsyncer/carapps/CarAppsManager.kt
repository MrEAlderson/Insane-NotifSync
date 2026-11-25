package de.marcely.notifsyncer.carapps

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.network.ConnectionManager
import de.marcely.notifsyncer.network.NetPacket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An app in the overlay's Apps view. */
data class CarAppEntry(
    val packageName: String,
    val name: String,
    val icon: Bitmap?,
    val kinds: Set<CarAppKind>
)

/**
 * Experimental car apps (see [de.marcely.notifsyncer.settings.SettingsManager.experimentalCarAppsEnabled]).
 *
 * - Receiving side: asks the other device for its catalog when the Apps view opens, and keeps it
 *   while that device stays connected.
 * - Sending side: answers such a request with [CarAppCatalog]. It does nothing on its own, so a
 *   device that never receives a request never scans its apps.
 *
 * Media works the same way: the receiving side subscribes while its Apps view is open, and the
 * sending side reports its media sessions ([MediaBridge]) only while subscribed.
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
        /** A browse request without an answer by then counts as failed. */
        private const val BROWSE_TIMEOUT_MS = 25_000L
        /** A loaded library level is reused for this long before it's asked for again. */
        private const val BROWSE_FRESH_MS = 60_000L
        private const val MAX_BROWSE_PAGES = 40
    }

    private class RemoteCatalog(val peerId: String?, val apps: List<CarAppEntry>)

    private val scope = app.connectionManagerScope
    private val catalog by lazy { CarAppCatalog(app) }
    private val scanMutex = Mutex()
    private var lastScan: List<NetPacket.CarAppInfo>? = null
    private var lastScanAt = 0L

    private val remoteCatalog = MutableStateFlow(RemoteCatalog(null, emptyList()))

    /** The connected device's apps; empty once it disconnects. */
    val remoteApps: StateFlow<List<CarAppEntry>> =
        combine(remoteCatalog, app.connectionManager.connectedPeers) { catalog, peers ->
            if (catalog.peerId != null && catalog.peerId in peers) catalog.apps else emptyList()
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _localApps = MutableStateFlow<List<CarAppEntry>>(emptyList())
    /** This device's apps; only loaded when the overlay includes this device's notifications. */
    val localApps: StateFlow<List<CarAppEntry>> = _localApps.asStateFlow()

    @Volatile private var lastRemoteRequest = 0L
    @Volatile private var lastLocalLoad = 0L

    // ---- Media: sending side (main thread) ----
    private var reportBridge: MediaBridge? = null
    /** The device we report media to, while it's subscribed. */
    private var reportingTo: String? = null

    // ---- Media: receiving side ----
    /** The device we're subscribed to (written on the main thread). */
    @Volatile private var subscribedPeer: String? = null
    private var localBridge: MediaBridge? = null
    /** This device's media is watched (written on the main thread). */
    @Volatile private var localWatching = false

    private class RemoteMedia(val peerId: String?, val states: List<MediaUiState>)
    private class MediaInbox(val peerId: String?, val states: List<NetPacket.MediaStateInfo>, val isLocal: Boolean, val receivedAt: Long)

    private val remoteMedia = MutableStateFlow(RemoteMedia(null, emptyList()))
    private val localMedia = MutableStateFlow<List<MediaUiState>>(emptyList())
    /** Artwork by its key; each one arrives only once per subscription. */
    private val artCache = LruCache<String, Bitmap>(24)
    /** States are decoded one at a time, in the order they arrived. */
    private val mediaInbox = Channel<MediaInbox>(Channel.UNLIMITED)

    /** Media playing on the connected device (and on this one, if included), one per app. */
    val mediaStates: StateFlow<Map<String, MediaUiState>> =
        combine(remoteMedia, localMedia, app.connectionManager.connectedPeers) { remote, local, peers ->
            mergeMediaStates(if (remote.peerId != null && remote.peerId in peers) remote.states else emptyList(), local)
        }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private val _mediaError = MutableStateFlow<MediaError?>(null)
    /** The last media command that failed. */
    val mediaError: StateFlow<MediaError?> = _mediaError.asStateFlow()

    init {
        scope.launch(Dispatchers.Default) {
            for (item in mediaInbox) decodeMedia(item)
        }
        // A device left: stop reporting to it, and forget the subscription to it.
        scope.launch {
            app.connectionManager.connectedPeers.collect { peers ->
                if (reportingTo != null && reportingTo !in peers) stopReporting()
                if (subscribedPeer != null && subscribedPeer !in peers) subscribedPeer = null
                // Browse pages of a device that left (or was replaced) are stale.
                pendingBrowse.clear()
                if (_browsePages.value.values.any { !it.isLocal }) {
                    _browsePages.update { pages -> pages.filterValues { it.isLocal } }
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
                    _localApps.value = scan().map { it.toEntry() }
                }
            }
        }
    }

    /** Sending side: the other device asked for our catalog. */
    fun handleRequest() {
        // Only a peer that announced the feature can read the answer.
        if (!app.connectionManager.peerSupports(ConnectionManager.FEATURE_CAR_APPS)) return
        scope.launch(Dispatchers.IO) {
            val apps = scan()
            app.connectionManager.sendEvent(NetPacket.CarAppsList(apps))
        }
    }

    /** Receiving side: the other device's catalog arrived. */
    fun handleList(packet: NetPacket.CarAppsList) {
        if (!app.settingsManager.experimentalCarAppsEnabled) return
        val peerId = app.connectionManager.currentPeerId
        remoteCatalog.value = RemoteCatalog(peerId, packet.apps.map { it.toEntry() })
    }

    // ---- Media: sending side ------------------------------------------------------------------

    /** The other device opened or closed its Apps view. */
    fun handleMediaSubscribe(packet: NetPacket.MediaSubscribe) {
        scope.launch {
            val connection = app.connectionManager
            if (packet.active && connection.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA)) {
                reportingTo = connection.currentPeerId
                // Restarting resends everything, the artwork included: the other side may have none.
                val bridge = reportBridge()
                bridge.stop()
                bridge.start()
            } else {
                stopReporting()
            }
        }
    }

    fun handleMediaCommand(packet: NetPacket.MediaCommand) {
        scope.launch {
            if (!app.connectionManager.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA)) return@launch
            val command = MediaCommandType.fromName(packet.command) ?: return@launch
            reportBridge().execute(packet.packageName, command, packet.query, packet.mediaId)
        }
    }

    private fun stopReporting() {
        reportingTo = null
        reportBridge?.stop()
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
            }
        } else if (subscribedPeer != null) {
            if (peerHasMedia && subscribedPeer == peer) connection.sendEvent(NetPacket.MediaSubscribe(false))
            subscribedPeer = null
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

    /** Whether [packageName] belongs to this device rather than the connected one. */
    private fun isLocalApp(packageName: String): Boolean {
        val state = mediaStates.value[packageName]
        return when {
            state != null -> state.isLocal
            remoteApps.value.any { it.packageName == packageName } -> false
            else -> _localApps.value.any { it.packageName == packageName }
        }
    }

    /** Play, pause, skip, search or play a browse item in [packageName], wherever it is. Main thread. */
    fun sendMediaCommand(packageName: String, command: MediaCommandType, query: String? = null, mediaId: String? = null) {
        if (!app.settingsManager.experimentalCarAppsEnabled) return
        _mediaError.value = null
        val connection = app.connectionManager
        val feature = if (command == MediaCommandType.PLAY_ITEM) ConnectionManager.FEATURE_CAR_MEDIA_BROWSE
            else ConnectionManager.FEATURE_CAR_MEDIA
        when {
            isLocalApp(packageName) -> localBridge().execute(packageName, command, query, mediaId)
            connection.peerSupports(feature) ->
                connection.sendEvent(NetPacket.MediaCommand(packageName, command.name, query, mediaId))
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
        browseSession = { pkg -> browseBridge?.sessionToken(pkg) }
    ).also { localBridge = it }

    // ---- Browsing: sending side -----------------------------------------------------------------

    /** One bridge for this device's apps, serving both the other device and this one's overlay. */
    private var browseBridge: MediaBrowseBridge? = null

    private fun browseBridge(): MediaBrowseBridge =
        browseBridge ?: MediaBrowseBridge(app, scope).also { browseBridge = it }

    fun handleBrowseRequest(packet: NetPacket.MediaBrowseRequest) {
        scope.launch {
            if (!app.connectionManager.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA_BROWSE)) return@launch
            browseBridge().browse(packet.packageName, packet.parentId, packet.query) { result ->
                if (app.connectionManager.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA_BROWSE)) {
                    app.connectionManager.sendEvent(
                        NetPacket.MediaBrowseResult(
                            requestId = packet.requestId,
                            packageName = packet.packageName,
                            items = result.items,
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

    private class PendingBrowse(val key: String, val peerId: String?, val parentId: String?, val query: String?)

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

    /**
     * Loads a level of [packageName]'s library (null: its root), or its search results for [query].
     * Fresh pages and requests already underway are reused unless [force]. Main thread.
     */
    fun requestBrowse(packageName: String, parentId: String?, query: String?, force: Boolean = false) {
        if (!app.settingsManager.experimentalCarAppsEnabled) return
        val key = mediaBrowseKey(packageName, parentId, query)
        val now = SystemClock.elapsedRealtime()
        val existing = _browsePages.value[key]
        if (!force && existing != null) {
            when (existing.status) {
                MediaBrowsePage.Status.LOADING -> if (now - existing.updatedAt < BROWSE_TIMEOUT_MS) return
                MediaBrowsePage.Status.READY -> if (now - existing.updatedAt < BROWSE_FRESH_MS) return
                MediaBrowsePage.Status.ERROR -> {}
            }
        }

        val isLocal = isLocalApp(packageName)
        // Keep what's there while it reloads.
        putPage(key, MediaBrowsePage(
            packageName, parentId, query, MediaBrowsePage.Status.LOADING,
            items = existing?.items.orEmpty(),
            recentOnly = existing?.recentOnly == true,
            searchSupported = existing?.searchSupported == true,
            grid = existing?.grid == true,
            updatedAt = now,
            isLocal = isLocal
        ))

        val connection = app.connectionManager
        when {
            isLocal -> browseBridge().browse(packageName, parentId, query) { result ->
                scope.launch(Dispatchers.Default) {
                    putPage(key, result.toPage(packageName, parentId, query, isLocal = true))
                }
            }
            connection.peerSupports(ConnectionManager.FEATURE_CAR_MEDIA_BROWSE) -> {
                val id = nextBrowseRequestId++
                pendingBrowse[id] = PendingBrowse(key, connection.currentPeerId, parentId, query)
                connection.sendEvent(NetPacket.MediaBrowseRequest(id, packageName, parentId, query))
                scope.launch {
                    delay(BROWSE_TIMEOUT_MS)
                    if (pendingBrowse.remove(id) != null) {
                        putPage(key, errorPage(packageName, parentId, query, "No answer from the other device"))
                    }
                }
            }
            else -> putPage(key, errorPage(packageName, parentId, query, "Update the app on the other device to browse its media"))
        }
    }

    fun handleBrowseResult(packet: NetPacket.MediaBrowseResult) {
        scope.launch {
            val pending = pendingBrowse.remove(packet.requestId) ?: return@launch
            if (pending.peerId != app.connectionManager.currentPeerId) return@launch
            val result = MediaBrowseBridge.Result(packet.items, packet.error, packet.recentOnly, packet.searchSupported, packet.grid)
            launch(Dispatchers.Default) {
                putPage(pending.key, result.toPage(packet.packageName, pending.parentId, pending.query, isLocal = false))
            }
        }
    }

    private fun errorPage(packageName: String, parentId: String?, query: String?, error: String) = MediaBrowsePage(
        packageName, parentId, query, MediaBrowsePage.Status.ERROR,
        error = error, updatedAt = SystemClock.elapsedRealtime(), isLocal = false
    )

    /** Decodes the icons: call off the main thread. */
    private fun MediaBrowseBridge.Result.toPage(packageName: String, parentId: String?, query: String?, isLocal: Boolean): MediaBrowsePage {
        val uiItems = items.map { item ->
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
        return MediaBrowsePage(
            packageName = packageName,
            parentId = parentId,
            query = query,
            status = if (error != null) MediaBrowsePage.Status.ERROR else MediaBrowsePage.Status.READY,
            items = uiItems,
            error = error,
            recentOnly = recentOnly,
            searchSupported = searchSupported,
            grid = grid,
            updatedAt = SystemClock.elapsedRealtime(),
            isLocal = isLocal
        )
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

    private fun decodeMedia(item: MediaInbox) {
        val states = item.states.map { info ->
            val key = info.artKey
            val bytes = info.art
            val art = when {
                key == null -> null
                bytes != null -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { artCache.put(key, it) }
                else -> artCache.get(key)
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
                isLocal = item.isLocal
            )
        }
        if (item.isLocal) {
            // Stopped in the meantime: don't bring the states back.
            if (localWatching) localMedia.value = states
        } else if (item.peerId != null && item.peerId == subscribedPeer) {
            remoteMedia.value = RemoteMedia(item.peerId, states)
        }
    }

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

    private fun NetPacket.CarAppInfo.toEntry() = CarAppEntry(
        packageName = branding.pkgName,
        name = branding.name,
        icon = branding.icon,
        kinds = CarAppKind.fromNames(kinds)
    )
}
