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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.rememberUpdatedState
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.carapps.CarAppEntry
import de.marcely.notifsyncer.carapps.CarAppsManager
import de.marcely.notifsyncer.carapps.MediaBrowsePage
import de.marcely.notifsyncer.carapps.MediaCommandRequest
import de.marcely.notifsyncer.carapps.mediaBrowseKey
import de.marcely.notifsyncer.carapps.MediaError
import de.marcely.notifsyncer.carapps.MediaUiState
import de.marcely.notifsyncer.carapps.buildLauncherApps
import de.marcely.notifsyncer.overlay.NavigationLink
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import de.marcely.notifsyncer.overlay.navigationLinksOf
import de.marcely.notifsyncer.overlay.OverlayPanelPosition
import de.marcely.notifsyncer.share.LocationHistoryEntry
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
    /** The other device's user doesn't share its apps and media. */
    carAppsSharingDisabled: Boolean = false,
    onCarAppsOpened: () -> Unit = {},
    /** The connected device's name, for apps installed on both devices. */
    otherDeviceName: String = "Other device",
    /** Experimental car media: media apps are shown at all (a device that can report them is there). */
    carMediaAvailable: Boolean = false,
    mediaStates: Map<String, MediaUiState> = emptyMap(),
    mediaError: MediaError? = null,
    onMediaCommand: (packageName: String, MediaCommandRequest) -> Unit = { _, _ -> },
    /** Experimental car media browsing: whether an app's library can be browsed from here. */
    canBrowse: (packageName: String) -> Boolean = { false },
    browsePages: Map<String, MediaBrowsePage> = emptyMap(),
    onBrowse: (packageName: String, parentId: String?, query: String?, force: Boolean) -> Unit = { _, _, _, _ -> },
    onLoadMoreBrowse: (packageName: String, parentId: String?, query: String?) -> Unit = { _, _, _ -> },
    /** Apps on both devices: which one the user picked (package → this device). */
    preferLocal: Map<String, Boolean> = emptyMap(),
    onPickDevice: (packageName: String, isLocal: Boolean) -> Unit = { _, _ -> },
    /** Messengers' conversations that left the notification center, for their app's page. */
    recentConversations: List<OverlayNotificationItem> = emptyList(),
    onDismissRecent: (OverlayNotificationItem) -> Unit = {},
    /** The Apps view (or an app's page) is shown or hidden: media is only watched while it is. */
    onCarAppsShownChanged: (Boolean) -> Unit = {},
    /** A place somebody sent was chosen. */
    onNavigate: (url: String) -> Unit = {},
    /** Conversation whose places to choose from are asked for (from the heads-up). */
    navigationRequestKey: String? = null,
    onNavigationRequestHandled: (String) -> Unit = {},
    /** Location history: null while the feature is off (no button); else the places sent, newest first. */
    locationHistory: List<LocationHistoryEntry>? = null,
    onClearLocationHistory: () -> Unit = {},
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
    // Where the Apps button leads: the last app page (and, per media app, its tab and library
    // position), like Android Auto. The panel itself still opens on the notifications.
    var lastAppsPage by remember { mutableStateOf<OverlayPanelPage>(OverlayPanelPage.Apps) }
    val mediaPageStates = remember { HashMap<String, MediaPageState>() }
    fun openPage(target: OverlayPanelPage) {
        page = target
        if (target != OverlayPanelPage.Notifications) lastAppsPage = target
    }
    LaunchedEffect(isVisible, carAppsEnabled) {
        if (!isVisible || !carAppsEnabled) page = OverlayPanelPage.Notifications
        if (!carAppsEnabled) {
            lastAppsPage = OverlayPanelPage.Apps
            mediaPageStates.clear()
        }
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

    // Several places were sent: the user chooses one. Empty while there is nothing to choose.
    var navigationChoices by remember { mutableStateOf(emptyList<NavigationLink>()) }
    LaunchedEffect(isVisible) { if (!isVisible) navigationChoices = emptyList() }
    LaunchedEffect(navigationRequestKey, isVisible) {
        val key = navigationRequestKey ?: return@LaunchedEffect
        if (!isVisible) return@LaunchedEffect
        val item = notifications.firstOrNull { it.getConversationKey() == key }
        if (item != null) navigationChoices = navigationLinksOf(item)
        onNavigationRequestHandled(key)
    }

    var showHistory by remember { mutableStateOf(false) }
    LaunchedEffect(isVisible, locationHistory == null) { if (!isVisible || locationHistory == null) showHistory = false }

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
                    // No shadow: the window is exactly the panel's size, so it would only show
                    // (gray) in the rounded corners, and flash while the panel fades in.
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
                val card: @Composable (OverlayNotificationItem, () -> Unit) -> Unit = { item, dismiss ->
                    val conversationKey = item.getConversationKey()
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
                        onDismiss = dismiss,
                        onInputFocusChanged = onInputFocusChanged,
                        onNavigate = { links ->
                            if (links.size == 1) onNavigate(links.first().url) else navigationChoices = links
                        }
                    )
                }

                // The card list, shared by the notification list and the apps' pages: an optional
                // header (Now playing), the cards, and (car apps) the app's earlier conversations.
                val notificationList: @Composable (List<OverlayNotificationItem>, LazyListState, (@Composable () -> Unit)?, List<OverlayNotificationItem>) -> Unit =
                    { items, state, header, earlier ->
                        CompositionLocalProvider(LocalOverlayTts provides overlayTts) {
                            LazyColumn(
                                state = state,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 88.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (header != null) {
                                    item(key = "header") { header() }
                                }
                                items(items, key = { it.key }) { item ->
                                    Box(modifier = Modifier.animateItem()) { card(item) { onDismissItem(item) } }
                                }
                                if (earlier.isNotEmpty()) {
                                    item(key = "earlier") {
                                        Text(
                                            text = stringResource(R.string.panel_earlier),
                                            color = colors.TextSecondary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp)
                                        )
                                    }
                                    items(earlier, key = { it.key }) { item ->
                                        Box(modifier = Modifier.animateItem()) { card(item) { onDismissRecent(item) } }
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
                                onHistoryClick = if (locationHistory != null) {
                                    { showHistory = true }
                                } else null,
                                onAppsClick = if (carAppsEnabled) {
                                    {
                                        openPage(lastAppsPage)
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
                                notificationList(notifications, listState, null, emptyList())
                            }
                        }
                        OverlayPanelPage.Apps -> {
                            val apps = remember(carApps, notifications, mediaStates, carMediaAvailable, recentConversations) {
                                buildLauncherApps(
                                    carApps, notifications, mediaStates,
                                    includeMedia = carMediaAvailable,
                                    recent = recentConversations,
                                    includeUnsupported = true
                                )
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
                                emptyText = when {
                                    carAppsSharingDisabled -> CarAppsManager.SHARING_OFF
                                    isConnected && !carAppsPeerSupported && !includeLocalDevice ->
                                        "Update the app on the other device to see its apps here"
                                    else -> "Messaging and media apps that work with Android Auto show up here"
                                },
                                // This device's apps are shown, but the other device's aren't.
                                notice = if (carAppsSharingDisabled && apps.isNotEmpty()) CarAppsManager.SHARING_OFF else null,
                                // Only when both devices' apps can be in the grid.
                                showDevices = includeLocalDevice,
                                otherDeviceName = otherDeviceName,
                                onAppClick = { openPage(OverlayPanelPage.App(it.packageName)) }
                            )
                        }
                        is OverlayPanelPage.App -> {
                            val pkg = current.packageName
                            val apps = remember(carApps, notifications, mediaStates, carMediaAvailable, recentConversations) {
                                buildLauncherApps(
                                    carApps, notifications, mediaStates,
                                    includeMedia = carMediaAvailable,
                                    recent = recentConversations,
                                    includeUnsupported = true
                                )
                            }
                            val app = apps.firstOrNull { it.packageName == pkg }
                            val appItems = remember(notifications, pkg) { notifications.filter { it.packageName == pkg } }
                            val earlier = remember(recentConversations, pkg) { recentConversations.filter { it.packageName == pkg } }
                            val mediaState = mediaStates[pkg]
                            val appName = app?.name ?: mediaState?.appName ?: appItems.firstOrNull()?.appName ?: pkg
                            // The tile decides (a messenger playing a voice note stays a messenger);
                            // an app that isn't in the grid at all only by what it plays.
                            val isMediaPage = if (app != null) app.isMedia && !app.unsupported else mediaState != null
                            val canBrowseApp = isMediaPage && canBrowse(pkg)
                            val pageState = if (isMediaPage) {
                                mediaPageStates.getOrPut(pkg) {
                                    // Browse first only if this app is known to show its library: many
                                    // apps only let Android Auto see it, and an empty page helps nobody.
                                    val root = browsePages[mediaBrowseKey(pkg, null, null)]
                                    val browsable = root?.status == MediaBrowsePage.Status.READY && root.items.isNotEmpty()
                                    MediaPageState(
                                        if (canBrowseApp && browsable && mediaState?.isPlaying != true) MediaPageMode.BROWSE
                                        else MediaPageMode.NOW_PLAYING
                                    )
                                }
                            } else null

                            AndroidAutoAppsHeader(
                                title = appName,
                                icon = rememberLauncherIcon(app),
                                reversed = headerReversed,
                                // Up a library level first, then back to the grid.
                                onBack = { if (pageState?.goBack() != true) openPage(OverlayPanelPage.Apps) },
                                onCloseClick = onCloseClick
                            )
                            when {
                                app?.unsupported == true -> AndroidAutoAppsGrid(
                                    apps = emptyList(),
                                    emptyText = "$appName draws its screens through Android Auto itself, so it can only be used " +
                                        "with a real Android Auto connection. Use it on the phone instead.",
                                    onAppClick = {}
                                )
                                pageState != null -> {
                                    // Its playback notification would only repeat the Now playing card.
                                    val conversations = remember(appItems) { appItems.filter { it.isConversation } }
                                    AndroidAutoMediaPage(
                                        packageName = pkg,
                                        appName = appName,
                                        pageState = pageState,
                                        state = mediaState,
                                        error = mediaError,
                                        overlayTts = overlayTts,
                                        speechLanguages = speechLanguages,
                                        canBrowse = canBrowseApp,
                                        browsePages = browsePages,
                                        onBrowse = { parentId, query, force -> onBrowse(pkg, parentId, query, force) },
                                        onLoadMore = { parentId, query -> onLoadMoreBrowse(pkg, parentId, query) },
                                        onCommand = { request -> onMediaCommand(pkg, request) },
                                        onInputFocusChanged = onInputFocusChanged,
                                        deviceChoice = if (app?.onBothDevices == true) {
                                            DeviceChoice(
                                                otherDeviceName = otherDeviceName,
                                                shownLocally = preferLocal[pkg] ?: mediaState?.isLocal ?: false,
                                                onPick = { isLocal -> onPickDevice(pkg, isLocal) }
                                            )
                                        } else null,
                                        modifier = Modifier.weight(1f),
                                        nowPlayingContent = { header ->
                                            notificationList(conversations, appListState, header, earlier)
                                        }
                                    )
                                }
                                appItems.isEmpty() && earlier.isEmpty() ->
                                    AndroidAutoAppsGrid(apps = emptyList(), emptyText = "No new messages", onAppClick = {})
                                else -> notificationList(appItems, appListState, null, earlier)
                            }
                        }
                    }
                }

                if (showHistory && locationHistory != null) {
                    AndroidAutoLocationHistory(
                        entries = locationHistory,
                        onPick = {
                            showHistory = false
                            onNavigate(it.url)
                        },
                        onClear = onClearLocationHistory,
                        onClose = { showHistory = false }
                    )
                }

                if (navigationChoices.isNotEmpty()) {
                    AndroidAutoNavigationPicker(
                        links = navigationChoices,
                        onPick = {
                            navigationChoices = emptyList()
                            onNavigate(it.url)
                        },
                        onClose = { navigationChoices = emptyList() }
                    )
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
                            text = pluralStringResource(R.plurals.panel_dismissed, pendingDismissCount, pendingDismissCount),
                            color = androidx.compose.ui.graphics.Color.White,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onUndoDismiss) {
                            Text(stringResource(R.string.panel_undo), color = AutoNightPalette.Accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
