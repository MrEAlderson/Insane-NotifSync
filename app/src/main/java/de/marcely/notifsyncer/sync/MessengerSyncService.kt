package de.marcely.notifsyncer.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import de.marcely.notifsyncer.security.SecurityManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.network.ConnectionManager
import de.marcely.notifsyncer.network.ConnectionStatus
import de.marcely.notifsyncer.network.toDisplayString
import de.marcely.notifsyncer.ui.MainActivity
import de.marcely.notifsyncer.utils.onEachSafely
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

class MessengerSyncService : NotificationListenerService() {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob() + CoroutineExceptionHandler { _, t ->
        Log.e("SyncService", "Uncaught coroutine error", t)
    })
    private lateinit var app: MessengerApp
    private lateinit var sendProcessor: NotificationSendProcessor
    lateinit var receiveProcessor: NotificationReceiveProcessor
    lateinit var renderer: MirrorRenderer
    private lateinit var networkReceiver: NetworkReceiver
    lateinit var notificationManager: NotificationManager
    /** See [needsForeground]. */
    @Volatile private var keepForeground = false

    private var isListenerConnected = false
    /**
     * Serial background dispatcher for the receive pipeline and state handling: keeps the old
     * one-at-a-time ordering of the Main collectors without blocking Main on icon decoding,
     * channel creation, PackageManager lookups and activeNotifications binder calls.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val pipeline = Dispatchers.Default.limitedParallelism(1)
    private var bulkSyncJob: Job? = null
    /** A pending [fillSyncGaps] pass after a send was dropped. */
    @Volatile private var gapFillJob: Job? = null
    /** When the running full sync read the notifications: older ones count as already existing. */
    @Volatile private var bulkSyncStartedAt = 0L
    /**
     * Posts and removals are sent in the order the system reported them: a removal overtaking
     * (or overtaken by) a re-post of the same ID would leave the peer with the wrong state.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val outgoing = Dispatchers.Default.limitedParallelism(1)

    companion object {
        const val STATUS_NOTIFICATION_ID = 100
        const val ACTION_REMOTE_INPUT = "de.marcely.notifsyncer.ACTION_REMOTE_INPUT"
        private val OS_STATUS_PACKAGES = setOf("android", "com.android.systemui")
        private const val RECENT_ACTIONS_MAX = 50
        private const val RECENT_ACTIONS_KEEP_MS = 12 * 60 * 60 * 1000L

        /**
         * Passes after the full sync that send what it didn't (see [fillSyncGaps]): a notification
         * the listener only reports a little later (the app was just reinstalled), or one whose
         * packet was dropped while the connection was still settling.
         */
        internal val SYNC_GAP_PASSES_MS = longArrayOf(2_000L, 8_000L)

        /** Whether a notification posted at [postTime] already existed when the full sync started at [syncStartedAt]. */
        internal fun isInitialSyncItem(postTime: Long, syncStartedAt: Long): Boolean =
            syncStartedAt > 0L && postTime <= syncStartedAt
        /** Pause before a pass that resends what the connection dropped. */
        private const val GAP_FILL_DELAY_MS = 2_000L

        /**
         * Whether the process has to stay in the foreground, or the system freezes it with the
         * screen off: a peer is connected, one is being connected to, or one is waited for.
         */
        internal fun needsForeground(
            status: ConnectionStatus,
            isAnyPeerConnected: Boolean,
            isAutomaticSearchAllowed: () -> Boolean
        ): Boolean = isAnyPeerConnected || when (status) {
            is ConnectionStatus.Scanning,
            is ConnectionStatus.Connecting,
            is ConnectionStatus.Handshaking,
            is ConnectionStatus.PairingRequested,
            is ConnectionStatus.Connected -> true
            is ConnectionStatus.ServerListening -> isAutomaticSearchAllowed()
            is ConnectionStatus.Idle,
            is ConnectionStatus.Error -> false
        }
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        app = application as MessengerApp
        sendProcessor = NotificationSendProcessor(this)
        receiveProcessor = NotificationReceiveProcessor(this)
        renderer = MirrorRenderer(this)
        networkReceiver = NetworkReceiver(app.syncController)
        notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        createNotificationChannels()
        // Nothing is mirrored yet in this process; anything still showing is left over.
        cancelOrphanedMirrors()
        registerNetworkReceiver()

        app.overlayManager.syncService = this
        app.overlayManager.checkConsistency()
        checkAndStartOverlayService()

        app.connectionManager.connectionStatus.onEachSafely("SyncService", "react to the status") { status ->
            if (status is ConnectionStatus.Connected) {
                sendProcessor.reset()
                app.syncController.onPeerConnected(status.peerId)

                sendActiveNotifications()
            } else if (status is ConnectionStatus.Idle || status is ConnectionStatus.Error) {
                clearMirroredNotifications()
            }
            updateStatusNotification(status)
        }.launchIn(scope + pipeline)

        combine(
            app.connectionManager.connectionStatus,
            app.connectionManager.isAnyPeerConnected,
            app.syncController.networkVersion,
            app.settingsManager.settingsChanged.onStart { emit(Unit) }
        ) { status, connected, _, _ -> status to connected }
            // Reading the Wi-Fi state is a binder call.
            .map { (status, connected) ->
                try {
                    needsForeground(status, connected, app.syncController::isAutomaticSearchAllowed)
                } catch (e: Exception) {
                    Log.w("SyncService", "Can't tell whether searching is allowed", e)
                    true
                }
            }
            .flowOn(Dispatchers.IO)
            .distinctUntilChanged()
            .onEachSafely("SyncService", "change the foreground state") { needed ->
                keepForeground = needed
                updateStatusNotification(app.connectionManager.connectionStatus.value)
            }
            .launchIn(scope + pipeline)

        // A device left (also when another one takes its place): drop what it mirrored. The status
        // alone can't tell: a normal disconnect goes back to ServerListening, and a search for
        // another device shows Scanning while this one is still connected.
        var previousPeers = app.connectionManager.connectedPeers.value
        app.connectionManager.connectedPeers.onEachSafely("SyncService", "react to the connected devices") { peers ->
            val left = previousPeers - peers
            previousPeers = peers
            if (left.isNotEmpty()) {
                Log.d("SyncService", "Peer(s) $left disconnected, clearing their notifications")
                clearMirroredNotifications()
            }
        }.launchIn(scope + pipeline)

        app.connectionManager.incomingEvents.onEachSafely("SyncService", "handle an incoming event") { event ->
            guarded("handle ${event::class.simpleName}") { handleIncomingEvent(event) }
        }.launchIn(scope + pipeline)

        // settingsChanged fires for every setting (including each tick of a slider drag), but only
        // the persistent-notification switch (and its parent "Show Notifications") affects the status
        // notification. Rebuilding it on every emission costs a startForeground() IPC and can trip
        // the notification rate limit.
        app.settingsManager.settingsChanged
            .map { app.settingsManager.showNotifications && app.settingsManager.showPersistentNotification }
            .distinctUntilChanged()
            .onEachSafely("SyncService", "update the status notification") { updateStatusNotification(app.connectionManager.connectionStatus.value) }
            .launchIn(scope + pipeline)

        app.settingsManager.syncFilterChanged
            .debounce(500)
            .onEachSafely("SyncService", "apply the app filter") { onSyncFilterChanged() }
            .launchIn(scope + pipeline)

        app.settingsManager.showNotificationsFlow.onEachSafely("SyncService", "show or hide the mirrors") { enabled ->
            if (!enabled) {
                receiveProcessor.cancelSystemNotifications()
            } else {
                receiveProcessor.postSystemNotifications()
            }
        }.launchIn(scope + pipeline)

        app.syncController.onNetworkChanged()
    }

    override fun onDestroy() {
        // Stop the pipeline first so nothing re-posts mirrored notifications after we clear them.
        scope.cancel()
        if (app.overlayManager.syncService === this) {
            app.overlayManager.syncService = null
        }
        try {
            // No status update here: that would call startForeground() on a dying service.
            clearMirroredNotifications(updateStatus = false)
        } catch (_: Exception) {}
        super.onDestroy()
        if (::networkReceiver.isInitialized) {
            try {
                unregisterReceiver(networkReceiver)
            } catch (e: IllegalArgumentException) {
                Log.w("SyncService", "Network receiver was not registered", e)
            }
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager.createNotificationChannel(NotificationChannel(MirrorRenderer.CHANNEL_ID, getString(R.string.channel_mirrored), NotificationManager.IMPORTANCE_DEFAULT))
            notificationManager.createNotificationChannel(NotificationChannel("sync_status", getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW))
            // Made only when it is needed; if it exists, its name follows the language too.
            if (notificationManager.getNotificationChannel("sync_background") != null) {
                notificationManager.createNotificationChannel(NotificationChannel("sync_background", getString(R.string.channel_background), NotificationManager.IMPORTANCE_MIN))
            }
        }
    }

    private var shownLanguage: String? = null

    /** What is already on display elsewhere in Android follows a change of the language right away. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val language = getString(R.string.language_tag)
        if (language == shownLanguage) return
        shownLanguage = language
        createNotificationChannels()
        updateStatusNotification(app.connectionManager.connectionStatus.value)
        app.destinationSharingManager.updateShortcuts()
    }

    private fun registerNetworkReceiver() {
        val filter = IntentFilter().apply {
            addAction("android.net.wifi.STATE_CHANGE")
            addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(networkReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(networkReceiver, filter)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isListenerConnected = true
        app.overlayManager.syncService = this
        app.overlayManager.checkConsistency()

        checkAndStartOverlayService()
        if (app.connectionManager.connectionStatus.value is ConnectionStatus.Connected) {
            sendActiveNotifications()
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isListenerConnected = false
    }

    private fun handleIncomingEvent(event: NetPacket) {
        when (event) {
            is NetPacket.NotificationAbsolute -> handleIncomingAbsolute(event)
            is NetPacket.NotificationDelta -> handleIncomingDelta(event)
            is NetPacket.NotificationRemoved -> {
                receiveProcessor.remove(event.packageName, event.notificationId)
            }
            is NetPacket.NotificationSwipeRequest -> handleSwipeRequest(event.id)
            is NetPacket.NotificationActionRequest -> {
                val done = handleRemoteAction(event)
                if (event.requestId != 0L && app.connectionManager.peerSupports(ConnectionManager.FEATURE_ACTION_RESULT)) {
                    app.connectionManager.sendEvent(NetPacket.NotificationActionResult(event.requestId, done))
                }
            }
            is NetPacket.NotificationActionResult -> app.overlayManager.onActionResult(event)
            is NetPacket.SyncSettings -> {
                // The peer stopped sending: drop its mirrors. It started again: fetch everything,
                // since it sent nothing while it was off.
                if (!event.isEnabled) clearMirroredNotifications()
                else app.connectionManager.sendEvent(NetPacket.RequestAll)
            }
            is NetPacket.RequestAll -> {
                sendActiveNotifications()
            }
            is NetPacket.SharedDestination -> {
                app.destinationSharingManager.handleIncomingSharedDestination(event)
            }
            is NetPacket.SharedDestinationResult -> {
                app.destinationSharingManager.handleSharedDestinationResult(event)
            }
            // NetPacket.AssistantAction*: AssistantActionsManager listens itself (no notification access needed).
            is NetPacket.CarAppsRequest -> app.carAppsManager.handleRequest()
            is NetPacket.CarAppsList -> app.carAppsManager.handleList(event)
            is NetPacket.MediaSubscribe -> app.carAppsManager.handleMediaSubscribe(event)
            is NetPacket.MediaCommand -> app.carAppsManager.handleMediaCommand(event)
            is NetPacket.MediaStates -> app.carAppsManager.handleMediaStates(event)
            is NetPacket.MediaCommandFailed -> app.carAppsManager.handleMediaCommandFailed(event)
            is NetPacket.MediaBrowseRequest -> app.carAppsManager.handleBrowseRequest(event)
            is NetPacket.MediaBrowseResult -> app.carAppsManager.handleBrowseResult(event)
            else -> {}
        }
    }

    /**
     * Runs [block] so that its failure stays with this one item: thrown further, it would end the
     * collection of incoming events or the rest of a bulk sync. Errors too: a method missing on
     * this Android version is a NoSuchMethodError, not an Exception.
     */
    private inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("SyncService", "Failed to $what", e)
        } catch (e: LinkageError) {
            Log.e("SyncService", "Failed to $what", e)
        }
    }

    private fun handleIncomingAbsolute(event: NetPacket.NotificationAbsolute) {
        val peerId = app.connectionManager.currentPeerId ?: return
        val peerInfo = app.securityManager.getAuthorizedDevices().find { it.id == peerId }

        // isPeerSyncEnabled is the peer's own "Sending" switch for us (it tells us via SyncSettings).
        if (peerInfo?.isPeerSyncEnabled == true)
            receiveProcessor.handle(event)
        else
            Log.w("SyncService", "Received absolute data for ${event.packageName} although we don't want any from the peer?!")
    }

    private fun handleIncomingDelta(event: NetPacket.NotificationDelta) {
        if (!isSyncWithCurrentPeer { it.isPeerSyncEnabled }) return
        receiveProcessor.handle(event)
    }

    /**
     * Our own notifications and the mirrors we post (in stealth mode under the source app's
     * package). Only the marker tells: app and ID alone also match the real notifications of an
     * app installed on both devices.
     */
    fun isFromShowNotificationsFeature(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName == packageName) return true
        val extras = sbn.notification.extras ?: return false
        if (extras.getBoolean("de.marcely.notifsyncer.IS_MIRRORED", false)) return true
        if (extras.getBoolean(MirrorRenderer.EXTRA_IS_MIRRORED, false)) return true
        return false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // A clock app's own layout is read here, on the main thread (views are created for it);
        // the overlay and the sync below find it cached.
        try {
            de.marcely.notifsyncer.overlay.ClockViews.get(this, sbn)
        } catch (e: Exception) {
            Log.w("SyncService", "Couldn't read a clock layout", e)
        }
        scope.launch(outgoing) {
            try {
                app.overlayManager.onLocalNotificationPosted(sbn)
            } catch (e: Exception) {
                Log.e("SyncService", "Failed to post to overlay manager", e)
            }
            try {
                if (!isFromShowNotificationsFeature(sbn)) {
                    if (app.connectionManager.connectionStatus.value is ConnectionStatus.Connected) {
                        syncNotificationInternal(sbn)
                    }
                }
            } catch (e: Exception) {
                Log.e("SyncService", "Failed to sync posted notification", e)
            }
        }
    }

    private fun isAllowedBySyncFilter(pkg: String): Boolean {
        return if (app.settingsManager.syncAllApps) {
            // "Sync all" means all apps, not the OS's own status notifications (USB, wireless
            // debugging, "app is running in background"...), which only make sense on this device.
            pkg !in OS_STATUS_PACKAGES
        } else {
            pkg in app.settingsManager.appWhitelist
        }
    }

    /**
     * The app filter changed while connected: withdraw what the peer may no longer see, then
     * resend the rest so newly included apps show up without waiting for a reconnect.
     */
    private fun onSyncFilterChanged() {
        if (app.connectionManager.connectionStatus.value !is ConnectionStatus.Connected) return
        for ((pkg, id) in sendProcessor.removeWhere { !isAllowedBySyncFilter(it) }) {
            app.connectionManager.sendEvent(NetPacket.NotificationRemoved(pkg, id))
        }
        sendActiveNotifications()
    }

    private inline fun isSyncWithCurrentPeer(flag: (SecurityManager.DeviceInfo) -> Boolean): Boolean {
        val peerId = app.connectionManager.currentPeerId ?: return false
        val peerInfo = app.securityManager.getAuthorizedDevices().find { it.id == peerId } ?: return false
        return flag(peerInfo)
    }

    private fun syncNotificationInternal(sbn: StatusBarNotification, initialSync: Boolean = false) {
        // Our "Sending" switch for the connected device.
        if (!isSyncWithCurrentPeer { it.isSyncEnabled }) return
        if (!isAllowedBySyncFilter(sbn.packageName)) return
        // Summaries the system bundles on its own (hidden FLAG_AUTOGROUP_SUMMARY) carry no content.
        if (sbn.notification.flags and 0x400 != 0) {
            return
        }

        val event = sendProcessor.compute(sbn, initialSync) ?: return
        if (!app.connectionManager.sendEvent(event)) {
            // Not sent: forget it, so it isn't taken as known to the peer and goes out in full
            // with the next pass instead of being skipped as unchanged.
            sendProcessor.remove(sbn.packageName, de.marcely.notifsyncer.utils.Utils.getNotificationUniqueId(sbn))
            scheduleGapFill()
        }
    }

    /** Runs [fillSyncGaps] soon, unless a pass is already waiting. */
    private fun scheduleGapFill() {
        if (gapFillJob?.isActive == true) return
        gapFillJob = scope.launch(Dispatchers.Default) {
            delay(GAP_FILL_DELAY_MS)
            fillSyncGaps()
        }
    }

    /**
     * Sends every active notification the peer doesn't have yet (one [sendProcessor] doesn't
     * know); the ones it has are left alone. Those that existed before the full sync count as
     * part of it, so the receiver doesn't pop them up as new.
     */
    private fun fillSyncGaps() {
        if (!isListenerConnected || app.connectionManager.connectionStatus.value !is ConnectionStatus.Connected) return
        val active = try { activeNotifications } catch (e: Exception) { null } ?: return
        val startedAt = bulkSyncStartedAt
        for (sbn in active) {
            if (isFromShowNotificationsFeature(sbn)) continue
            if (sendProcessor.contains(sbn.packageName, de.marcely.notifsyncer.utils.Utils.getNotificationUniqueId(sbn))) continue
            guarded("send ${sbn.packageName}") {
                syncNotificationInternal(sbn, initialSync = isInitialSyncItem(sbn.postTime, startedAt))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateStatusNotification(app.connectionManager.connectionStatus.value)

        when (intent?.action) {
            ACTION_REMOTE_INPUT -> {
                val packageName = intent.getStringExtra("packageName") ?: return START_NOT_STICKY
                val notificationId = intent.getIntExtra("notificationId", -1)
                val actionIndex = intent.getIntExtra("actionIndex", -1)
                val results = androidx.core.app.RemoteInput.getResultsFromIntent(intent)
                val replyText = results?.getCharSequence("reply_text")?.toString()

                app.connectionManager.sendEvent(NetPacket.NotificationActionRequest(
                    packageName,
                    notificationId,
                    actionIndex,
                    replyText))
            }
            MirrorRenderer.ACTION_CLICK -> {
                val isStealth = isStealthMode()
                if (!isStealth) {
                    Toast.makeText(this, R.string.event_open_on_sender, Toast.LENGTH_LONG).show()
                }
            }
        }
        return START_STICKY
    }

    /**
     * Experimental car apps: reply actions of conversations whose notification is gone, so the
     * other device can still answer them from its recent conversations. Kept only while the
     * connected device can ask for them, at most [RECENT_ACTIONS_MAX], for [RECENT_ACTIONS_KEEP_MS].
     */
    private class RecentActions(val actions: Array<android.app.Notification.Action>, val at: Long)
    private val recentReplyActions = object : LinkedHashMap<String, RecentActions>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RecentActions>?) = size > RECENT_ACTIONS_MAX
    }

    private fun rememberReplyActions(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        if (!app.connectionManager.peerSupports(de.marcely.notifsyncer.network.ConnectionManager.FEATURE_CAR_RECENT_REPLIES)) return
        val actions = sbn.notification.actions ?: return
        if (actions.none { !it.remoteInputs.isNullOrEmpty() }) return
        val key = "${sbn.packageName}:${de.marcely.notifsyncer.utils.Utils.getNotificationUniqueId(sbn)}"
        synchronized(recentReplyActions) {
            recentReplyActions[key] = RecentActions(actions, System.currentTimeMillis())
        }
    }

    /** Presses a button of a notification (or replies) for the other device. False if that failed. */
    private fun handleRemoteAction(request: NetPacket.NotificationActionRequest): Boolean {
        val activeNotifs = try { activeNotifications } catch (_: Exception) { null } ?: return false
        val exact = activeNotifs.find {
            it.packageName == request.packageName &&
            (de.marcely.notifsyncer.utils.Utils.getNotificationUniqueId(it) == request.notificationId || it.id == request.notificationId)
        }
        val actions: Array<android.app.Notification.Action>? = exact?.notification?.actions
            // Its app cleared the notification (often after an earlier reply): the remembered button still works.
            ?: synchronized(recentReplyActions) {
                recentReplyActions["${request.packageName}:${request.notificationId}"]
                    ?.takeIf { System.currentTimeMillis() - it.at < RECENT_ACTIONS_KEEP_MS }
                    ?.actions
            }
            // A reply must never go to another conversation of the same app.
            ?: if (exact != null || request.fromRecent || request.replyText != null) null
            else activeNotifs.find { it.packageName == request.packageName }?.notification?.actions
        val action = actions?.getOrNull(request.actionIndex)
        if (action == null) {
            Log.w("SyncService", "Action ${request.actionIndex} for ${request.packageName} isn't possible anymore")
            return false
        }

        try {
            if (request.replyText != null && action.remoteInputs != null && action.remoteInputs.isNotEmpty()) {
                val intent = Intent().apply {
                    addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                }
                val bundle = android.os.Bundle()
                for (remoteInput in action.remoteInputs) {
                    val key = remoteInput.resultKey
                    if (key != null) {
                        bundle.putCharSequence(key, request.replyText)
                    }
                }
                if (bundle.isEmpty && action.remoteInputs.isNotEmpty()) {
                    val key = action.remoteInputs[0].resultKey ?: "reply_text"
                    bundle.putCharSequence(key, request.replyText)
                }

                android.app.RemoteInput.addResultsToIntent(action.remoteInputs, intent, bundle)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    android.app.RemoteInput.setResultsSource(intent, android.app.RemoteInput.SOURCE_FREE_FORM_INPUT)
                }

                action.actionIntent.send(this, 0, intent)
            } else {
                action.actionIntent.send()
            }
            Log.i("SyncService", "Successfully executed remote action ${request.actionIndex} for ${request.packageName}")
            return true
        } catch (e: Exception) {
            Log.e("SyncService", "Failed to execute remote action", e)
            return false
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        super.onNotificationRemoved(sbn, rankingMap, reason)
        if (reason == REASON_CANCEL || reason == REASON_CANCEL_ALL) {
            syncMirroredDismissal(sbn)
        }
        de.marcely.notifsyncer.overlay.ClockViews.forget(sbn.key)
        try { rememberReplyActions(sbn) } catch (e: Exception) { Log.w("SyncService", "Couldn't remember reply actions", e) }
        scope.launch(outgoing) {
            try {
                app.overlayManager.onLocalNotificationRemoved(sbn.key)
            } catch (e: Exception) {
                Log.e("SyncService", "Failed to remove from overlay manager", e)
            }
            try {
                if (!isFromShowNotificationsFeature(sbn)) {
                    val notifId = de.marcely.notifsyncer.utils.Utils.getNotificationUniqueId(sbn)
                    // The peer forgets it, so a re-post of this ID must be sent in full again.
                    sendProcessor.remove(sbn.packageName, notifId)
                    if (app.connectionManager.connectionStatus.value is ConnectionStatus.Connected) {
                        app.connectionManager.sendEvent(NetPacket.NotificationRemoved(sbn.packageName, notifId))
                    }
                }
            } catch (e: Exception) {
                Log.e("SyncService", "Failed to sync notification removal", e)
            }
        }
    }

    /**
     * The user dismissed one of our mirrored notifications in the shade. With Swipe Sync on, ask
     * the source device to dismiss the original too (same key format the overlay uses).
     */
    private fun syncMirroredDismissal(sbn: StatusBarNotification) {
        if (sbn.packageName != packageName) return
        val extras = sbn.notification.extras ?: return
        if (!extras.getBoolean(MirrorRenderer.EXTRA_IS_MIRRORED, false)) return
        val sourcePkg = extras.getString(MirrorRenderer.EXTRA_SOURCE_PKG) ?: return
        if (!extras.containsKey(MirrorRenderer.EXTRA_SOURCE_ID)) return
        val sourceId = extras.getInt(MirrorRenderer.EXTRA_SOURCE_ID)
        if (!app.settingsManager.showNotifications || !app.settingsManager.swipeSyncEnabled) return
        if (app.connectionManager.connectionStatus.value !is ConnectionStatus.Connected) return
        app.connectionManager.sendEvent(NetPacket.NotificationSwipeRequest("remote_${sourcePkg}_$sourceId"))
    }

    /**
     * Background sync started: show the bubble if "Auto-Start Floating Bubble" is on. With it off,
     * the bubble still comes up when the app is opened (see MessengerApp) or the overlay is enabled.
     */
    private fun checkAndStartOverlayService() {
        val settings = app.settingsManager
        if (settings.overlayEnabled && settings.overlayAutoStart && android.provider.Settings.canDrawOverlays(this)) {
            try {
                val intent = Intent(this, de.marcely.notifsyncer.overlay.NotificationOverlayService::class.java)
                startService(intent)
            } catch (e: Exception) {
                Log.e("SyncService", "Failed to start NotificationOverlayService", e)
            }
        }
    }

    // Swiping the app out of recents doesn't stop sync (the listener keeps running), so the
    // mirrored notifications stay valid and are no longer cleared here.

    /**
     * The peer sends the overlay key of a mirrored item ("remote_<pkg>_<id>", where id is our
     * [Utils.getNotificationUniqueId]) rather than a StatusBarNotification key, so resolve it
     * against our active notifications. A real sbn key is accepted too.
     */
    private fun handleSwipeRequest(key: String) {
        val active = try { activeNotifications } catch (_: Exception) { null } ?: return
        val sbn = active.find { it.key == key }
            ?: active.find { "remote_${it.packageName}_${de.marcely.notifsyncer.utils.Utils.getNotificationUniqueId(it)}" == key }
        if (sbn == null) {
            Log.d("SyncService", "Swipe request for unknown notification $key")
            return
        }
        try {
            cancelNotification(sbn.key)
        } catch (e: Exception) {
            Log.w("SyncService", "Failed to cancel swiped notification", e)
        }
    }

    @Synchronized
    private fun updateStatusNotification(status: ConnectionStatus) {
        if (!::notificationManager.isInitialized) {
            notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        }

        val showStatus = app.settingsManager.showNotifications && app.settingsManager.showPersistentNotification &&
            NotificationManagerCompat.from(this).areNotificationsEnabled()

        if (!showStatus && !keepForeground) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {}
            try {
                notificationManager.cancel(STATUS_NOTIFICATION_ID)
            } catch (_: Exception) {}
            return
        }

        // A foreground service must have a notification. With the status turned off it is a
        // silent, collapsed one on its own channel, which the user can hide in system settings.
        val channelId = if (showStatus) "sync_status" else "sync_background"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (notificationManager.getNotificationChannel(channelId) == null) {
                val channel = if (showStatus) {
                    NotificationChannel(channelId, getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW)
                } else {
                    NotificationChannel(channelId, getString(R.string.channel_background), NotificationManager.IMPORTANCE_MIN)
                }
                notificationManager.createNotificationChannel(channel)
            }
        }

        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.status_title))
            .setContentText(if (showStatus) status.toDisplayString(this) else getString(R.string.status_background))
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .setPriority(if (showStatus) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_MIN)

        val notification = builder.build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    STATUS_NOTIFICATION_ID,
                    notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(STATUS_NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e("SyncService", "Failed to start foreground notification, falling back to notify()", e)
            try {
                notificationManager.notify(STATUS_NOTIFICATION_ID, notification)
            } catch (e2: Exception) {
                Log.e("SyncService", "Failed to post notification fallback", e2)
            }
        }
    }

    @Synchronized // called from Main (onListenerConnected) and the pipeline; guards bulkSyncJob
    private fun sendActiveNotifications() {
        if (!isListenerConnected || app.connectionManager.connectionStatus.value !is ConnectionStatus.Connected) {
            Log.d("SyncService", "Sync deferred: listenerReady=$isListenerConnected, connected=${app.connectionManager.connectionStatus.value is ConnectionStatus.Connected}")
            return
        }

        // Connected, onListenerConnected and RequestAll can all trigger this; a newer request
        // supersedes the older one instead of running in parallel with interleaved resets.
        bulkSyncJob?.cancel()
        bulkSyncJob = scope.launch(Dispatchers.Default) {
            delay(500)
            try {
                sendProcessor.reset()
                bulkSyncStartedAt = System.currentTimeMillis()
                val active = try { activeNotifications } catch (e: Exception) { null }
                Log.i("SyncService", "Processing bulk sync for ${active?.size ?: 0} notifications")

                active?.forEach { sbn ->
                    ensureActive()
                    if (sbn.packageName == packageName) {
                        Log.i("SyncService", "Don't send notification from ourselves (${sbn.packageName})")
                        return@forEach
                    }
                    if (isFromShowNotificationsFeature(sbn)) {
                        Log.i("SyncService", "Don't send mirrored notification (${sbn.packageName})")
                        return@forEach
                    }

                    // Already existing notifications: the receiver must not treat them as new.
                    guarded("send ${sbn.packageName}") { syncNotificationInternal(sbn, initialSync = true) }
                }

                for (pause in SYNC_GAP_PASSES_MS) {
                    delay(pause)
                    fillSyncGaps()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SyncService", "Bulk sync failed", e)
            }
        }
    }

    private fun isStealthMode(): Boolean {
        return app.settingsManager.stealthModeEnabled
    }

    /**
     * Mirrors posted by an earlier process (app update, crash, low-memory kill) aren't in
     * [receiveProcessor] any more, so nothing would ever remove them. Sweep everything we posted
     * that carries the mirrored marker.
     */
    private fun cancelOrphanedMirrors() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            for (sbn in notificationManager.activeNotifications) {
                if (sbn.notification.extras?.getBoolean(MirrorRenderer.EXTRA_IS_MIRRORED, false) == true) {
                    if (sbn.notification.flags and de.marcely.notifsyncer.network.notification.NotificationProperty.UNCANCELABLE_SYSTEM_FLAGS != 0) {
                        // Older builds copied flags the system won't let us cancel; overwrite the
                        // record with a plain one first so the cancel below goes through.
                        val plain = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                            android.app.Notification.Builder(this, sbn.notification.channelId)
                        else
                            @Suppress("DEPRECATION") android.app.Notification.Builder(this)
                        notificationManager.notify(sbn.tag, sbn.id, plain.setSmallIcon(de.marcely.notifsyncer.R.drawable.ic_notification).build())
                    }
                    notificationManager.cancel(sbn.tag, sbn.id)
                }
            }
        } catch (e: Exception) {
            Log.w("SyncService", "Failed to sweep orphaned mirrored notifications", e)
        }
    }

    private fun clearMirroredNotifications(updateStatus: Boolean = true) {
        sendProcessor.reset()
        receiveProcessor.removeAll()
        // Also the overlay's kept cards, which removeAll() leaves in place on purpose.
        app.overlayManager.clearRemoteNotifications()
        cancelOrphanedMirrors()
        if (updateStatus) updateStatusNotification(app.connectionManager.connectionStatus.value)
        MemoryImageProvider.clear()
    }
}
