package de.marcely.notifsyncer.overlay.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.overlay.FloatingIconForm

@Composable
fun FloatingIconView(
    iconSizeDp: Int,
    unseenCount: Int,
    /** There is at least one notification, read or not: the bell is filled then, outlined otherwise. */
    hasNotifications: Boolean = true,
    bgColorHex: String = "#1C1E26",
    opacity: Float = 1.0f,
    isConnected: Boolean = true,
    /** Connected to a Wi-Fi network or the hotspot is on; without either no device can be reached. */
    hasLocalNetwork: Boolean = true,
    includeLocalDevice: Boolean = false,
    form: FloatingIconForm = FloatingIconForm.CIRCLE,
    /** Only the bell and the count, without the background plate. */
    hideBackground: Boolean = false,
    isDragging: Boolean = false,
    modifier: Modifier = Modifier
) {
    // Grows a little while it can be moved, so it's clear the long press worked.
    val dragScale by animateFloatAsState(
        targetValue = if (isDragging) 1.12f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 600f),
        label = "dragScale"
    )
    val sizeDp = iconSizeDp.coerceIn(36, 200).dp
    val badgeSizeDp = (sizeDp.value * 0.42f).coerceIn(18f, 36f).dp
    // Without the plate the bell is the whole icon, so it's drawn larger to keep about the same size.
    val glyphSizeDp = sizeDp * (if (hideBackground) 0.8f else 0.52f)

    val shape = if (form == FloatingIconForm.SQUARE) RoundedCornerShape(20.dp) else CircleShape

    val surfaceColor = try {
        Color(android.graphics.Color.parseColor(bgColorHex))
    } catch (_: Exception) {
        Color(0xFF1C1E26)
    }

    // Calculate luminance to automatically switch between black and white icon/text for contrast.
    // Without a plate the bell sits on anything, so it's white with a shadow instead.
    val luminance = 0.299f * surfaceColor.red + 0.587f * surfaceColor.green + 0.114f * surfaceColor.blue
    val contentColor = when {
        hideBackground -> Color.White
        luminance > 0.6f -> Color.Black
        else -> Color(0xFFE2E2E8)
    }

    // No Wi-Fi and no hotspot: syncing can't work. Not shown while this phone's own notifications
    // are included, though: the overlay is useful without a network then.
    val showNoNetworkWarning = !isConnected && !hasLocalNetwork && !includeLocalDevice
    val showNoDeviceWarning = !isConnected && !includeLocalDevice

    var lastNonZeroCount by remember { mutableIntStateOf(unseenCount) }
    if (unseenCount > 0) {
        lastNonZeroCount = unseenCount
    }
    val displayCount = if (unseenCount > 0) unseenCount else lastNonZeroCount

    val glyph = when {
        showNoNetworkWarning -> Icons.Default.WifiOff
        showNoDeviceWarning -> Icons.Default.CloudOff
        unseenCount > 0 -> Icons.Default.Notifications
        else -> Icons.Outlined.Notifications
    }
    val glyphDescription = when {
        showNoNetworkWarning -> stringResource(R.string.empty_no_network)
        showNoDeviceWarning -> stringResource(R.string.device_disconnected)
        else -> stringResource(R.string.panel_title)
    }

    // The outer box keeps its full size either way, so the bubble stays as easy to grab.
    Box(
        modifier = modifier
            .size(sizeDp + 8.dp)
            .padding(4.dp)
            .scale(dragScale)
            .alpha(if (isDragging) 1f else opacity.coerceIn(0.1f, 1.0f))
    ) {
        if (hideBackground) {
            Box(modifier = Modifier.size(sizeDp).align(Alignment.Center), contentAlignment = Alignment.Center) {
                // A soft shadow keeps the white bell readable on light content.
                Icon(
                    imageVector = glyph,
                    contentDescription = null,
                    tint = Color.Black.copy(alpha = 0.45f),
                    modifier = Modifier.size(glyphSizeDp).offset(x = 1.dp, y = 1.5.dp)
                )
                Icon(
                    imageVector = glyph,
                    contentDescription = glyphDescription,
                    tint = contentColor,
                    modifier = Modifier.size(glyphSizeDp)
                )
            }
        } else {
            // Main Bell / Disconnected Icon Surface
            Box(
                modifier = Modifier
                    .size(sizeDp)
                    .align(Alignment.Center)
                    .clip(shape)
                    .background(surfaceColor)
                    .border(width = 1.5.dp, color = if (luminance > 0.6f) Color.LightGray else Color(0xFF383B4A), shape = shape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = glyph,
                    contentDescription = glyphDescription,
                    tint = contentColor,
                    modifier = Modifier.size(glyphSizeDp)
                )
            }
        }

        // Unseen count chip, like the count on Android Auto's notification icon. Without the plate
        // it sits on the bell itself instead of the corner of the (now invisible) bubble.
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(if (hideBackground) glyphSizeDp else sizeDp)
        ) {
            AnimatedVisibility(
                visible = unseenCount > 0,
                enter = scaleIn() + fadeIn(),
                exit = scaleOut() + fadeOut(),
                modifier = Modifier.align(Alignment.TopEnd)
            ) {
                Box(
                    modifier = Modifier
                        .height(badgeSizeDp)
                        .widthIn(min = badgeSizeDp)
                        .offset(
                            x = if (hideBackground) -(glyphSizeDp * 0.06f) else 2.dp,
                            y = if (hideBackground) 0.dp else (-2).dp
                        )
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFF8AB4F8))
                        .border(
                            width = 1.5.dp,
                            color = if (hideBackground) Color.Black.copy(alpha = 0.35f) else surfaceColor,
                            shape = RoundedCornerShape(50)
                        )
                        .padding(horizontal = (badgeSizeDp.value * 0.22f).dp),
                    contentAlignment = Alignment.Center
                ) {
                    val badgeText = if (displayCount > 99) "99+" else displayCount.toString()
                    Text(
                        text = badgeText,
                        color = Color(0xFF0B0C0E),
                        fontSize = (badgeSizeDp.value * 0.5f).sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
