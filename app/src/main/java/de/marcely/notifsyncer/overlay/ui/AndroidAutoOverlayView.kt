package de.marcely.notifsyncer.overlay.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.rememberUpdatedState
import de.marcely.notifsyncer.carapps.CarAppEntry
import de.marcely.notifsyncer.carapps.MediaBrowsePage
import de.marcely.notifsyncer.carapps.MediaCommandType
import de.marcely.notifsyncer.carapps.MediaError
import de.marcely.notifsyncer.carapps.MediaUiState
import de.marcely.notifsyncer.carapps.buildLauncherApps
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import de.marcely.notifsyncer.overlay.OverlayPanelPosition
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The notification center: a full-height rail at the screen edge (sized by the service), like
 * Android Auto's notification center.
 */
@Composable
fun AndroidAutoOverlayView(
    isVisible: Boolean,
    panelPosition: OverlayPanelPosition = OverlayPanelPosition.BOTTOM_RIGHT,
    notifications: List<OverlayNotificationItem>,
    readMarks: Map<String, Long> = emptyMap(),
    isUnread: (OverlayNotificationItem, Map<String, Long>) -> Boolean = { _, _ -> true },
    replyRequestKey: String? = null,
    onReplyRequestHandled: (String) -> Unit = {},
    expandRequestKey: String? = null,
    onExpandRequestHandled: (String) -> Unit = {},
    pendingDismissCount: Int = 0,
    maxConversationMessages: Int = 4,
    collapsedConversationMessages: Int = 1,
    tapToExpand: Boolean = false,
    onUndoDismiss: () -> Unit = {},
    isConnected: Boolean = true,
    hasLocalNetwork: Boolean = true,
    includeLocalDevice: Boolean = false,
    swipeToCloseEnabled: Boolean = true,
    simpleNotificationCenter: Boolean = false,
    headerReversed: Boolean = false,
    replaceTextWithVoice: Boolean = false,
    speechLanguages: List<String> = emptyList(),
    ttsVolume: Float = 1.5f,
    isNotificationAccessGranted: Boolean = true,
    onCloseClick: () -> Unit,
    onClearAllClick: () -> Unit,
    onDismissItem: (OverlayNotificationItem) -> Unit,
    onOpenNotificationSettings: () -> Unit = {},
    onInputFocusChanged: (Boolean) -> Unit = {},
    /** Experimental car apps. While false, nothing below changes the notification center. */
    carAppsEnabled: Boolean = false,
    carApps: List<CarAppEntry> = emptyList(),
    /** The other device can send its app list (it runs a version that knows the feature). */
    carAppsPeerSupported: Boolean = false,
    onCarAppsOpened: () -> Unit = {},
    /** Experimental car media: media apps are shown at all (a device that can report them is there). */
    carMediaAvailable: Boolean = false,
    mediaStates: Map<String, MediaUiState> = emptyMap(),
    mediaError: MediaError? = null,
    onMediaCommand: (packageName: String, MediaCommandType, query: String?, mediaId: String?) -> Unit = { _, _, _, _ -> },
    /** Experimental car media browsing: whether an app's library can be browsed from here. */
    canBrowse: (packageName: String) -> Boolean = { false },
    browsePages: Map<String, MediaBrowsePage> = emptyMap(),
    onBrowse: (packageName: String, parentId: String?, query: String?, force: Boolean) -> Unit = { _, _, _, _ -> },
    /** The Apps view (or an app's page) is shown or hidden: media is only watched while it is. */
    onCarAppsShownChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    // One TTS engine for all cards: created on the first speech, released with the overlay.
    val context = LocalContext.current
    val overlayTts = remember(context) { OverlayTts(context) }
    DisposableEffect(overlayTts) {
        onDispose { overlayTts.shutdown() }
    }

    val fromLeft = panelPosition == OverlayPanelPosition.BOTTOM_LEFT || panelPosition == OverlayPanelPosition.TOP_LEFT

    val listState = rememberLazyListState()

    // Experimental car apps: which page the panel shows. Always the notification list while the
    // feature is off, after the panel closes, and when the heads-up asks for a conversation.
    var page by remember { mutableStateOf<OverlayPanelPage>(OverlayPanelPage.Notifications) }
    LaunchedEffect(isVisible, carAppsEnabled) {
        if (!isVisible || !carAppsEnabled) page = OverlayPanelPage.Notifications
    }
    val shownPage = if (carAppsEnabled) page else OverlayPanelPage.Notifications
    val carAppsShown = isVisible && shownPage != OverlayPanelPage.Notifications
    val currentOnCarAppsShownChanged by rememberUpdatedState(onCarAppsShownChanged)
    LaunchedEffect(carAppsShown) { currentOnCarAppsShownChanged(carAppsShown) }
    DisposableEffect(Unit) {
        onDispose { currentOnCarAppsShownChanged(false) }
    }
    LaunchedEffect(expandRequestKey, replyRequestKey) {
        if (expandRequestKey != null || replyRequestKey != null) page = OverlayPanelPage.Notifications
    }
    val appListState = rememberLazyListState()
    // A reply requested from the heads-up starts only once the panel finished sliding in and the
    // conversation is scrolled into view; starting it mid-animation made the panel jump.
    var readyReplyKey by remember { mutableStateOf<String?>(null) }

    // Opened from the heads-up: scroll to that conversation; its card expands itself.
    LaunchedEffect(expandRequestKey, isVisible) {
        val key = expandRequestKey ?: return@LaunchedEffect
        if (!isVisible) return@LaunchedEffect
        val index = notifications.indexOfFirst { it.getConversationKey() == key }
        if (index >= 0) listState.scrollToItem(index)
    }
    LaunchedEffect(replyRequestKey, isVisible) {
        readyReplyKey = null
        val key = replyRequestKey ?: return@LaunchedEffect
        if (!isVisible) return@LaunchedEffect
        delay(350)
        val index = notifications.indexOfFirst { it.getConversationKey() == key }
        if (index >= 0) listState.animateScrollToItem(index)
        readyReplyKey = key
    }

    val animOffsetX = remember { Animatable(0f) }
    val animOffsetY = remember { Animatable(0f) }
    var dragAccumX by remember { mutableStateOf(0f) }
    var dragAccumY by remember { mutableStateOf(0f) }
    val coroutineScope = rememberCoroutineScope()
    var isDismissing by remember { mutableStateOf(false) }

    LaunchedEffect(isVisible) {
        if (isVisible) {
            animOffsetX.snapTo(0f)
            animOffsetY.snapTo(0f)
            dragAccumX = 0f
            dragAccumY = 0f
            isDismissing = false
        }
    }

    val density = LocalDensity.current
    val swipeThreshold = remember(density) { with(density) { 70.dp.toPx() } }

    val curX = animOffsetX.value
    val curY = animOffsetY.value
    val dragDist = hypot(curX, curY)
    val dragAlpha = (1f - (dragDist / 1200f)).coerceIn(0.1f, 1.0f)

    AutoTheme {
        val colors = AutoColors
        AnimatedVisibility(
            visible = isVisible,
            // The rail slides in from its screen edge.
            enter = slideInHorizontally(spring(dampingRatio = 0.9f, stiffness = 900f)) { width -> if (fromLeft) -width else width } +
                    fadeIn(animationSpec = tween(80)),
            exit = slideOutHorizontally(spring(dampingRatio = 1f, stiffness = 1000f)) { width -> if (fromLeft) -width else width } +
                    fadeOut(animationSpec = tween(80)),
            modifier = modifier
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(curX.roundToInt(), curY.roundToInt()) }
                    .alpha(dragAlpha)
                    .fillMaxSize()
                    .shadow(elevation = 20.dp, shape = RoundedCornerShape(28.dp))
                    .clip(RoundedCornerShape(28.dp))
                    .background(colors.PanelBg)
                    .border(width = 1.dp, color = colors.PanelBorder, shape = RoundedCornerShape(28.dp))
                    .let {
                        if (swipeToCloseEnabled && !isDismissing) {
                            it.pointerInput(panelPosition) {
                                detectDragGestures(
                                    onDragEnd = {
                                        val dist = hypot(dragAccumX, dragAccumY)
                                        val shouldClose = dist > swipeThreshold || abs(dragAccumX) > swipeThreshold || abs(dragAccumY) > swipeThreshold

                                        if (shouldClose) {
                                            isDismissing = true
                                            coroutineScope.launch {
                                                val dirX = if (dist > 0f) dragAccumX / dist else 1f
                                                val dirY = if (dist > 0f) dragAccumY / dist else 0f
                                                launch {
                                                    animOffsetX.animateTo(dirX * 1200f, tween(durationMillis = 130, easing = FastOutLinearInEasing))
                                                }
                                                launch {
                                                    animOffsetY.animateTo(dirY * 1200f, tween(durationMillis = 130, easing = FastOutLinearInEasing))
                                                }
                                                delay(130)
                                                onCloseClick()
                                            }
                                        }
                                        dragAccumX = 0f
                                        dragAccumY = 0f
                                    },
                                    onDragCancel = {
                                        dragAccumX = 0f
                                        dragAccumY = 0f
                                    },
                                    onDrag = { _, dragAmount ->
                                        if (!isDismissing) {
                                            dragAccumX += dragAmount.x
                                            dragAccumY += dragAmount.y
                                        }
                                    }
                                )
                            }
                        } else it
                    }
            ) {
                // The card list, shared by the notification list and one app's page.
                val notificationList: @Composable (List<OverlayNotificationItem>, LazyListState) -> Unit = { items, state ->
                    CompositionLocalProvider(LocalOverlayTts provides overlayTts) {
                        LazyColumn(
                            state = state,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 88.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(items, key = { it.key }) { item ->
                                val conversationKey = item.getConversationKey()
                                Box(modifier = Modifier.animateItem()) {
                                    AndroidAutoNotificationCard(
                                        item = item,
                                        isUnread = isUnread(item, readMarks),
                                        simpleNotificationCenter = simpleNotificationCenter,
                                        replaceTextWithVoice = replaceTextWithVoice,
                                        speechLanguages = speechLanguages,
                                        ttsVolume = ttsVolume,
                                        autoStartReply = readyReplyKey == conversationKey,
                                        maxMessages = maxConversationMessages,
                                        collapsedMessages = collapsedConversationMessages,
                                        tapToExpand = tapToExpand,
                                        onReplyStarted = { onReplyRequestHandled(conversationKey) },
                                        autoExpand = isVisible && expandRequestKey == conversationKey,
                                        onExpandHandled = { onExpandRequestHandled(conversationKey) },
                                        onDismiss = { onDismissItem(item) },
                                        onInputFocusChanged = onInputFocusChanged
                                    )
                                }
                            }
                        }
                    }
                }

                Column(modifier = Modifier.fillMaxSize()) {
                    when (val current = shownPage) {
                        OverlayPanelPage.Notifications -> {
                            AndroidAutoHeader(
                                notificationCount = notifications.size,
                                simpleNotificationCenter = simpleNotificationCenter,
                                reversed = headerReversed,
                                onClearAllClick = onClearAllClick,
                                onCloseClick = onCloseClick,
                                onAppsClick = if (carAppsEnabled) {
                                    {
                                        page = OverlayPanelPage.Apps
                                        onCarAppsOpened()
                                    }
                                } else null
                            )

                            if (notifications.isEmpty()) {
                                AndroidAutoEmptyState(
                                    isConnected = isConnected,
                                    hasLocalNetwork = hasLocalNetwork,
                                    includeLocalDevice = includeLocalDevice,
                                    isNotificationAccessGranted = isNotificationAccessGranted,
                                    onOpenNotificationSettings = onOpenNotificationSettings
                                )
                            } else {
                                // Not with this phone's notifications included: they work without a network.
                                if (!isConnected && !hasLocalNetwork && !includeLocalDevice) {
                                    AndroidAutoNoNetworkBanner(
                                        modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp)
                                    )
                                }
                                notificationList(notifications, listState)
                            }
                        }
                        OverlayPanelPage.Apps -> {
                            val apps = remember(carApps, notifications, mediaStates, carMediaAvailable) {
                                buildLauncherApps(carApps, notifications, mediaStates, includeMedia = carMediaAvailable)
                            }
                            AndroidAutoAppsHeader(
                                title = "Apps",
                                icon = null,
                                reversed = headerReversed,
                                onBack = { page = OverlayPanelPage.Notifications },
                                onCloseClick = onCloseClick
                            )
                            AndroidAutoAppsGrid(
                                apps = apps,
                                emptyText = if (isConnected && !carAppsPeerSupported && !includeLocalDevice)
                                    "Update the app on the other device to see its apps here"
                                else
                                    "Messaging and media apps that work with Android Auto show up here",
                                onAppClick = { page = OverlayPanelPage.App(it.packageName) }
                            )
                        }
                        is OverlayPanelPage.App -> {
                            val apps = remember(carApps, notifications, mediaStates, carMediaAvailable) {
                                buildLauncherApps(carApps, notifications, mediaStates, includeMedia = carMediaAvailable)
                            }
                            val app = apps.firstOrNull { it.packageName == current.packageName }
                            val appItems = remember(notifications, current.packageName) {
                                notifications.filter { it.packageName == current.packageName }
                            }
                            val mediaState = mediaStates[current.packageName]
                            val appName = app?.name ?: mediaState?.appName ?: appItems.firstOrNull()?.appName ?: current.packageName
                            AndroidAutoAppsHeader(
                                title = appName,
                                icon = rememberLauncherIcon(app),
                                reversed = headerReversed,
                                onBack = { page = OverlayPanelPage.Apps },
                                onCloseClick = onCloseClick
                            )
                            if (app?.isMedia == true || mediaState != null) {
                                // Its playback notification would only repeat the Now playing card.
                                val conversations = remember(appItems) { appItems.filter { it.isConversation } }
                                AndroidAutoMediaPage(
                                    packageName = current.packageName,
                                    appName = appName,
                                    state = mediaState,
                                    error = mediaError,
                                    overlayTts = overlayTts,
                                    speechLanguages = speechLanguages,
                                    canBrowse = remember(current.packageName, mediaState?.isLocal, carMediaAvailable) {
                                        canBrowse(current.packageName)
                                    },
                                    browsePages = browsePages,
                                    onBrowse = { parentId, query, force -> onBrowse(current.packageName, parentId, query, force) },
                                    onCommand = { type, query, mediaId -> onMediaCommand(current.packageName, type, query, mediaId) },
                                    onInputFocusChanged = onInputFocusChanged,
                                    modifier = Modifier.weight(1f),
                                    belowNowPlaying = {
                                        if (conversations.isNotEmpty()) {
                                            Spacer(modifier = Modifier.height(8.dp))
                                            notificationList(conversations, appListState)
                                        }
                                    }
                                )
                            } else if (appItems.isEmpty()) {
                                AndroidAutoAppsGrid(apps = emptyList(), emptyText = "No new messages", onAppClick = {})
                            } else {
                                notificationList(appItems, appListState)
                            }
                        }
                    }
                }

                // Undo bar for the last dismissal.
                AnimatedVisibility(
                    visible = pendingDismissCount > 0,
                    enter = slideInVertically { it } + fadeIn(),
                    exit = slideOutVertically { it } + fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(28.dp))
                            .background(colors.Scrim)
                            .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (pendingDismissCount == 1) "Notification dismissed" else "$pendingDismissCount notifications dismissed",
                            color = androidx.compose.ui.graphics.Color.White,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onUndoDismiss) {
                            Text("Undo", color = AutoNightPalette.Accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
