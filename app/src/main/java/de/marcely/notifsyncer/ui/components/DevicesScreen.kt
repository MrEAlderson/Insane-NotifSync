package de.marcely.notifsyncer.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.network.ConnectionStatus
import de.marcely.notifsyncer.network.P2pSyncEngine
import de.marcely.notifsyncer.security.SecurityManager
import de.marcely.notifsyncer.ui.MainViewModel

@Composable
fun DevicesScreen(devices: List<SecurityManager.DeviceInfo>, connectedPeers: Set<String>, viewModel: MainViewModel) {
    val refreshingDeviceIds by viewModel.refreshingDeviceIds.collectAsState()
    val isPairingDialogOpen by viewModel.isPairingDialogOpen.collectAsState()
    val discoveredPairingPeers by viewModel.discoveredPairingPeers.collectAsState()
    val connectionStatus by viewModel.connectionStatus.collectAsState()
    var deviceToRemove by remember { mutableStateOf<SecurityManager.DeviceInfo?>(null) }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        // Inlined Authorized Devices header and "Pair Device" button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Authorized Devices", style = MaterialTheme.typography.titleMedium)

            Button(
                onClick = { viewModel.openPairingDialog() },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.height(36.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Pair Device", style = MaterialTheme.typography.labelMedium)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Connect All button (Auto revealed/hidden: visible only when devices are added and not all connected)
        val allConnected = devices.isNotEmpty() && devices.all { connectedPeers.contains(it.id) }
        val allConnectingOrConnected = devices.isNotEmpty() && devices.all { connectedPeers.contains(it.id) || refreshingDeviceIds.contains(it.id) }

        if (devices.isNotEmpty() && !allConnected) {
            Button(
                onClick = { viewModel.connectAll() },
                enabled = !allConnectingOrConnected,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 2.dp)
            ) {
                Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Connect All", style = MaterialTheme.typography.labelLarge)
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        if (devices.isEmpty()) {
            PairingHelpCard()
        }

        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(devices, key = { it.id }) { device ->
                DeviceListItem(device, connectedPeers, refreshingDeviceIds, viewModel) {
                    deviceToRemove = it
                }
            }
        }
    }

    if (isPairingDialogOpen) {
        PairingDiscoveryDialog(
            discoveredPeers = discoveredPairingPeers,
            connectionStatus = connectionStatus,
            viewModel = viewModel,
            onDismiss = { viewModel.closePairingDialog() }
        )
    }

    deviceToRemove?.let { device ->
        RemoveDeviceDialog(device, viewModel) {
            deviceToRemove = null
        }
    }
}

@Composable
private fun PairingDiscoveryDialog(
    discoveredPeers: List<P2pSyncEngine.PairingPeer>,
    connectionStatus: ConnectionStatus,
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    var isSuccess by remember { mutableStateOf(false) }

    LaunchedEffect(connectionStatus) {
        if (connectionStatus is ConnectionStatus.Connected) {
            isSuccess = true
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Devices, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Pair New Device")
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(min = 280.dp, max = 450.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (isSuccess) {
                    Spacer(modifier = Modifier.height(24.dp))
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(80.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                    Text("Pairing Successful!", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Connected and authorized securely.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (connectionStatus is ConnectionStatus.Handshaking && !connectionStatus.isAuthorized) {
                    if (connectionStatus.pin != null) {
                        Text("Verify this code on BOTH devices:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.height(16.dp))
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        ) {
                            Text(
                                text = connectionStatus.pin,
                                style = MaterialTheme.typography.displayMedium,
                                color = MaterialTheme.colorScheme.primary,
                                letterSpacing = 8.sp,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("Device: ${connectionStatus.peer}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.height(16.dp))
                        CircularProgressIndicator(modifier = Modifier.size(36.dp), strokeWidth = 3.dp)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Establishing secure connection...", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Spacer(modifier = Modifier.height(24.dp))
                        CircularProgressIndicator(modifier = Modifier.size(36.dp), strokeWidth = 3.dp)
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("Connecting to ${connectionStatus.peer}...", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Waiting for peer to respond to pairing request...", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (connectionStatus is ConnectionStatus.PairingRequested) {
                    Text("Verify this code on BOTH devices:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.height(16.dp))
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    ) {
                        Text(
                            text = connectionStatus.pin,
                            style = MaterialTheme.typography.displayMedium,
                            color = MaterialTheme.colorScheme.primary,
                            letterSpacing = 8.sp,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text("Device: ${connectionStatus.request.deviceName}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.height(20.dp))
                    Button(
                        onClick = { viewModel.acceptPairing(connectionStatus.request) },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Accept & Pair")
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Text("Searching for nearby devices...", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Make sure the other device has clicked 'Pair Device' as well.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    if (discoveredPeers.isEmpty()) {
                        Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.outlineVariant)
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("No nearby devices found yet...", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                            }
                        }
                    } else {
                        val isConnecting = connectionStatus is ConnectionStatus.Connecting || connectionStatus is ConnectionStatus.Handshaking
                        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                            items(discoveredPeers, key = { it.peerId }) { peer ->
                                Card(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                                ) {
                                    ListItem(
                                        headlineContent = { Text(peer.peerName, fontWeight = FontWeight.Bold) },
                                        supportingContent = { Text("IP: ${peer.host}", style = MaterialTheme.typography.labelSmall) },
                                        trailingContent = {
                                            Button(
                                                onClick = {
                                                    viewModel.connectToPairingPeer(peer.host, peer.port, peer.peerName)
                                                },
                                                enabled = !isConnecting,
                                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                                            ) {
                                                Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text("Pair")
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (isSuccess) {
                Button(onClick = onDismiss) {
                    Text("Done")
                }
            } else {
                // Empty or handled in dismissButton
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (isSuccess) "Close" else "Cancel")
            }
        }
    )
}

@Composable
private fun PairingHelpCard() {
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
            
            val steps = listOf(
                "1. Ensure both devices are on the same Wi-Fi network.",
                "2. Tap 'Pair Device' above on both devices.",
                "3. Verify the 6-digit PIN code matches on both screens.",
                "4. Accept the secure pairing request."
            )
            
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
    refreshingDeviceIds: Set<String>,
    viewModel: MainViewModel,
    onRemoveRequest: (SecurityManager.DeviceInfo) -> Unit
) {
    val isConnected = connectedPeers.contains(device.id)
    val isRefreshing = refreshingDeviceIds.contains(device.id)
    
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
            DeviceActions(device, isConnected, isRefreshing, viewModel, onRemoveRequest)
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
            } else {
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
