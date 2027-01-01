package de.marcely.notifsyncer.overlay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.R

@Composable
fun AndroidAutoHeader(
    notificationCount: Int,
    simpleNotificationCenter: Boolean,
    reversed: Boolean = false,
    onClearAllClick: () -> Unit,
    onCloseClick: () -> Unit,
    /** Experimental car apps: shows the Apps button. Null (the default) leaves the header as it was. */
    onAppsClick: (() -> Unit)? = null,
    /** Location history enabled: shows its button. Null (the default) leaves the header as it was. */
    onHistoryClick: (() -> Unit)? = null
) {
    // Reversed = mirrored: close button on the far left, title on the right. Laying the header out
    // right-to-left flips both groups, their inner order and the start/end padding in one go.
    val direction = if (reversed) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides direction) {
    BoxWithConstraints {
    val clearAll = stringResource(R.string.panel_clear_all)
    // Everything but the title: the margins, the count and the buttons.
    val besidesTitle = 30.dp + 54.dp + 44.dp + (if (onHistoryClick != null) 52.dp else 0.dp) + (if (onAppsClick != null) 54.dp else 0.dp) +
        38.dp + rememberTextWidth(clearAll, 15.sp, FontWeight.Medium)
    val showsClearAllText = simpleNotificationCenter ||
        rememberTextWidth(stringResource(R.string.panel_title), 22.sp, FontWeight.SemiBold) + besidesTitle <= maxWidth
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            if (!simpleNotificationCenter) {
                Text(
                    text = stringResource(R.string.panel_title),
                    color = AutoColors.TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (notificationCount > 0) {
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(AutoColors.ButtonBg)
                            .padding(horizontal = 9.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "$notificationCount",
                            color = AutoColors.TextSecondary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onHistoryClick != null) {
                // Looks like the other header icons, with a larger touch area to hit it easily. A pin
                // with a small clock: the places that were sent before.
                IconButton(onClick = onHistoryClick, modifier = Modifier.size(52.dp)) {
                    Box(modifier = Modifier.size(30.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.LocationOn,
                            contentDescription = stringResource(R.string.places_recent),
                            tint = AutoColors.TextPrimary,
                            modifier = Modifier.size(26.dp).align(Alignment.TopStart)
                        )
                        // The clock sits on a plate of the panel's color, so it stays readable over the pin.
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(AutoColors.PanelBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = null,
                                tint = AutoColors.TextPrimary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }
            if (onAppsClick != null) {
                AndroidAutoAppsButton(onClick = onAppsClick)
                Spacer(modifier = Modifier.width(2.dp))
            }
            if (notificationCount > 0) {
                AutoClearAllButton(clearAll, showsClearAllText, AutoColors.ButtonBg, AutoColors.TextPrimary, onClearAllClick)
                Spacer(modifier = Modifier.width(6.dp))
            }
            IconButton(onClick = onCloseClick, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.close),
                    tint = AutoColors.TextPrimary,
                    modifier = Modifier.size(26.dp)
                )
            }
        }
    }
    }
    }
}
