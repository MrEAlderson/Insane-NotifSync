package de.marcely.notifsyncer.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.SyncEvent
import de.marcely.notifsyncer.network.ConnectionStatus
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.ui.components.*

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val appListViewModel: AppListViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val appTheme by viewModel.appTheme.collectAsState()
            val isDarkTheme = when (appTheme) {
                SettingsManager.AppTheme.SYSTEM -> isSystemInDarkTheme()
                SettingsManager.AppTheme.DARK -> true
                SettingsManager.AppTheme.LIGHT -> false
            }

            MaterialTheme(colorScheme = if (isDarkTheme) darkColorScheme() else lightColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    PermissionWrapper(viewModel) {
                        MainScreen(
                            viewModel = viewModel,
                            appListViewModel = appListViewModel,
                            onOpenSettings = {
                                try {
                                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                } catch (_: Exception) {
                                    Toast.makeText(this, "Could not open Notification Listener Settings", Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: MainViewModel, appListViewModel: AppListViewModel, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val status by viewModel.connectionStatus.collectAsState()
    val events by viewModel.events.collectAsState()
    val devices by viewModel.authorizedDevices.collectAsState()
    val connectedPeers by viewModel.connectedPeers.collectAsState()
    val autoMode by viewModel.autoStartMode.collectAsState()
    val ssidWhitelist by viewModel.ssidWhitelist.collectAsState()
    val appWhitelist by viewModel.appWhitelist.collectAsState()
    val pendingRoleChange by viewModel.pendingRoleChange.collectAsState()
    
    var selectedTab by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        viewModel.uiFeedback.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Insane NotifSyncer") }) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 }, icon = { Icon(Icons.Default.Home, contentDescription = null) }, label = { Text("Home") })
                NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1 }, icon = { Icon(Icons.Default.Devices, contentDescription = null) }, label = { Text("Devices") })
                NavigationBarItem(selected = selectedTab == 2, onClick = { selectedTab = 2 }, icon = { Icon(Icons.Default.Apps, contentDescription = null) }, label = { Text("Apps") })
                NavigationBarItem(selected = selectedTab == 3, onClick = { selectedTab = 3 }, icon = { Icon(Icons.Default.Settings, contentDescription = null) }, label = { Text("Settings") })
            }
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize().padding(16.dp)) {
            when (selectedTab) {
                0 -> HomeScreen(status, events, viewModel, onOpenSettings)
                1 -> DevicesScreen(devices, connectedPeers, viewModel)
                2 -> AppWhitelistScreen(appWhitelist, viewModel, appListViewModel)
                3 -> SettingsScreen(autoMode, ssidWhitelist, viewModel)
            }
        }

        if (status is ConnectionStatus.PairingRequested) {
            PairingRequestDialog(status as ConnectionStatus.PairingRequested, viewModel)
        }

        if (pendingRoleChange != null) {
            RoleChangeWarningDialog(viewModel)
        }
    }
}

@Composable
private fun PairingRequestDialog(s: ConnectionStatus.PairingRequested, viewModel: MainViewModel) {
    AlertDialog(
        onDismissRequest = { viewModel.declinePairing() },
        title = { Text("Secure Pairing Request") },
        text = { 
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text("Verify this code on BOTH devices:", style = MaterialTheme.typography.labelSmall)
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = s.pin,
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.primary,
                    letterSpacing = 8.sp
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text("Device: ${s.request.deviceName}", style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Text("Only accept if the codes match exactly.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(
                onClick = { viewModel.acceptPairing(s.request) },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            ) { Text("Accept & Pair") }
        },
        dismissButton = {
            TextButton(
                onClick = { viewModel.declinePairing() },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Decline") }
        },
    )
}

@Composable
private fun RoleChangeWarningDialog(viewModel: MainViewModel) {
    AlertDialog(
        onDismissRequest = { viewModel.cancelRoleChange() },
        title = { Text("Clear All Devices?") },
        text = { Text("Switching between Server and Client mode will remove all currently paired devices. Are you sure you want to proceed?") },
        confirmButton = {
            Button(
                onClick = { viewModel.confirmRoleChange() },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text("Switch & Clear") }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.cancelRoleChange() }) { Text("Cancel") }
        }
    )
}
