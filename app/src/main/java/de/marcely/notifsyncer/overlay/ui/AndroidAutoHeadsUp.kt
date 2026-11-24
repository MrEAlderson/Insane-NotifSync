package de.marcely.notifsyncer.overlay.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.ui.unit.dp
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
    speechLanguages: Set<String>,
    ttsVolume: Float,
    onHide: () -> Unit,
    onOpen: () -> Unit,
    onTypedReply: (OverlayNotificationItem) -> Unit,
    onBusyChanged: (Boolean) -> Unit
) {
    // Keep showing the last item while the exit animation runs.
    var lastItem by remember { mutableStateOf(item) }
    if (item != null) lastItem = item
    var busy by remember { mutableStateOf(false) }

    // Auto-hide, restarted whenever a new message comes in; paused while playing or replying.
    LaunchedEffect(item?.key, item?.getLatestIncomingTime(), busy) {
        if (item != null && !busy) {
            delay(HEADS_UP_TIMEOUT_MS)
            onHide()
        }
    }

    AutoTheme {
        AnimatedVisibility(
            visible = item != null,
            enter = slideInVertically(spring(dampingRatio = 0.85f, stiffness = 700f)) { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut()
        ) {
            val shown = lastItem ?: return@AnimatedVisibility
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .shadow(elevation = 12.dp, shape = RoundedCornerShape(24.dp))
            ) {
                AndroidAutoNotificationCard(
                    item = shown,
                    isUnread = true,
                    simpleNotificationCenter = true,
                    replaceTextWithVoice = replaceTextWithVoice,
                    speechLanguages = speechLanguages,
                    ttsVolume = ttsVolume,
                    compact = true,
                    // Swiping or closing the banner only hides it; the notification stays.
                    onDismiss = onHide,
                    onInputFocusChanged = {},
                    onTypedReplyElsewhere = { onTypedReply(shown) },
                    onOpen = onOpen,
                    onBusyChanged = {
                        busy = it
                        onBusyChanged(it)
                    }
                )
            }
        }
    }
}
