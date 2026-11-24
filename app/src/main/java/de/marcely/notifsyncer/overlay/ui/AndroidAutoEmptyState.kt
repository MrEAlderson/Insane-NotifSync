package de.marcely.notifsyncer.overlay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Android Auto style empty state: one large icon and one short line. */
@Composable
fun AndroidAutoEmptyState(
    isConnected: Boolean,
    includeLocalDevice: Boolean,
    isNotificationAccessGranted: Boolean,
    onOpenNotificationSettings: () -> Unit
) {
    val colors = AutoColors
    val showPermissionWarning = includeLocalDevice && !isNotificationAccessGranted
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
                    showPermissionWarning -> "Notification access needed"
                    showNoDevice -> "No device connected"
                    else -> "No new notifications"
                },
                color = colors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            )
            if (showPermissionWarning) {
                Spacer(modifier = Modifier.height(20.dp))
                AutoActionButton(
                    text = "Open settings",
                    icon = null,
                    containerColor = colors.Accent,
                    contentColor = colors.OnAccent,
                    onClick = onOpenNotificationSettings
                )
            }
        }
    }
}
