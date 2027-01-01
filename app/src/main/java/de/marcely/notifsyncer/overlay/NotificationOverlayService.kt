package de.marcely.notifsyncer.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.overlay.ui.AndroidAutoHeadsUp
import de.marcely.notifsyncer.overlay.ui.OverlayMicHost
import de.marcely.notifsyncer.overlay.ui.AndroidAutoOverlayView
import de.marcely.notifsyncer.overlay.ui.FloatingIconView
import de.marcely.notifsyncer.overlay.ui.LocalOverlayDisplayOptions
import de.marcely.notifsyncer.overlay.ui.OverlayDisplayOptions
import de.marcely.notifsyncer.utils.onEachSafely
import de.marcely.notifsyncer.utils.supervisedScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.launch
import kotlin.math.hypot

private const val TAG = "NotificationOverlayService"
private const val VOICE_CHANNEL_ID = "overlay_voice"
private const val VOICE_NOTIFICATION_ID = 4711

/** How long the floating icon must be held before it can be moved. */
private const val ICON_DRAG_HOLD_MS = 600L

/** A floating-icon tap ending this soon after an outside tap closed the panel was that tap. */
private const val OUTSIDE_TAP_GRACE_MS = 700L

class NotificationOverlayService : Service() {
    private val scope = supervisedScope(TAG, Dispatchers.Main)
    private lateinit var app: MessengerApp
    private lateinit var windowManager: WindowManager

    private var floatingComposeView: ComposeView? = null
    private var panelComposeView: ComposeView? = null
    private var headsUpComposeView: ComposeView? = null
    private var isHeadsUpAdded = false
    private var headsUpRemoveJob: kotlinx.coroutines.Job? = null

    private lateinit var floatingParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams

    private var isPanelExpanded by mutableStateOf(false)
    /** The floating icon is in move mode (after a long press). */
    private var isIconDragging by mutableStateOf(false)
    private var isPanelAdded = false

    /** The panel takes keyboard input (typed reply): outside taps go to the keyboard then. */
    private var isPanelFocused = false

    /**
     * When a tap outside closed the panel. A tap on the floating icon is "outside" too and closes
     * it first; the icon's own tap right after must not open it again.
     */
    private var panelClosedByOutsideTapAt = 0L

    private val lifecycleOwner = OverlayLifecycleOwner()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        app = application as MessengerApp
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        if (!Settings.canDrawOverlays(this) || !app.settingsManager.overlayEnabled) {
            stopSelf()
            return
        }

        lifecycleOwner.onCreate()
        lifecycleOwner.onStart()

        OverlayMicHost.host = object : OverlayMicHost.Host {
            override fun enterMicForeground(): Boolean = this@NotificationOverlayService.enterMicForeground()
            override fun exitMicForeground() = this@NotificationOverlayService.exitMicForeground()
        }

        setupViews()

        try {
            val intent = Intent(this, de.marcely.notifsyncer.sync.MessengerSyncService::class.java)
            startService(intent)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        app.overlayManager.checkConsistency()

        // Heads-up banner: its window exists only while a banner is (or was just) shown.
        app.overlayManager.headsUp.onEachSafely(TAG, "show the banner") { item ->
            if (item != null) showHeadsUpWindow() else scheduleHeadsUpWindowRemoval()
        }.launchIn(scope)

        app.settingsManager.overlayEnabledFlow.onEachSafely(TAG, "end the overlay") { enabled ->
            if (!enabled) {
                stopSelf()
            }
        }.launchIn(scope)

        app.settingsManager.settingsChanged.onEachSafely(TAG, "apply the settings") {
            updateViews()
        }.launchIn(scope)

        app.settingsManager.overlayIconSizeDpFlow.onEachSafely(TAG, "apply the settings") { updateViews() }.launchIn(scope)
        app.settingsManager.overlayPanelPositionFlow.onEachSafely(TAG, "apply the settings") { updateViews() }.launchIn(scope)
        app.settingsManager.overlayPanelSizePercentFlow.onEachSafely(TAG, "apply the settings") { updateViews() }.launchIn(scope)
        app.settingsManager.overlayPanelMarginDpFlow.onEachSafely(TAG, "apply the settings") { updateViews() }.launchIn(scope)
        // Moved in the settings: follow right away.
        app.settingsManager.overlayIconPositionFlow.onEachSafely(TAG, "apply the settings") { moveFloatingIcon() }.launchIn(scope)
    }

    override fun onDestroy() {
        OverlayMicHost.host = null
        exitMicForeground()
        // Experimental car media: nothing shows it anymore, so stop watching (here and remotely).
        if (app.isCarAppsManagerCreated) app.carAppsManager.setMediaWanted(wanted = false, includeLocal = false)
        removeViews()
        // After the cards are gone: they could still have something to transcribe, which would load
        // the model again.
        app.speechModelManager.releaseRecognizer()
        lifecycleOwner.onDestroy()
        scope.cancel()
        super.onDestroy()
    }

