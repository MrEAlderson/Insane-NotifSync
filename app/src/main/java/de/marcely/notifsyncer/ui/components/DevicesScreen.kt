package de.marcely.notifsyncer.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.unit.dp
import de.marcely.notifsyncer.security.SecurityManager
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.ui.MainViewModel

@Composable
fun DevicesScreen(devices: List<SecurityManager.DeviceInfo>, connectedPeers: Set<String>, viewModel: MainViewModel) {
    val selectedRole by viewModel.selectedRole.collectAsState()
    val refreshingDeviceId by viewModel.refreshingDeviceId.collectAsState()
    var deviceToRemove by remember { mutableStateOf<SecurityManager.DeviceInfo?>(null) }

    Column {
        Text("Authorized Devices", style = MaterialTheme.typography.titleMedium)
        Spacer(modifier = Modifier.height(8.dp))
        
        if (devices.isEmpty()) {
            PairingHelpCard(selectedRole)
        }

        LazyColumn {
            items(devices, key = { it.id }) { device ->
                DeviceListItem(device, connectedPeers, refreshingDeviceId, selectedRole, viewModel) {
                    deviceToRemove = it
                }
            }
        }
    }

    deviceToRemove?.let { device ->
        RemoveDeviceDialog(device, viewModel) {
            deviceToRemove = null
        }
    }
}

@Composable
private fun PairingHelpCard(selectedRole: SettingsManager.Role) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(12.dp))
                Text("How to pair a new device:", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            
            val steps = if (selectedRole == SettingsManager.Role.SERVER) {
                listOf(
                    "1. Make sure 'Server' is active on the Home tab.",
                    "2. On your OTHER device, select 'Client' mode.",
                    "3. Scan for nearby servers on the other device.",
                    "4. Accept the pairing request when it appears here.",
                )
            } else {
                listOf(
                    "1. Ensure your OTHER device is in 'Server' mode and active.",
                    "2. Scan for nearby servers on the Home tab.",
                    "3. Once found, tap 'Pair Securely'.",
                    "4. Accept the request on your other device.",
                )
            }
            
            steps.forEach { step ->
                Text(
                    text = step,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun DeviceListItem(
    device: SecurityManager.DeviceInfo,
    connectedPeers: Set<String>,
    refreshingDeviceId: String?,
    selectedRole: SettingsManager.Role,
    viewModel: MainViewModel,
    onRemoveRequest: (SecurityManager.DeviceInfo) -> Unit
) {
    val isConnected = connectedPeers.contains(device.id)
    val isRefreshing = refreshingDeviceId == device.id
    
    ListItem(
        headlineContent = { Text(device.name) },
        supportingContent = { 
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (isConnected) "● Connected" else "○ Disconnected",
                        color = if (isConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                
                // Clearer Sending/Receiving Info
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    SyncDirectionIcon(
                        active = device.isSyncEnabled, 
                        icon = Icons.AutoMirrored.Filled.Send, 
                        label = "Sending"
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    SyncDirectionIcon(
                        active = device.isPeerSyncEnabled, 
                        icon = Icons.AutoMirrored.Filled.Input, 
                        label = "Receiving"
                    )
                }
            }
        },
        trailingContent = {
            DeviceActions(device, isConnected, isRefreshing, selectedRole, viewModel, onRemoveRequest)
        },
    )
}

@Composable
private fun SyncDirectionIcon(active: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon, 
            contentDescription = null, 
            modifier = Modifier.size(12.dp),
            tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        )
        Text(
            text = label, 
            style = MaterialTheme.typography.labelSmall,
            color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(start = 4.dp)
        )
    }
}

@Composable
private fun DeviceActions(
    device: SecurityManager.DeviceInfo,
    isConnected: Boolean,
    isRefreshing: Boolean,
    selectedRole: SettingsManager.Role,
    viewModel: MainViewModel,
    onRemoveRequest: (SecurityManager.DeviceInfo) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(
            checked = device.isSyncEnabled, 
            onCheckedChange = { viewModel.toggleDeviceSync(device.id) },
            thumbContent = if (device.isSyncEnabled) {
                { Icon(Icons.Default.Sync, modifier = Modifier.size(SwitchDefaults.IconSize), contentDescription = null) }
            } else null
        )
        
        Spacer(modifier = Modifier.width(8.dp))
        
        if (!isConnected) {
            if (isRefreshing) {
                RefreshingIcon()
            } else if (selectedRole == SettingsManager.Role.CLIENT) {
                IconButton(onClick = { viewModel.refreshConnection(device.id) }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Re-connect")
                }
            }
        } else {
            IconButton(onClick = { viewModel.disconnect() }) {
                Icon(Icons.Default.LinkOff, contentDescription = "Close connection", tint = MaterialTheme.colorScheme.error)
            }
        }
        IconButton(onClick = { onRemoveRequest(device) }) {
            Icon(Icons.Default.Delete, contentDescription = "Remove")
        }
    }
}

@Composable
private fun RefreshingIcon() {
    val infiniteTransition = rememberInfiniteTransition(label = "refresh")
    val rotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "rotation"
    )
    Icon(
        Icons.Default.Refresh, 
        contentDescription = "Refreshing...", 
        modifier = Modifier.rotate(rotation).padding(12.dp),
        tint = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun RemoveDeviceDialog(
    device: SecurityManager.DeviceInfo,
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove Device") },
        text = { Text("Are you sure you want to remove '${device.name}'? You will need to pair again to sync.") },
        confirmButton = {
            Button(
                onClick = { 
                    viewModel.removeDevice(device.id)
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text("Remove") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
