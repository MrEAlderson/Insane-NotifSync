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
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.network.ConnectionStatus
import de.marcely.notifsyncer.network.P2pSyncEngine
import de.marcely.notifsyncer.security.SecurityManager
import de.marcely.notifsyncer.ui.MainViewModel

@Composable
fun DevicesScreen(devices: List<SecurityManager.DeviceInfo>, connectedPeers: Set<String>, viewModel: MainViewModel) {
    val refreshingDeviceIds by viewModel.refreshingDeviceIds.collectAsStateWithLifecycle()
    val isSearchingDevices by viewModel.isSearchingDevices.collectAsStateWithLifecycle()
    val deviceSearch by viewModel.deviceSearch.collectAsStateWithLifecycle()
    val isPairingDialogOpen by viewModel.isPairingDialogOpen.collectAsStateWithLifecycle()
    val discoveredPairingPeers by viewModel.discoveredPairingPeers.collectAsStateWithLifecycle()
    val connectionStatus by viewModel.connectionStatus.collectAsStateWithLifecycle()
    val isNetworkConnected by viewModel.isNetworkConnected.collectAsStateWithLifecycle()
    val localIpAddress by viewModel.localIpAddress.collectAsStateWithLifecycle()
    var deviceToRemove by remember { mutableStateOf<SecurityManager.DeviceInfo?>(null) }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        // Inlined Authorized Devices header and "Pair Device" button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.devices_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            )

            Button(
                onClick = { viewModel.openPairingDialog() },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.height(36.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.devices_pair), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (!isNetworkConnected) {
            // Some devices (head units in particular) don't report every network change: while
            // the warning shows, look again every few seconds. Stops as soon as it's gone.
            LaunchedEffect(Unit) {
                while (true) {
                    kotlinx.coroutines.delay(3_000)
                    viewModel.recheckNetwork()
                }
            }
            NetworkNotConnectedBanner()
            Spacer(modifier = Modifier.height(8.dp))
        }

        // Connect All button (Auto revealed/hidden: visible only when devices are added and not all connected)
        val allConnected = devices.isNotEmpty() && devices.all { connectedPeers.contains(it.id) }
        val allConnectingOrConnected = devices.isNotEmpty() && devices.all { connectedPeers.contains(it.id) || refreshingDeviceIds.contains(it.id) }

        if (devices.isNotEmpty() && !allConnected) {
            Button(
                onClick = { viewModel.connectAll() },
                enabled = !allConnectingOrConnected && !isSearchingDevices,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 2.dp)
            ) {
                if (isSearchingDevices) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (isSearchingDevices) stringResource(R.string.devices_connecting) else stringResource(R.string.devices_connect_all), style = MaterialTheme.typography.labelLarge)
            }
            if (isSearchingDevices) {
                Spacer(modifier = Modifier.height(6.dp))
                SearchingHint(search = deviceSearch, onCancel = { viewModel.cancelConnecting() })
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        if (devices.isEmpty()) {
            PairingHelpCard()
        }

        val currentStatus = connectionStatus
        if (currentStatus is ConnectionStatus.Error) {
            NetworkErrorBanner(
                errorMessage = currentStatus.message,
                onRetry = { viewModel.retryConnection() }
            )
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
            localIpAddress = localIpAddress,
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
private fun LocalIpCard(ipAddress: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Default.Wifi,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.devices_your_ip) + " ",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = ipAddress,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun NetworkErrorBanner(errorMessage: String, onRetry: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = stringResource(R.string.devices_error_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onRetry,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.devices_retry))
            }
        }
    }
}

/** Shown while devices are being searched for, with the time left (if it ends) and a way to stop it. */
@Composable
private fun SearchingHint(search: P2pSyncEngine.SearchState?, onCancel: () -> Unit) {
    // Ticks once a second while shown; a new search restarts it.
    val now by produceState(System.currentTimeMillis(), search) {
        while (true) {
            value = System.currentTimeMillis()
            kotlinx.coroutines.delay(1_000)
        }
    }
    val secondsLeft = search?.maxSeconds?.let { (it - (now - search.startedAt) / 1000).coerceAtLeast(0) }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.WifiFind,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (secondsLeft != null && secondsLeft > 0) {
                    stringResource(R.string.devices_searching_left, "%d:%02d".format(secondsLeft / 60, secondsLeft % 60))
                } else {
                    stringResource(R.string.devices_searching)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.cancel))
            }
        }
    }
}

