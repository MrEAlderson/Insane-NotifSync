package de.marcely.notifsyncer.overlay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.overlay.OverlayNotificationItem

@Composable
fun PillTag(item: OverlayNotificationItem) {
    val (label, bg, textClr) = when {
        item.isSocialMedia -> Triple("Social", Color(0xFF7B1FA2), Color.White)
        item.isRemote -> Triple("Remote", Color(0xFF00796B), Color.White)
        else -> Triple("Local", Color(0xFF455A64), Color.White)
    }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            color = textClr,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun AndroidAutoEmptyState(
    isConnected: Boolean,
    includeLocalDevice: Boolean,
    isNotificationAccessGranted: Boolean,
    onOpenNotificationSettings: () -> Unit
) {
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
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1B1E2B)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        showPermissionWarning -> Icons.Default.Notifications
                        showNoDevice -> Icons.Default.CloudOff
                        else -> Icons.Default.CheckCircle
                    },
                    contentDescription = null,
                    tint = when {
                        showPermissionWarning -> Color(0xFFFF9800)
                        showNoDevice -> Color(0xFF757575)
                        else -> Color(0xFF4CAF50)
                    },
                    modifier = Modifier.size(32.dp)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = when {
                    showPermissionWarning -> "Notification Access Required"
                    showNoDevice -> "No Device Connected"
                    else -> "No new notifications"
                },
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = when {
                    showPermissionWarning -> "Please grant Notification Access permission to see local notifications."
                    showNoDevice -> "Connect a device in the Devices tab to sync notifications."
                    else -> "You're all caught up!"
                },
                color = Color(0xFF8A90A2),
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )
            if (showPermissionWarning) {
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onOpenNotificationSettings,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6200EE))
                ) {
                    Text("Open Settings")
                }
            }
        }
    }
}
