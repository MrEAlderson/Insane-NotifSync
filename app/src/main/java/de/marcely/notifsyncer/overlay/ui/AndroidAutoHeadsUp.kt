package de.marcely.notifsyncer.overlay.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.dp
import de.marcely.notifsyncer.overlay.NavigationLink
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import kotlinx.coroutines.delay

/** How long the banner stays up when it isn't being used. */
private const val HEADS_UP_TIMEOUT_MS = 8_000L

/**
 * Android Auto style heads-up: a compact card for a newly arrived message with Play and Reply,
 * shown while the notification center is closed.
 */
@Composable
fun AndroidAutoHeadsUp(
    item: OverlayNotificationItem?,
    replaceTextWithVoice: Boolean,
    speechLanguages: List<String>,
    ttsVolume: Float,
    tapToExpand: Boolean = false,
    onHide: () -> Unit,
    /** The user swiped or closed the banner. */
    onSwipeAway: () -> Unit = onHide,
    /** Opens the notification center on this conversation. */
    onOpen: (OverlayNotificationItem) -> Unit,
    onTypedReply: (OverlayNotificationItem) -> Unit,
    onBusyChanged: (Boolean) -> Unit,
    onNavigate: (OverlayNotificationItem, List<NavigationLink>) -> Unit
) {
    // Keep showing the last item while the exit animation runs.
    var lastItem by remember { mutableStateOf(item) }
    if (item != null) lastItem = item
    var busy by remember { mutableStateOf(false) }

    // Auto-hide, restarted whenever a new message comes in; paused while playing or replying.
    LaunchedEffect(item?.key, item?.getLatestIncomingTime(), busy) {
        // Timers and alarms stay until they stop ringing (or are closed).
        if (item != null && !busy && item.kind == de.marcely.notifsyncer.overlay.OverlayItemKind.NORMAL) {
            delay(HEADS_UP_TIMEOUT_MS)
            onHide()
        }
    }

    // The window is attached together with the first item, so a plain `visible = item != null`
    // would start out visible and skip the slide-in. Start hidden and animate towards the target.
    val visibleState = remember { MutableTransitionState(false) }
    visibleState.targetState = item != null

    AutoTheme {
        AnimatedVisibility(
            visibleState = visibleState,
            // A short, slightly springy "drop in" from the top center. Scaling stays inside the
            // banner's window (a slide would be clipped by the window edge and look like a wipe).
            enter = scaleIn(
                initialScale = 0.82f,
                transformOrigin = TransformOrigin(0.5f, 0f),
                animationSpec = spring(dampingRatio = 0.68f, stiffness = 520f)
            ) + fadeIn(animationSpec = tween(durationMillis = 160)),
            exit = scaleOut(
                targetScale = 0.92f,
                transformOrigin = TransformOrigin(0.5f, 0f),
                animationSpec = tween(durationMillis = 140)
            ) + fadeOut(animationSpec = tween(durationMillis = 140))
        ) {
            val shown = lastItem ?: return@AnimatedVisibility
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                AndroidAutoNotificationCard(
                    item = shown,
                    isUnread = true,
                    // The banner itself already says it's new.
                    showUnreadDot = false,
                    simpleNotificationCenter = true,
                    replaceTextWithVoice = replaceTextWithVoice,
                    speechLanguages = speechLanguages,
                    ttsVolume = ttsVolume,
                    compact = true,
                    tapToExpand = tapToExpand,
                    // Swiping or closing the banner only hides it; the notification stays.
                    onDismiss = onSwipeAway,
                    onInputFocusChanged = {},
                    onTypedReplyElsewhere = { onTypedReply(shown) },
                    onOpen = { onOpen(shown) },
                    onNavigate = { onNavigate(shown, it) },
                    onBusyChanged = {
                        busy = it
                        onBusyChanged(it)
                    }
                )
            }
        }
    }
}
