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
import de.marcely.notifsyncer.network.ConnectionStatus
import de.marcely.notifsyncer.overlay.ui.AndroidAutoHeadsUp
import de.marcely.notifsyncer.overlay.ui.AndroidAutoOverlayView
import de.marcely.notifsyncer.overlay.ui.FloatingIconView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlin.math.hypot

class NotificationOverlayService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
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
    private var isPanelAdded = false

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

        setupViews()

        try {
            val intent = Intent(this, de.marcely.notifsyncer.sync.MessengerSyncService::class.java)
            startService(intent)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        app.overlayManager.checkConsistency()

        // Heads-up banner: its window exists only while a banner is (or was just) shown.
        app.overlayManager.headsUp.onEach { item ->
            if (item != null) showHeadsUpWindow() else scheduleHeadsUpWindowRemoval()
        }.launchIn(scope)

        app.settingsManager.overlayEnabledFlow.onEach { enabled ->
            if (!enabled) {
                stopSelf()
            }
        }.launchIn(scope)

        app.settingsManager.settingsChanged.onEach {
            updateViews()
        }.launchIn(scope)

        app.settingsManager.overlayIconSizeDpFlow.onEach { updateViews() }.launchIn(scope)
        app.settingsManager.overlayPanelPositionFlow.onEach { updateViews() }.launchIn(scope)
        app.settingsManager.overlayPanelSizePercentFlow.onEach { updateViews() }.launchIn(scope)
        app.settingsManager.overlayPanelMarginDpFlow.onEach { updateViews() }.launchIn(scope)
    }

    override fun onDestroy() {
        removeViews()
        lifecycleOwner.onDestroy()
        scope.cancel()
        super.onDestroy()
    }

    private fun setupViews() {
        // Setup Floating Icon View
        val iconSizeDp = app.settingsManager.overlayIconSizeDp
        val iconSizePx = (iconSizeDp * resources.displayMetrics.density).toInt() + 32

        val initialX = if (app.settingsManager.overlayIconX != -1) {
            app.settingsManager.overlayIconX
        } else {
            resources.displayMetrics.widthPixels - iconSizePx - 32
        }

        val initialY = if (app.settingsManager.overlayIconY != -1) {
            app.settingsManager.overlayIconY
        } else {
            resources.displayMetrics.heightPixels / 2 - iconSizePx / 2
        }

        floatingParams = WindowManager.LayoutParams(
            iconSizePx,
            iconSizePx,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = initialX
            y = initialY
        }

        floatingComposeView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)

            setContent {
                val iconSize by app.settingsManager.overlayIconSizeDpFlow.collectAsStateWithLifecycle()
                val bgColorHex by app.settingsManager.overlayIconBgColorHexFlow.collectAsStateWithLifecycle()
                val opacity by app.settingsManager.overlayIconOpacityFlow.collectAsStateWithLifecycle()
                val form by app.settingsManager.overlayIconFormFlow.collectAsStateWithLifecycle()
                val includeLocalDevice by app.settingsManager.overlayIncludeLocalDeviceFlow.collectAsStateWithLifecycle()
                val unseenCountState = app.overlayManager.unseenCount.collectAsStateWithLifecycle()
                val connectionStatus by app.connectionManager.connectionStatus.collectAsStateWithLifecycle()
                val isConnected = connectionStatus is ConnectionStatus.Connected

                FloatingIconView(
                    iconSizeDp = iconSize,
                    unseenCount = unseenCountState.value,
                    bgColorHex = bgColorHex,
                    opacity = opacity,
                    isConnected = isConnected,
                    includeLocalDevice = includeLocalDevice,
                    form = form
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

            setContent {
                val notifications by app.overlayManager.filteredNotifications.collectAsStateWithLifecycle()
                val readMarks by app.overlayManager.readMarks.collectAsStateWithLifecycle()
                val replyRequest by app.overlayManager.replyRequest.collectAsStateWithLifecycle()
                val pendingDismissals by app.overlayManager.pendingDismissals.collectAsStateWithLifecycle()
                val panelPosition by app.settingsManager.overlayPanelPositionFlow.collectAsStateWithLifecycle()
                val swipeToClose by app.settingsManager.overlaySwipeToCloseEnabledFlow.collectAsStateWithLifecycle()
                val includeLocalDevice by app.settingsManager.overlayIncludeLocalDeviceFlow.collectAsStateWithLifecycle()
                val simpleNotificationCenter by app.settingsManager.overlaySimpleNotificationCenterFlow.collectAsStateWithLifecycle()
                val headerReversed by app.settingsManager.overlayHeaderReversedFlow.collectAsStateWithLifecycle()
                val replaceTextWithVoice by app.settingsManager.overlayReplaceTextWithVoiceFlow.collectAsStateWithLifecycle()
                val speechLanguages by app.settingsManager.overlaySpeechLanguagesFlow.collectAsStateWithLifecycle()
                val ttsVolume by app.settingsManager.overlayTtsVolumeFlow.collectAsStateWithLifecycle()
                val connectionStatus by app.connectionManager.connectionStatus.collectAsStateWithLifecycle()
                val isConnected = connectionStatus is ConnectionStatus.Connected

                // Re-checked whenever the panel opens/closes, so granting access in Settings is
                // picked up without restarting the overlay.
                val isNotificationAccessGranted = remember(isPanelExpanded) {
                    androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(this@NotificationOverlayService).contains(packageName)
                }

                AndroidAutoOverlayView(
                    isVisible = isPanelExpanded,
                    panelPosition = panelPosition,
                    notifications = notifications,
                    readMarks = readMarks,
                    isUnread = { item, marks -> app.overlayManager.isUnread(item, marks) },
                    replyRequestKey = replyRequest,
                    onReplyRequestHandled = { app.overlayManager.consumeReplyRequest(it) },
                    pendingDismissCount = pendingDismissals.size,
                    onUndoDismiss = { app.overlayManager.undoDismiss() },
                    isConnected = isConnected,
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
                    onInputFocusChanged = { isFocused -> setPanelFocusMode(isFocused) }
                )
            }
        }

        headsUpComposeView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)

            setContent {
                val headsUp by app.overlayManager.headsUp.collectAsStateWithLifecycle()
                val replaceTextWithVoice by app.settingsManager.overlayReplaceTextWithVoiceFlow.collectAsStateWithLifecycle()
                val speechLanguages by app.settingsManager.overlaySpeechLanguagesFlow.collectAsStateWithLifecycle()
                val ttsVolume by app.settingsManager.overlayTtsVolumeFlow.collectAsStateWithLifecycle()

                AndroidAutoHeadsUp(
                    item = headsUp,
                    replaceTextWithVoice = replaceTextWithVoice,
                    speechLanguages = speechLanguages,
                    ttsVolume = ttsVolume,
                    onHide = { app.overlayManager.dismissHeadsUp() },
                    onOpen = {
                        app.overlayManager.dismissHeadsUp()
                        togglePanel(true)
                    },
                    onTypedReply = { item ->
                        // The banner can't take keyboard input: continue the reply in the panel.
                        app.overlayManager.requestReply(item)
                        app.overlayManager.dismissHeadsUp()
                        togglePanel(true)
                    },
                    onBusyChanged = { app.overlayManager.isHeadsUpBusy = it }
                )
            }
        }
    }

    private fun buildHeadsUpParams(): WindowManager.LayoutParams {
        val density = resources.displayMetrics.density
        val screenWidth = resources.displayMetrics.widthPixels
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

    private fun setupPanelParams() {
        val density = resources.displayMetrics.density
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels

        val percent = app.settingsManager.overlayPanelSizePercent / 100f
        val marginDp = app.settingsManager.overlayPanelMarginDp
        val marginPx = (marginDp * density).toInt()

        val maxWidthPx = screenWidth - (2 * marginPx)
        val maxHeightPx = screenHeight - (2 * marginPx)

        // Android Auto style rail: full screen height at the left or right edge. The size setting
        // sets the width (as a share of the screen), capped so cards keep a readable width.
        val maxRailWidthPx = (520 * density).toInt()
        val widthPx = (screenWidth * percent).toInt()
            .coerceAtMost(maxRailWidthPx)
            .coerceIn(200, maxWidthPx.coerceAtLeast(200))
        val heightPx = maxHeightPx.coerceAtLeast(250)

        val position = app.settingsManager.overlayPanelPosition
        val gravityFlags = when (position) {
            OverlayPanelPosition.BOTTOM_RIGHT, OverlayPanelPosition.TOP_RIGHT -> Gravity.TOP or Gravity.RIGHT
            OverlayPanelPosition.BOTTOM_LEFT, OverlayPanelPosition.TOP_LEFT -> Gravity.TOP or Gravity.LEFT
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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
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
            app.overlayManager.setOverlayOpen(true)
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

                    android.os.Handler(mainLooper).post {
                        isPanelExpanded = true
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            } else if (isPanelAdded && panelComposeView != null) {
                try {
                    windowManager.updateViewLayout(panelComposeView, panelParams)
                    isPanelExpanded = true
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        } else {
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
        val iconSizeDp = app.settingsManager.overlayIconSizeDp
        val iconSizePx = (iconSizeDp * resources.displayMetrics.density).toInt() + 32
        floatingParams.width = iconSizePx
        floatingParams.height = iconSizePx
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

    private fun setupDragTouchListener(view: View, params: WindowManager.LayoutParams) {
        var initialTouchX = 0f
        var initialTouchY = 0f
        var initialX = 0
        var initialY = 0
        val touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    initialX = params.x
                    initialY = params.y
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    params.x = initialX + dx
                    params.y = initialY + dy
                    try {
                        windowManager.updateViewLayout(view, params)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val dist = hypot(event.rawX - initialTouchX, event.rawY - initialTouchY)
                    if (dist < touchSlop) {
                        // Treat as Tap / Click -> Toggle Panel!
                        togglePanel()
                    } else {
                        // Save new position permanently
                        app.settingsManager.overlayIconX = params.x
                        app.settingsManager.overlayIconY = params.y
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun removeViews() {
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