    private fun setupViews() {
        // Added first so it sits below the other overlay windows.
        setupInsetsTracker()
        setupKeyboardTracker()

        // Setup Floating Icon View
        val iconSizePx = floatingWindowSizePx()

        floatingParams = WindowManager.LayoutParams(
            iconSizePx,
            iconSizePx,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            // NO_LIMITS: Android would otherwise keep the whole window (including the transparent
            // padding around the icon) inside the screen, so the icon couldn't reach the edge.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applyStoredFloatingPosition(floatingParams)

        floatingComposeView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)

            setContent {
                val iconSize by app.settingsManager.overlayIconSizeDpFlow.collectAsStateWithLifecycle()
                val bgColorHex by app.settingsManager.overlayIconBgColorHexFlow.collectAsStateWithLifecycle()
                val opacity by app.settingsManager.overlayIconOpacityFlow.collectAsStateWithLifecycle()
                val form by app.settingsManager.overlayIconFormFlow.collectAsStateWithLifecycle()
                val hideBackground by app.settingsManager.overlayIconHideBackgroundFlow.collectAsStateWithLifecycle()
                val includeLocalDevice by app.settingsManager.overlayIncludeLocalDeviceFlow.collectAsStateWithLifecycle()
                val unseenCountState = app.overlayManager.unseenCount.collectAsStateWithLifecycle()
                val notificationsState = app.overlayManager.filteredNotifications.collectAsStateWithLifecycle()
                val hasNotifications by remember { derivedStateOf { notificationsState.value.isNotEmpty() } }
                // The peer set, not the status: it changes the moment a connection ends, while the
                // status can lag behind (or show a search) with no device connected.
                val isConnected by app.connectionManager.isAnyPeerConnected.collectAsStateWithLifecycle()
                val hasLocalNetwork by app.syncController.hasLocalNetwork.collectAsStateWithLifecycle()

                FloatingIconView(
                    iconSizeDp = iconSize,
                    unseenCount = unseenCountState.value,
                    hasNotifications = hasNotifications,
                    bgColorHex = bgColorHex,
                    opacity = opacity,
                    isConnected = isConnected,
                    hasLocalNetwork = hasLocalNetwork,
                    includeLocalDevice = includeLocalDevice,
                    form = form,
                    hideBackground = hideBackground,
                    isDragging = isIconDragging
                )
            }
        }

        setupDragTouchListener(floatingComposeView!!, floatingParams)

        if (!Settings.canDrawOverlays(this)) {
            Log.w("NotificationOverlayService", "Overlay permission not granted, stopping service.")
            stopSelf()
            return
        }

        try {
            windowManager.addView(floatingComposeView, floatingParams)
            updateFloatingVisibility()
        } catch (e: Exception) {
            Log.e("NotificationOverlayService", "Failed to add floating compose view to window manager", e)
            stopSelf()
            return
        }

        // Setup Panel View
        setupPanelParams()