@Composable
private fun NetworkNotConnectedBanner() {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.WifiOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(
                    text = stringResource(R.string.devices_no_network),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.devices_no_network_text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }
    }
}

@Composable
private fun PairingDiscoveryDialog(
    discoveredPeers: List<P2pSyncEngine.PairingPeer>,
    connectionStatus: ConnectionStatus,
    localIpAddress: String,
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
                Text(stringResource(R.string.pairing_title))
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(min = 280.dp, max = 450.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                LocalIpCard(ipAddress = localIpAddress)

                val currentStatus = connectionStatus
                if (currentStatus is ConnectionStatus.Error) {
                    NetworkErrorBanner(
                        errorMessage = currentStatus.message,
                        onRetry = { viewModel.retryConnection() }
                    )
                } else if (isSuccess) {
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
                    Text(stringResource(R.string.pairing_success), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(stringResource(R.string.pairing_success_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (connectionStatus is ConnectionStatus.Handshaking && !connectionStatus.isAuthorized) {
                    if (connectionStatus.pin != null) {
                        Text(stringResource(R.string.pairing_verify_code), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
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
                        Text(stringResource(R.string.pairing_device, connectionStatus.peer), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.height(16.dp))
                        CircularProgressIndicator(modifier = Modifier.size(36.dp), strokeWidth = 3.dp)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(stringResource(R.string.pairing_securing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Spacer(modifier = Modifier.height(24.dp))
                        CircularProgressIndicator(modifier = Modifier.size(36.dp), strokeWidth = 3.dp)
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(stringResource(R.string.pairing_connecting_to, connectionStatus.peer), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(stringResource(R.string.pairing_waiting), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (connectionStatus is ConnectionStatus.PairingRequested) {
                    Text(stringResource(R.string.pairing_verify_code), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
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
                    Text(stringResource(R.string.pairing_device, connectionStatus.request.deviceName), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.height(20.dp))
                    Button(
                        onClick = { viewModel.acceptPairing(connectionStatus.request) },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.pairing_accept))
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(stringResource(R.string.pairing_searching), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.pairing_both_sides),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    if (discoveredPeers.isEmpty()) {
                        Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.outlineVariant)
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(stringResource(R.string.pairing_none_found), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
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
                                                Text(stringResource(R.string.pairing_pair))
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
                    Text(stringResource(R.string.done))
                }
            } else {
                // Empty or handled in dismissButton
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (isSuccess) stringResource(R.string.close) else stringResource(R.string.cancel))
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
                Text(stringResource(R.string.pairing_help_title), style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            
            val steps = listOf(
                stringResource(R.string.pairing_help_1),
                stringResource(R.string.pairing_help_2),
                stringResource(R.string.pairing_help_3),
                stringResource(R.string.pairing_help_4)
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
                        text = if (isConnected) "● " + stringResource(R.string.device_connected) else "○ " + stringResource(R.string.device_disconnected),
                        color = if (isConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 4.dp)) {
                    SyncDirectionIcon(
                        active = device.isSyncEnabled, 
                        icon = Icons.AutoMirrored.Filled.Send, 
                        label = stringResource(R.string.device_sending)
                    )
                    SyncDirectionIcon(
                        active = device.isPeerSyncEnabled, 
                        icon = Icons.AutoMirrored.Filled.Input, 
                        label = stringResource(R.string.device_receiving)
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
            maxLines = 1,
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
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.device_reconnect))
                }
            }
        } else {
            IconButton(onClick = { viewModel.disconnect() }) {
                Icon(Icons.Default.LinkOff, contentDescription = stringResource(R.string.device_close_connection), tint = MaterialTheme.colorScheme.error)
            }
        }
        IconButton(onClick = { onRemoveRequest(device) }) {
            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.device_remove))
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
        contentDescription = stringResource(R.string.device_refreshing), 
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
        title = { Text(stringResource(R.string.device_remove_title)) },
        text = { Text(stringResource(R.string.device_remove_text, device.name)) },
        confirmButton = {
            Button(
                onClick = { 
                    viewModel.removeDevice(device.id)
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.device_remove)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
