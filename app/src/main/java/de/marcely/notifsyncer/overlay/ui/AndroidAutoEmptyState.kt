package de.marcely.notifsyncer.overlay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.R

/** Android Auto style empty state: one large icon and one short line. */
@Composable
fun AndroidAutoEmptyState(
    isConnected: Boolean,
    hasLocalNetwork: Boolean = true,
    includeLocalDevice: Boolean,
    isNotificationAccessGranted: Boolean,
    onOpenNotificationSettings: () -> Unit
) {
    val colors = AutoColors
    val showPermissionWarning = includeLocalDevice && !isNotificationAccessGranted
    val showNoNetwork = !isConnected && !hasLocalNetwork && !includeLocalDevice
    val showNoDevice = !isConnected && !includeLocalDevice

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = when {
                    showPermissionWarning -> Icons.Default.NotificationsOff
                    showNoNetwork -> Icons.Default.WifiOff
                    showNoDevice -> Icons.Default.CloudOff
                    else -> Icons.Default.NotificationsNone
                },
                contentDescription = null,
                tint = colors.TextSecondary,
                modifier = Modifier.size(72.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = when {
                    showPermissionWarning -> stringResource(R.string.empty_access)
                    showNoNetwork -> stringResource(R.string.empty_no_network)
                    showNoDevice -> stringResource(R.string.empty_no_device)
                    else -> stringResource(R.string.empty_none)
                },
                color = colors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            )
            if (showNoNetwork && !showPermissionWarning) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.empty_no_network_text),
                    color = colors.TextSecondary,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center
                )
            }
            if (showPermissionWarning) {
                Spacer(modifier = Modifier.height(20.dp))
                AutoActionButton(
                    text = stringResource(R.string.open_settings),
                    icon = null,
                    containerColor = colors.Accent,
                    contentColor = colors.OnAccent,
                    onClick = onOpenNotificationSettings
                )
            }
        }
    }
}

/** Shown above the notifications while there is neither a Wi-Fi network nor an active hotspot. */
@Composable
fun AndroidAutoNoNetworkBanner(modifier: Modifier = Modifier) {
    val colors = AutoColors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.ButtonBg)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.WifiOff,
            contentDescription = null,
            tint = colors.Danger,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = stringResource(R.string.banner_no_network),
            color = colors.TextPrimary,
            fontSize = 14.sp
        )
    }
}
