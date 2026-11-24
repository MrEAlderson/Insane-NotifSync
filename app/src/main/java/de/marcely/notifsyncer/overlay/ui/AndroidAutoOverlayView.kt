package de.marcely.notifsyncer.overlay.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import de.marcely.notifsyncer.overlay.OverlayPanelPosition
import de.marcely.notifsyncer.overlay.OverlayPanelSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

@Composable
fun AndroidAutoOverlayView(
    isVisible: Boolean,
    panelSize: OverlayPanelSize,
    panelPosition: OverlayPanelPosition = OverlayPanelPosition.BOTTOM_RIGHT,
    notifications: List<OverlayNotificationItem>,
    isConnected: Boolean = true,
    includeLocalDevice: Boolean = false,
    swipeToCloseEnabled: Boolean = true,
    simpleNotificationCenter: Boolean = false,
    headerReversed: Boolean = false,
    replaceTextWithVoice: Boolean = false,
    speechLanguages: Set<String> = emptySet(),
    ttsVolume: Float = 1.5f,
    isNotificationAccessGranted: Boolean = true,
    onCloseClick: () -> Unit,
    onClearAllClick: () -> Unit,
    onDismissItem: (OverlayNotificationItem) -> Unit,
    onOpenNotificationSettings: () -> Unit = {},
    onInputFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    // One TTS engine for all cards: created on the first speech, released with the overlay.
    val context = LocalContext.current
    val overlayTts = remember(context) { OverlayTts(context) }
    DisposableEffect(overlayTts) {
        onDispose { overlayTts.shutdown() }
    }

    val (widthDp, heightDp) = when (panelSize) {
        OverlayPanelSize.SMALL -> Pair(320.dp, 420.dp)
        OverlayPanelSize.MEDIUM -> Pair(380.dp, 520.dp)
        OverlayPanelSize.LARGE -> Pair(440.dp, 620.dp)
        OverlayPanelSize.EXTRA_LARGE -> Pair(500.dp, 700.dp)
    }

    val transformOrigin = when (panelPosition) {
        OverlayPanelPosition.BOTTOM_RIGHT -> TransformOrigin(1f, 1f)
        OverlayPanelPosition.BOTTOM_LEFT -> TransformOrigin(0f, 1f)
        OverlayPanelPosition.TOP_RIGHT -> TransformOrigin(1f, 0f)
        OverlayPanelPosition.TOP_LEFT -> TransformOrigin(0f, 0f)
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

    AnimatedVisibility(
        visible = isVisible,
        enter = scaleIn(initialScale = 0.2f, transformOrigin = transformOrigin, animationSpec = spring(dampingRatio = 0.85f, stiffness = 950f)) + fadeIn(animationSpec = tween(50)),
        exit = scaleOut(targetScale = 0.2f, transformOrigin = transformOrigin, animationSpec = spring(dampingRatio = 0.9f, stiffness = 1000f)) + fadeOut(animationSpec = tween(50)),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(curX.roundToInt(), curY.roundToInt()) }
                .alpha(dragAlpha)
                .size(width = widthDp, height = heightDp)
                .shadow(elevation = 20.dp, shape = RoundedCornerShape(28.dp))
                .clip(RoundedCornerShape(28.dp))
                .background(AutoColors.PanelBg)
                .border(width = 1.dp, color = AutoColors.PanelBorder, shape = RoundedCornerShape(28.dp))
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
                                            val targetX = dirX * 1200f
                                            val targetY = dirY * 1200f

                                            launch {
                                                animOffsetX.animateTo(
                                                    targetValue = targetX,
                                                    animationSpec = tween(durationMillis = 130, easing = FastOutLinearInEasing)
                                                )
                                            }
                                            launch {
                                                animOffsetY.animateTo(
                                                    targetValue = targetY,
                                                    animationSpec = tween(durationMillis = 130, easing = FastOutLinearInEasing)
                                                )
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
            Column(modifier = Modifier.fillMaxSize()) {
                AndroidAutoHeader(
                    notificationCount = notifications.size,
                    simpleNotificationCenter = simpleNotificationCenter,
                    reversed = headerReversed,
                    onClearAllClick = onClearAllClick,
                    onCloseClick = onCloseClick
                )

                if (notifications.isEmpty()) {
                    AndroidAutoEmptyState(
                        isConnected = isConnected,
                        includeLocalDevice = includeLocalDevice,
                        isNotificationAccessGranted = isNotificationAccessGranted,
                        onOpenNotificationSettings = onOpenNotificationSettings
                    )
                } else {
                    CompositionLocalProvider(LocalOverlayTts provides overlayTts) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(notifications, key = { it.key }) { item ->
                            Box(modifier = Modifier.animateItem()) {
                            AndroidAutoNotificationCard(
                                item = item,
                                simpleNotificationCenter = simpleNotificationCenter,
                                replaceTextWithVoice = replaceTextWithVoice,
                                speechLanguages = speechLanguages,
                                ttsVolume = ttsVolume,
                                onDismiss = { onDismissItem(item) },
                                onInputFocusChanged = onInputFocusChanged
                            )
                            }
                        }
                    }
                    }
                }
            }
        }
    }
}
