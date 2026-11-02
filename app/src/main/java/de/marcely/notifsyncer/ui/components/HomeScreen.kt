package de.marcely.notifsyncer.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.SyncEvent
import de.marcely.notifsyncer.network.ConnectionStatus
import de.marcely.notifsyncer.network.toDisplayString
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.ui.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(status: ConnectionStatus, events: List<SyncEvent>, viewModel: MainViewModel, onOpenSettings: () -> Unit) {
    val selectedRole by viewModel.selectedRole.collectAsState()
    val notificationGranted by viewModel.isNotificationAccessGranted.collectAsState()
    val locationGranted by viewModel.isLocationPermissionGranted.collectAsState()
    val authorizedDevices by viewModel.authorizedDevices.collectAsState()
    val allPermissionsGranted = notificationGranted && locationGranted

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        if ((status is ConnectionStatus.Scanning) || ((status is ConnectionStatus.Handshaking) && status.isAuthorized)) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(modifier = Modifier.height(8.dp))
        }

        Text(text = "Status: ${status.toDisplayString()}", style = MaterialTheme.typography.titleMedium)

        Spacer(modifier = Modifier.height(16.dp))

        SingleChoiceSegmentedButtonRow {
            SegmentedButton(
                selected = selectedRole == SettingsManager.Role.SERVER,
                onClick = { viewModel.setSelectedRole(SettingsManager.Role.SERVER) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            ) {
                Text("Server")
            }
            SegmentedButton(
                selected = selectedRole == SettingsManager.Role.CLIENT,
                onClick = { viewModel.setSelectedRole(SettingsManager.Role.CLIENT) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            ) {
                Text("Client")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = if (selectedRole == SettingsManager.Role.SERVER)
                "Server mode: This device will BROADCAST its presence for discovery. Both devices will sync notifications bi-directionally."
                else "Client mode: This device will SCAN for servers. Both devices will sync notifications bi-directionally.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(16.dp))

        if ((status is ConnectionStatus.Idle) && allPermissionsGranted) {
            if (selectedRole == SettingsManager.Role.SERVER) {
                Button(onClick = { viewModel.startServer() }) { Text("Start Server") }
            } else {
                if (authorizedDevices.isEmpty()) {
                    Button(onClick = { viewModel.startDiscovery() }) { Text("Pair with a new server") }
                } else {
                    Button(onClick = { viewModel.startDiscovery() }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Connect to Server")
                    }
                }
            }
        }

        if (status is ConnectionStatus.Handshaking) {
            HandshakeUI(status, viewModel)
        }

        if ((status !is ConnectionStatus.Idle) && (status !is ConnectionStatus.Handshaking)) {
            Button(
                onClick = {
                    if (selectedRole == SettingsManager.Role.SERVER) viewModel.stopAll() else viewModel.disconnect()
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                val label = when {
                    status is ConnectionStatus.Scanning -> if (selectedRole == SettingsManager.Role.SERVER) "Stop Server" else "Stop scanning"
                    status is ConnectionStatus.Connected -> if (selectedRole == SettingsManager.Role.SERVER) "Stop Server" else "Disconnect from Server"
                    else -> "Stop pairing"
                }
                Text(label)
            }
        }

        if (!notificationGranted) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onOpenSettings) { Text("Grant Notification Access") }
        }

        if (status is ConnectionStatus.Connected) {
            EventLogUI(events, viewModel)
        }
    }
}

@Composable
private fun HandshakeUI(status: ConnectionStatus.Handshaking, viewModel: MainViewModel) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (status.pin != null) {
            Text("Verify this code on BOTH devices:", style = MaterialTheme.typography.labelSmall)
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = status.pin!!,
                style = MaterialTheme.typography.displayMedium,
                color = MaterialTheme.colorScheme.primary,
                letterSpacing = 8.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text("Device Found: ${status.peer}", style = MaterialTheme.typography.bodyMedium)
            Spacer(modifier = Modifier.height(24.dp))

            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(60.dp)) {
                CircularProgressIndicator(modifier = Modifier.matchParentSize())
            }
            Text("Waiting for confirmation...", style = MaterialTheme.typography.bodySmall)

            TextButton(onClick = { viewModel.disconnect() }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text("Cancel")
            }
        } else if (!status.isAuthorized) {
            val authorizedDevices by viewModel.authorizedDevices.collectAsState()
            val isAlreadyPaired = authorizedDevices.any { it.name == status.peer }

            if (!isAlreadyPaired) {
                Text("Device Found:", style = MaterialTheme.typography.labelSmall)
                Text(text = status.peer, style = MaterialTheme.typography.headlineMedium)
                Spacer(modifier = Modifier.height(12.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = { viewModel.initiatePairing() },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    ) {
                        Icon(Icons.Default.Link, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Pair Securely")
                    }

                    OutlinedButton(
                        onClick = { viewModel.disconnect() },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Decline")
                    }
                }
            } else {
                CircularProgressIndicator()
                Text("Connecting to known device...", style = MaterialTheme.typography.bodySmall)
            }
        } else {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(100.dp)) {
                CircularProgressIndicator(modifier = Modifier.matchParentSize())
                Text("Waiting...", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text("Establishing secure connection...", style = MaterialTheme.typography.bodySmall)

            TextButton(onClick = { viewModel.disconnect() }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text("Cancel")
            }
        }
    }
}

@Composable
private fun EventLogUI(events: List<SyncEvent>, viewModel: MainViewModel) {
    Spacer(modifier = Modifier.height(16.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Event Log:", style = MaterialTheme.typography.titleSmall)
        if (events.isNotEmpty()) {
            TextButton(onClick = { viewModel.clearLog() }) { Text("Clear") }
        }
    }

    val filteredEvents = remember(events) {
        events.filter {
            it is SyncEvent.NotificationAbsolute || it is SyncEvent.NotificationDelta || it is SyncEvent.NotificationRemoved
        }.reversed()
    }

    LazyColumn(modifier = Modifier.fillMaxWidth()) {
        if (filteredEvents.isEmpty()) {
            item {
                Text(
                    "No notification events logged yet.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(filteredEvents) { event ->
            EventItem(event, onAction = { actionIndex, text ->
                if (event is SyncEvent.NotificationAbsolute) {
                    viewModel.performAction(event.packageName, event.notificationId, actionIndex, text)
                }
            })
        }
    }
}