        panelComposeView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)

            // The window watches outside touches (FLAG_WATCH_OUTSIDE_TOUCH): a tap anywhere else
            // closes the panel. They reach this listener because no child takes ACTION_OUTSIDE.
            setOnTouchListener { _, event ->
                if (event.actionMasked != MotionEvent.ACTION_OUTSIDE) return@setOnTouchListener false
                if (isPanelExpanded && !isPanelFocused && app.settingsManager.overlayCloseOnOutsideTap) {
                    panelClosedByOutsideTapAt = android.os.SystemClock.uptimeMillis()
                    togglePanel(false)
                }
                true
            }

            setContent {
                val notifications by app.overlayManager.filteredNotifications.collectAsStateWithLifecycle()
                val readMarks by app.overlayManager.readMarks.collectAsStateWithLifecycle()
                val replyRequest by app.overlayManager.replyRequest.collectAsStateWithLifecycle()
                val expandRequest by app.overlayManager.expandRequest.collectAsStateWithLifecycle()
                val navigationRequest by app.overlayManager.navigationRequest.collectAsStateWithLifecycle()
                val pendingDismissals by app.overlayManager.pendingDismissals.collectAsStateWithLifecycle()
                val notSeen by app.overlayManager.notSeenConversations.collectAsStateWithLifecycle()
                val maxConversationMessages by app.settingsManager.overlayMaxConversationMessagesFlow.collectAsStateWithLifecycle()
                val collapsedConversationMessages by app.settingsManager.overlayCollapsedConversationMessagesFlow.collectAsStateWithLifecycle()
                val tapToExpand by app.settingsManager.overlayTapToExpandFlow.collectAsStateWithLifecycle()
                val panelPosition by app.settingsManager.overlayPanelPositionFlow.collectAsStateWithLifecycle()
                val swipeToClose by app.settingsManager.overlaySwipeToCloseEnabledFlow.collectAsStateWithLifecycle()
                val includeLocalDevice by app.settingsManager.overlayIncludeLocalDeviceFlow.collectAsStateWithLifecycle()
                val simpleNotificationCenter by app.settingsManager.overlaySimpleNotificationCenterFlow.collectAsStateWithLifecycle()
                val headerReversed by app.settingsManager.overlayHeaderReversedFlow.collectAsStateWithLifecycle()
                val replaceTextWithVoice by app.settingsManager.overlayReplaceTextWithVoiceFlow.collectAsStateWithLifecycle()
                val chosenSpeechLanguages by app.settingsManager.overlaySpeechLanguagesFlow.collectAsStateWithLifecycle()
                // The language choice belongs to the voice assistant: with it off, use the device default.
                val speechLanguages = if (replaceTextWithVoice) chosenSpeechLanguages else emptyList()
                val ttsVolume by app.settingsManager.overlayTtsVolumeFlow.collectAsStateWithLifecycle()
                // The peer set, not the status: it changes the moment a connection ends, while the
                // status can lag behind (or show a search) with no device connected.
                val isConnected by app.connectionManager.isAnyPeerConnected.collectAsStateWithLifecycle()
                val hasLocalNetwork by app.syncController.hasLocalNetwork.collectAsStateWithLifecycle()

                val historyEnabled by app.settingsManager.locationHistoryEnabledFlow.collectAsStateWithLifecycle()
                val historyDays by app.settingsManager.locationHistoryDaysFlow.collectAsStateWithLifecycle()
                // Places that outlived their days are dropped whenever the panel opens.
                LaunchedEffect(historyEnabled, historyDays, isPanelExpanded) {
                    if (historyEnabled) app.locationHistory.prune(historyDays)
                }
                val locationHistory = if (historyEnabled) app.locationHistory.entries.collectAsStateWithLifecycle().value else null

                // Experimental car apps: the manager isn't even created while the feature is off.
                val carAppsEnabled by app.settingsManager.experimentalCarAppsEnabledFlow.collectAsStateWithLifecycle()
                val carApps = if (carAppsEnabled) {
                    val remoteApps by app.carAppsManager.remoteApps.collectAsStateWithLifecycle()
                    val localApps by app.carAppsManager.localApps.collectAsStateWithLifecycle()
                    remember(remoteApps, localApps, includeLocalDevice) {
                        if (includeLocalDevice) remoteApps + localApps else remoteApps
                    }
                } else emptyList()
                val carAppsPeerSupported = remember(carAppsEnabled, isConnected, isPanelExpanded) {
                    carAppsEnabled && app.connectionManager.peerSupports(de.marcely.notifsyncer.network.ConnectionManager.FEATURE_CAR_APPS)
                }
                val carMediaPeerSupported = remember(carAppsEnabled, isConnected, isPanelExpanded) {
                    carAppsEnabled && app.connectionManager.peerSupports(de.marcely.notifsyncer.network.ConnectionManager.FEATURE_CAR_MEDIA)
                }
                val carMediaStates = if (carAppsEnabled) {
                    app.carAppsManager.mediaStates.collectAsStateWithLifecycle().value
                } else emptyMap()
                val carMediaError = if (carAppsEnabled) {
                    app.carAppsManager.mediaError.collectAsStateWithLifecycle().value
                } else null
                val carBrowsePages = if (carAppsEnabled) {
                    app.carAppsManager.browsePages.collectAsStateWithLifecycle().value
                } else emptyMap()
                val carAppsSharingDisabled = if (carAppsEnabled) {
                    app.carAppsManager.remoteSharingDisabled.collectAsStateWithLifecycle().value
                } else false
                val carPreferLocal = if (carAppsEnabled) {
                    app.carAppsManager.preferLocal.collectAsStateWithLifecycle().value
                } else emptyMap()
                val carRecentConversations = if (carAppsEnabled) {
                    app.carAppsManager.recentConversations.collectAsStateWithLifecycle().value
                } else emptyList()
                val otherDeviceName = remember(carAppsEnabled, isConnected) {
                    app.connectionManager.currentPeerId?.let { app.securityManager.getDeviceName(it) } ?: getString(R.string.device_other)
                }
                // Media is only watched (here and on the other device) while the Apps view shows.
                // Re-applied on reconnects: the other device forgets the subscription.
                var carAppsShown by remember { mutableStateOf(false) }
                LaunchedEffect(carAppsEnabled, carAppsShown, isConnected, includeLocalDevice) {
                    if (carAppsEnabled || app.isCarAppsManagerCreated) {
                        app.carAppsManager.setMediaWanted(carAppsEnabled && carAppsShown, includeLocalDevice)
                    }
                }

                // Re-checked whenever the panel opens/closes, so granting access in Settings is
                // picked up without restarting the overlay.
                val isNotificationAccessGranted = remember(isPanelExpanded) {
                    androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(this@NotificationOverlayService).contains(packageName)
                }

                CompositionLocalProvider(LocalOverlayDisplayOptions provides rememberDisplayOptions()) {
                AndroidAutoOverlayView(
                    isVisible = isPanelExpanded,
                    panelPosition = panelPosition,
                    notifications = notifications,
                    readMarks = readMarks,
                    isUnread = { item, marks -> app.overlayManager.isUnread(item, marks, notSeen) },
                    maxConversationMessages = maxConversationMessages,
                    collapsedConversationMessages = collapsedConversationMessages,
                    tapToExpand = tapToExpand,
                    replyRequestKey = replyRequest,
                    onReplyRequestHandled = { app.overlayManager.consumeReplyRequest(it) },
                    expandRequestKey = expandRequest,
                    onExpandRequestHandled = { app.overlayManager.consumeExpandRequest(it) },
                    pendingDismissCount = pendingDismissals.distinctBy { it.getConversationKey() }.size,
                    onUndoDismiss = { app.overlayManager.undoDismiss() },
                    isConnected = isConnected,
                    hasLocalNetwork = hasLocalNetwork,
                    includeLocalDevice = includeLocalDevice,
                    swipeToCloseEnabled = swipeToClose,
                    simpleNotificationCenter = simpleNotificationCenter,
                    headerReversed = headerReversed,
                    replaceTextWithVoice = replaceTextWithVoice,
                    speechLanguages = speechLanguages,
                    ttsVolume = ttsVolume,
                    isNotificationAccessGranted = isNotificationAccessGranted,
                    onCloseClick = { togglePanel(false) },
                    onClearAllClick = { app.overlayManager.clearAllNotifications() },
                    onDismissItem = { app.overlayManager.dismissNotification(it) },
                    onOpenNotificationSettings = {
                        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        try {
                            startActivity(intent)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    },
                    onInputFocusChanged = { isFocused -> setPanelFocusMode(isFocused) },
                    carAppsEnabled = carAppsEnabled,
                    carApps = carApps,
                    carAppsPeerSupported = carAppsPeerSupported,
                    carAppsSharingDisabled = carAppsSharingDisabled,
                    onCarAppsOpened = { app.carAppsManager.refresh(includeLocal = includeLocalDevice) },
                    otherDeviceName = otherDeviceName,
                    carMediaAvailable = carMediaPeerSupported || (carAppsEnabled && includeLocalDevice),
                    mediaStates = carMediaStates,
                    mediaError = carMediaError,
                    onMediaCommand = { pkg, request ->
                        app.carAppsManager.sendMediaCommand(
                            pkg, request.type, request.query, request.mediaId,
                            request.customAction, request.positionMs, request.queueItemId
                        )
                    },
                    // Not remembered: whether the other device can be browsed changes with reconnects.
                    canBrowse = { pkg -> carAppsEnabled && app.carAppsManager.canBrowse(pkg) },
                    browsePages = carBrowsePages,
                    onBrowse = { pkg, parentId, query, force -> app.carAppsManager.requestBrowse(pkg, parentId, query, force) },
                    onLoadMoreBrowse = { pkg, parentId, query -> app.carAppsManager.loadMoreBrowse(pkg, parentId, query) },
                    preferLocal = carPreferLocal,
                    onPickDevice = { pkg, isLocal -> app.carAppsManager.setPreferredDevice(pkg, isLocal) },
                    recentConversations = carRecentConversations,
                    onDismissRecent = { app.carAppsManager.dismissRecent(it) },
                    onCarAppsShownChanged = { carAppsShown = it },
                    onNavigate = { url -> navigateTo(url) },
                    navigationRequestKey = navigationRequest,
                    onNavigationRequestHandled = { app.overlayManager.consumeNavigationRequest(it) },
                    locationHistory = locationHistory,
                    onClearLocationHistory = { app.locationHistory.clear() }
                )
                }
            }
        }

        headsUpComposeView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)

            setContent {
                val headsUp by app.overlayManager.headsUp.collectAsStateWithLifecycle()
                val replaceTextWithVoice by app.settingsManager.overlayReplaceTextWithVoiceFlow.collectAsStateWithLifecycle()
                val chosenSpeechLanguages by app.settingsManager.overlaySpeechLanguagesFlow.collectAsStateWithLifecycle()
                // The language choice belongs to the voice assistant: with it off, use the device default.
                val speechLanguages = if (replaceTextWithVoice) chosenSpeechLanguages else emptyList()
                val ttsVolume by app.settingsManager.overlayTtsVolumeFlow.collectAsStateWithLifecycle()
                val headsUpTapToExpand by app.settingsManager.overlayTapToExpandFlow.collectAsStateWithLifecycle()

                CompositionLocalProvider(LocalOverlayDisplayOptions provides rememberDisplayOptions()) {
                AndroidAutoHeadsUp(
                    item = headsUp,
                    replaceTextWithVoice = replaceTextWithVoice,
                    speechLanguages = speechLanguages,
                    ttsVolume = ttsVolume,
                    tapToExpand = headsUpTapToExpand,
                    onHide = { app.overlayManager.dismissHeadsUp() },
                    onSwipeAway = { app.overlayManager.dismissHeadsUpAsSeen() },
                    onOpen = { item ->
                        removeHeadsUpWindowNow()
                        // Show this conversation expanded in the notification center.
                        app.overlayManager.requestExpand(item)
                        app.overlayManager.dismissHeadsUp()
                        togglePanel(true)
                    },
                    onTypedReply = { item ->
                        // The banner can't take keyboard input: continue the reply in the panel.
                        // The banner goes away at once, so its exit animation doesn't overlap the
                        // panel sliding in.
                        removeHeadsUpWindowNow()
                        app.overlayManager.requestReply(item)
                        app.overlayManager.dismissHeadsUp()
                        togglePanel(true)
                    },
                    onBusyChanged = { app.overlayManager.isHeadsUpBusy = it },
                    onNavigate = { item, links ->
                        removeHeadsUpWindowNow()
                        app.overlayManager.dismissHeadsUp()
                        if (links.size == 1) {
                            navigateTo(links.first().url)
                        } else {
                            // The banner has no room to choose: the notification center does.
                            app.overlayManager.requestNavigation(item)
                            togglePanel(true)
                        }
                    }
                )
                }
            }
        }
    }

    /** Opens a place somebody sent, like a shared destination; the panel gets out of the map's way. */
    private fun navigateTo(url: String) {
        togglePanel(false)
        android.widget.Toast.makeText(this, R.string.destination_opening_now, android.widget.Toast.LENGTH_SHORT).show()
        app.destinationSharingManager.openDestination(url)
    }

    /** What the cards show besides the notification itself; follows the settings and pairings live. */
    @Composable
    private fun rememberDisplayOptions(): OverlayDisplayOptions {
        val hideDeviceName by app.settingsManager.overlayHideRemoteDeviceNameFlow.collectAsStateWithLifecycle()
        val showImages by app.settingsManager.overlayShowImagesFlow.collectAsStateWithLifecycle()
        val devicesVersion by app.securityManager.devicesVersion.collectAsStateWithLifecycle()
        // With a single paired device its name tells nothing.
        val pairedDevices = remember(devicesVersion) { app.securityManager.knownDevices().size }
        return remember(hideDeviceName, showImages, pairedDevices) {
            OverlayDisplayOptions(
                showRemoteDeviceName = !hideDeviceName && pairedDevices > 1,
                showImages = showImages
            )
        }
    }

    private var isMicForeground = false

    /**
     * Recording the microphone from the background needs a microphone foreground service. It runs
     * only while a voice reply is being dictated, with a silent "Listening" notification.
     */
    private fun enterMicForeground(): Boolean {
        if (isMicForeground) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.createNotificationChannel(
                android.app.NotificationChannel(VOICE_CHANNEL_ID, getString(R.string.mic_channel), android.app.NotificationManager.IMPORTANCE_LOW)
            )
            val notification = NotificationCompat.Builder(this, VOICE_CHANNEL_ID)
                .setSmallIcon(de.marcely.notifsyncer.R.drawable.ic_notification)
                .setContentTitle(getString(R.string.mic_listening))
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
            androidx.core.app.ServiceCompat.startForeground(
                this,
                VOICE_NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
            isMicForeground = true
            true
        } catch (e: Exception) {
            Log.w("NotificationOverlayService", "Microphone foreground service not allowed, using the recognizer's own microphone", e)
            false
        }
    }

    private fun exitMicForeground() {
        if (!isMicForeground) return
        isMicForeground = false
        try {
            androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {}
    }

    private fun buildHeadsUpParams(): WindowManager.LayoutParams {
        val density = resources.displayMetrics.density
        val screenWidth = usableScreenSize().first
        val marginPx = (app.settingsManager.overlayPanelMarginDp * density).toInt()
        val widthPx = (screenWidth - 2 * marginPx).coerceAtMost((480 * density).toInt())

        return WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = marginPx + (8 * density).toInt()
        }
    }

    private fun showHeadsUpWindow() {
        headsUpRemoveJob?.cancel()
        headsUpRemoveJob = null
        val view = headsUpComposeView ?: return
        if (isHeadsUpAdded || !Settings.canDrawOverlays(this)) return
        try {
            windowManager.addView(view, buildHeadsUpParams())
            isHeadsUpAdded = true
        } catch (e: Exception) {
            Log.e("NotificationOverlayService", "Failed to add heads-up view", e)
        }
    }

    private fun removeHeadsUpWindowNow() {
        headsUpRemoveJob?.cancel()
        headsUpRemoveJob = null
        if (!isHeadsUpAdded) return
        try {
            windowManager.removeViewImmediate(headsUpComposeView)
        } catch (_: Exception) {}
        isHeadsUpAdded = false
    }

    /** Removes the banner window once its exit animation has played. */
    private fun scheduleHeadsUpWindowRemoval() {
        if (!isHeadsUpAdded) return
        headsUpRemoveJob?.cancel()
        headsUpRemoveJob = scope.launch {
            delay(400)
            if (app.overlayManager.headsUp.value == null && isHeadsUpAdded) {
                try {
                    windowManager.removeView(headsUpComposeView)
                } catch (_: Exception) {}
                isHeadsUpAdded = false
            }
        }
    }

    /**
     * An invisible, untouchable full-screen window. It isn't fitted to the system bars, so its
     * insets tell which bars are visible right now: in a fullscreen app (bars hidden) they are 0
     * and the panel can use the whole height.
     */
    private var insetsTrackerView: View? = null
    /** Currently visible system bar / cutout insets as seen by [insetsTrackerView]. */
    private var visibleInsets: android.graphics.Rect? = null

    private fun setupInsetsTracker() {
        val view = View(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            // Fully transparent, so Android 12+ lets touches pass through to the app below.
            alpha = 0f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            title = "NotifOverlayInsetsTracker"
        }

        view.setOnApplyWindowInsetsListener { v, insets ->
            val rect = readVisibleInsets(insets)
            if (rect != visibleInsets) {
                visibleInsets = rect
                v.post { onScreenAreaChanged() }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) onKeyboardInsets(v, insets)
            insets
        }
        view.addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            // Rotation or a display size change.
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) v.post { onScreenAreaChanged() }
        }

        try {
            windowManager.addView(view, params)
            insetsTrackerView = view
        } catch (e: Exception) {
            Log.w("NotificationOverlayService", "Failed to add insets tracker, using the stable screen size", e)
        }
    }

    /** See [setupKeyboardTracker]; null on Android 12+, where [insetsTrackerView] is enough. */
    private var keyboardTrackerView: View? = null
    /** The on-screen keyboard is open (in any app); the floating icon is hidden meanwhile. */
    private var isKeyboardOpen = false

    /**
     * Before Android 12 an overlay window only gets the keyboard's insets if it is laid out like a
     * window that needs the keyboard (NOT_FOCUSABLE + ALT_FOCUSABLE_IM), so that needs a window of
     * its own: these flags would change the area [insetsTrackerView] measures.
     */
    private fun setupKeyboardTracker() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
        val view = View(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            alpha = 0f
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fitInsetsTypes = 0
            title = "NotifOverlayKeyboardTracker"
        }
        view.setOnApplyWindowInsetsListener { v, insets ->
            onKeyboardInsets(v, insets)
            insets
        }
        try {
            windowManager.addView(view, params)
            keyboardTrackerView = view
        } catch (e: Exception) {
            Log.w("NotificationOverlayService", "Failed to add keyboard tracker", e)
        }
    }

    private fun onKeyboardInsets(view: View, insets: android.view.WindowInsets) {
        val open = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.isVisible(android.view.WindowInsets.Type.ime())
        } else {
            // The keyboard is what the bottom inset has on top of the (stable) navigation bar.
            @Suppress("DEPRECATION")
            insets.systemWindowInsetBottom - insets.stableInsetBottom > 80 * resources.displayMetrics.density
        }
        if (open == isKeyboardOpen) return
        isKeyboardOpen = open
        view.post { updateFloatingVisibility() }
    }

    /** A hidden window root takes no touches either, so the keyboard below stays usable. */
    private fun updateFloatingVisibility() {
        floatingComposeView?.visibility = if (isKeyboardOpen) View.GONE else View.VISIBLE
    }

    private fun readVisibleInsets(insets: android.view.WindowInsets): android.graphics.Rect {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val i = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            return android.graphics.Rect(i.left, i.top, i.right, i.bottom)
        }
        @Suppress("DEPRECATION")
        val rect = android.graphics.Rect(
            insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
            insets.systemWindowInsetRight, insets.systemWindowInsetBottom
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            insets.displayCutout?.let { cutout ->
                rect.left = maxOf(rect.left, cutout.safeInsetLeft)
                rect.top = maxOf(rect.top, cutout.safeInsetTop)
                rect.right = maxOf(rect.right, cutout.safeInsetRight)
                rect.bottom = maxOf(rect.bottom, cutout.safeInsetBottom)
            }
        }
        return rect
    }

    /** System bars appeared/disappeared or the screen rotated: fit the open panel to the new area. */
    private fun onScreenAreaChanged() {
        // After a rotation the icon must still be on screen.
        floatingComposeView?.let { icon ->
            if (::floatingParams.isInitialized) {
                val oldX = floatingParams.x
                val oldY = floatingParams.y
                clampFloatingPosition(floatingParams)
                if (floatingParams.x != oldX || floatingParams.y != oldY) {
                    try { windowManager.updateViewLayout(icon, floatingParams) } catch (_: Exception) {}
                }
            }
        }
        if (!isPanelAdded || panelComposeView == null) return
        val oldWidth = panelParams.width
        val oldHeight = panelParams.height
        setupPanelParams()
        if (panelParams.width == oldWidth && panelParams.height == oldHeight) return
        try {
            windowManager.updateViewLayout(panelComposeView, panelParams)
        } catch (e: Exception) {
            Log.w("NotificationOverlayService", "Failed to resize panel", e)
        }
    }

    /**
     * Width and height an overlay window can actually use. The window is laid out inside the
     * visible system bars (status bar, navigation bar, cutout), so the raw display size would push
     * the panel's bottom off screen, while bars hidden by a fullscreen app leave room to use.
     */
    private fun usableScreenSize(): Pair<Int, Int> {
        val tracker = insetsTrackerView
        val insets = visibleInsets
        if (tracker != null && insets != null && tracker.width > 0 && tracker.height > 0) {
            return Pair(
                tracker.width - insets.left - insets.right,
                tracker.height - insets.top - insets.bottom
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()
            )
            return Pair(
                metrics.bounds.width() - insets.left - insets.right,
                metrics.bounds.height() - insets.top - insets.bottom
            )
        }
        // Before Android 11, heightPixels already excludes the navigation bar but not the status bar.
        @Suppress("DiscouragedApi", "InternalInsetResource")
        val statusBarId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusBar = if (statusBarId > 0) resources.getDimensionPixelSize(statusBarId) else 0
        return Pair(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels - statusBar)
    }

    private fun setupPanelParams() {
        val density = resources.displayMetrics.density
        val (screenWidth, screenHeight) = usableScreenSize()

        val percent = app.settingsManager.overlayPanelSizePercent / 100f
        val heightPercent = app.settingsManager.overlayPanelHeightPercent.coerceIn(30, 100) / 100f
        val marginDp = app.settingsManager.overlayPanelMarginDp
        val marginPx = (marginDp * density).toInt()

        val maxWidthPx = screenWidth - (2 * marginPx)
        val maxHeightPx = screenHeight - (2 * marginPx)

        // Android Auto style rail at the left or right edge. Width is a share of the screen, capped
        // so cards keep a readable width; height is a share of the usable screen height.
        val maxRailWidthPx = (520 * density).toInt()
        val widthPx = (screenWidth * percent).toInt()
            .coerceAtMost(maxRailWidthPx)
            .coerceIn(200, maxWidthPx.coerceAtLeast(200))
        val heightPx = (maxHeightPx * heightPercent).toInt().coerceIn(250, maxHeightPx.coerceAtLeast(250))

        // With less than full height, the top/bottom part of the position applies again.
        val position = app.settingsManager.overlayPanelPosition
        val gravityFlags = when (position) {
            OverlayPanelPosition.BOTTOM_RIGHT -> Gravity.BOTTOM or Gravity.RIGHT
            OverlayPanelPosition.BOTTOM_LEFT -> Gravity.BOTTOM or Gravity.LEFT
            OverlayPanelPosition.TOP_RIGHT -> Gravity.TOP or Gravity.RIGHT
            OverlayPanelPosition.TOP_LEFT -> Gravity.TOP or Gravity.LEFT
        }

        // Keep the focus mode of an ongoing typed reply when the panel is only resized.
        val flags = if (::panelParams.isInitialized && isPanelAdded) {
            panelParams.flags
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }

        panelParams = WindowManager.LayoutParams(
            widthPx,
            heightPx,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = gravityFlags
            x = marginPx
            y = marginPx
        }
    }

    private fun togglePanel(expand: Boolean = !isPanelExpanded) {
        if (expand) {
            try {
                val intent = Intent(this, de.marcely.notifsyncer.sync.MessengerSyncService::class.java)
                startService(intent)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    android.service.notification.NotificationListenerService.requestRebind(
                        android.content.ComponentName(this, de.marcely.notifsyncer.sync.MessengerSyncService::class.java)
                    )
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            app.overlayManager.checkConsistency()
            setupPanelParams()

            if (!Settings.canDrawOverlays(this)) {
                Log.w("NotificationOverlayService", "Overlay permission lost, cannot toggle panel.")
                return
            }

            if (!isPanelAdded && panelComposeView != null) {
                try {
                    isPanelExpanded = false
                    windowManager.addView(panelComposeView, panelParams)
                    isPanelAdded = true
                    // Only once it is there: while it counts as open, nothing pops up.
                    app.overlayManager.setOverlayOpen(true)

                    android.os.Handler(mainLooper).post {
                        isPanelExpanded = true
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to show the notification center", e)
                }
            } else if (isPanelAdded && panelComposeView != null) {
                try {
                    windowManager.updateViewLayout(panelComposeView, panelParams)
                    isPanelExpanded = true
                    app.overlayManager.setOverlayOpen(true)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to show the notification center", e)
                }
            }
        } else {
            // A closed panel must never keep the focusable flag from an unfinished reply, or it
            // would keep taking the back key and keyboard from the app underneath.
            setPanelFocusMode(false)
            isPanelExpanded = false
            app.overlayManager.setOverlayOpen(false)
            scope.launch {
                delay(300)
                if (!isPanelExpanded && isPanelAdded && panelComposeView != null) {
                    try {
                        windowManager.removeView(panelComposeView)
                        isPanelAdded = false
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
        }
    }

    private fun setPanelFocusMode(isFocused: Boolean) {
        isPanelFocused = isFocused && isPanelAdded
        if (!isPanelAdded || panelComposeView == null) return

        if (isFocused) {
            panelParams.flags = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        } else {
            panelParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }
        try {
            windowManager.updateViewLayout(panelComposeView, panelParams)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun updateViews() {
        val iconSizePx = floatingWindowSizePx()
        floatingParams.width = iconSizePx
        floatingParams.height = iconSizePx
        clampFloatingPosition(floatingParams)
        try {
            windowManager.updateViewLayout(floatingComposeView, floatingParams)
        } catch (_: Exception) {}

        setupPanelParams()
        if (isPanelAdded && panelComposeView != null) {
            try {
                windowManager.updateViewLayout(panelComposeView, panelParams)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /** Exactly the size of [FloatingIconView]. */
    private fun floatingWindowSizePx(): Int =
        BubblePosition.windowSizePx(app.settingsManager.overlayIconSizeDp, resources.displayMetrics.density)

    private fun floatingEdgeOverhangPx(): Int = BubblePosition.overhangPx(resources.displayMetrics.density)

    private fun applyStoredFloatingPosition(params: WindowManager.LayoutParams) {
        val (width, height) = displaySize()
        val overhang = floatingEdgeOverhangPx()
        val x = app.settingsManager.overlayIconX
        val y = app.settingsManager.overlayIconY
        params.x = if (x != BubblePosition.UNSET) x else BubblePosition.defaultX(width, params.width, overhang)
        params.y = if (y != BubblePosition.UNSET) y else BubblePosition.defaultY(height, params.height, overhang)
        clampFloatingPosition(params)
    }

    private fun moveFloatingIcon() {
        // The finger wins while the icon is being dragged.
        if (isIconDragging || !::floatingParams.isInitialized) return
        applyStoredFloatingPosition(floatingParams)
        try {
            windowManager.updateViewLayout(floatingComposeView, floatingParams)
        } catch (_: Exception) {}
    }

    /** Full display size (the floating window ignores the system bars). */
    private fun displaySize(): Pair<Int, Int> {
        insetsTrackerView?.takeIf { it.width > 0 && it.height > 0 }?.let { return Pair(it.width, it.height) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            return Pair(bounds.width(), bounds.height())
        }
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return Pair(metrics.widthPixels, metrics.heightPixels)
    }

    private fun clampFloatingPosition(params: WindowManager.LayoutParams) {
        val (width, height) = displaySize()
        val overhang = floatingEdgeOverhangPx()
        params.x = BubblePosition.axis(width, params.width, overhang).clamp(params.x)
        params.y = BubblePosition.axis(height, params.height, overhang).clamp(params.y)
    }

    /**
     * Tap toggles the panel. Moving the icon needs a long press first (with a short vibration),
     * so it can't be dragged away by accident; moving without holding does nothing.
     */
    private fun setupDragTouchListener(view: View, params: WindowManager.LayoutParams) {
        var initialTouchX = 0f
        var initialTouchY = 0f
        var initialX = 0
        var initialY = 0
        var lastRawX = 0f
        var lastRawY = 0f
        var dragMode = false
        var movedBeforeHold = false
        val touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        val handler = android.os.Handler(mainLooper)

        val enterDragMode = Runnable {
            dragMode = true
            // Continue from where the finger is now, so the icon doesn't jump.
            initialTouchX = lastRawX
            initialTouchY = lastRawY
            initialX = params.x
            initialY = params.y
            @Suppress("DEPRECATION")
            view.performHapticFeedback(
                android.view.HapticFeedbackConstants.LONG_PRESS,
                android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
            )
            isIconDragging = true
        }

        fun endGesture() {
            handler.removeCallbacks(enterDragMode)
            dragMode = false
            isIconDragging = false
        }

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    initialX = params.x
                    initialY = params.y
                    dragMode = false
                    movedBeforeHold = false
                    handler.postDelayed(enterDragMode, ICON_DRAG_HOLD_MS)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    if (dragMode) {
                        params.x = initialX + (event.rawX - initialTouchX).toInt()
                        params.y = initialY + (event.rawY - initialTouchY).toInt()
                        clampFloatingPosition(params)
                        try {
                            windowManager.updateViewLayout(view, params)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    } else if (!movedBeforeHold && hypot(event.rawX - initialTouchX, event.rawY - initialTouchY) > touchSlop) {
                        // Moved before the hold completed: neither a tap nor a drag.
                        movedBeforeHold = true
                        handler.removeCallbacks(enterDragMode)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val wasDragging = dragMode
                    endGesture()
                    if (wasDragging) {
                        // Save new position permanently
                        app.settingsManager.setOverlayIconPosition(params.x, params.y)
                    } else if (!movedBeforeHold) {
                        // This tap's touch-down already closed the open panel (it's outside the
                        // panel): that was the "close", don't reopen it.
                        val justClosedByThisTap = android.os.SystemClock.uptimeMillis() - panelClosedByOutsideTapAt < OUTSIDE_TAP_GRACE_MS
                        if (!justClosedByThisTap) togglePanel()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    if (dragMode) {
                        app.settingsManager.setOverlayIconPosition(params.x, params.y)
                    }
                    endGesture()
                    true
                }

                else -> false
            }
        }
    }

    private fun removeViews() {
        insetsTrackerView?.let { view ->
            try {
                windowManager.removeView(view)
            } catch (_: Exception) {}
        }
        insetsTrackerView = null
        keyboardTrackerView?.let { view ->
            try {
                windowManager.removeView(view)
            } catch (_: Exception) {}
        }
        keyboardTrackerView = null
        if (floatingComposeView != null) {
            try {
                windowManager.removeView(floatingComposeView)
            } catch (_: Exception) {}
            floatingComposeView = null
        }
        if (isPanelAdded && panelComposeView != null) {
            try {
                windowManager.removeView(panelComposeView)
            } catch (_: Exception) {}
            panelComposeView = null
            isPanelAdded = false
        }
        if (isHeadsUpAdded && headsUpComposeView != null) {
            try {
                windowManager.removeView(headsUpComposeView)
            } catch (_: Exception) {}
            isHeadsUpAdded = false
        }
        headsUpComposeView = null
    }

    private class OverlayLifecycleOwner : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
        private val lifecycleRegistry = LifecycleRegistry(this)
        private val store = ViewModelStore()
        private val savedStateRegistryController = SavedStateRegistryController.create(this)

        override val lifecycle: Lifecycle get() = lifecycleRegistry
        override val viewModelStore: ViewModelStore get() = store
        override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry

        fun onCreate() {
            savedStateRegistryController.performRestore(null)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }

        fun onStart() {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun onDestroy() {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            store.clear()
        }
    }
}
