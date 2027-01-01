package de.marcely.notifsyncer.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.network.ConnectionStatus
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.ui.components.*
import de.marcely.notifsyncer.ui.components.settings.SettingsSubmenu
import de.marcely.notifsyncer.update.UpdateViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val appListViewModel: AppListViewModel by viewModels()
    private val updateViewModel: UpdateViewModel by viewModels { UpdateViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
            val isDarkTheme = when (appTheme) {
                SettingsManager.AppTheme.SYSTEM -> isSystemInDarkTheme()
                SettingsManager.AppTheme.DARK -> true
                SettingsManager.AppTheme.LIGHT -> false
            }

            // The window theme follows the system setting; when the in-app choice differs, the
            // status/navigation bar icons must flip too or they vanish against the background.
            SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !isDarkTheme
                    isAppearanceLightNavigationBars = !isDarkTheme
                }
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
                            updateViewModel = updateViewModel,
                            onOpenSettings = {
                                try {
                                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                } catch (_: Exception) {
                                    Toast.makeText(this, R.string.notification_settings_failed, Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    }
                    UpdateDialog(updateViewModel)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Only when the user opened the app from a launcher, not when something else brought it up.
        if (intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            updateViewModel.checkOnOpen()
        }
    }
}

private const val TAB_DEVICES = 0
private const val TAB_APPS = 1
private const val TAB_SETTINGS = 2

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    appListViewModel: AppListViewModel,
    updateViewModel: UpdateViewModel,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val status by viewModel.connectionStatus.collectAsStateWithLifecycle()
    val devices by viewModel.authorizedDevices.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val autoMode by viewModel.autoStartMode.collectAsStateWithLifecycle()
    val ssidWhitelist by viewModel.ssidWhitelist.collectAsStateWithLifecycle()
    val appWhitelist by viewModel.appWhitelist.collectAsStateWithLifecycle()

    // Saveable so rotation or process death doesn't throw the user back to the start.
    var selectedTab by rememberSaveable { mutableIntStateOf(TAB_DEVICES) }
    // Hoisted out of SettingsScreen so it survives switching tabs and drives the top bar.
    var settingsSubmenu by rememberSaveable { mutableStateOf<SettingsSubmenu?>(null) }
    val openSubmenu = settingsSubmenu.takeIf { selectedTab == TAB_SETTINGS }

    // Back walks up the hierarchy before leaving the app: settings page -> settings list ->
    // the start tab (Devices) -> exit. Dialogs handle back themselves (they dismiss).
    fun navigateUp() {
        when {
            openSubmenu != null -> settingsSubmenu = openSubmenu.parent
            selectedTab != TAB_DEVICES -> selectedTab = TAB_DEVICES
        }
    }
    BackHandler(enabled = openSubmenu != null || selectedTab != TAB_DEVICES) { navigateUp() }

    fun selectTab(tab: Int) {
        // Re-tapping the current tab returns to its top level, like most Android apps.
        if (tab == selectedTab && tab == TAB_SETTINGS) settingsSubmenu = null
        selectedTab = tab
    }

    LaunchedEffect(Unit) {
        viewModel.uiFeedback.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(openSubmenu?.title ?: R.string.app_name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (openSubmenu != null) {
                        IconButton(onClick = { navigateUp() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                        }
                    }
                },
                actions = {
                    val notificationGranted by viewModel.isNotificationAccessGranted.collectAsStateWithLifecycle()
                    if (!notificationGranted) {
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Default.Notifications, contentDescription = stringResource(R.string.grant_notification_access), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = selectedTab == TAB_DEVICES, onClick = { selectTab(TAB_DEVICES) }, icon = { Icon(Icons.Default.Devices, contentDescription = null) }, label = { Text(stringResource(R.string.tab_devices)) })
                NavigationBarItem(selected = selectedTab == TAB_APPS, onClick = { selectTab(TAB_APPS) }, icon = { Icon(Icons.Default.Apps, contentDescription = null) }, label = { Text(stringResource(R.string.tab_apps)) })
                NavigationBarItem(selected = selectedTab == TAB_SETTINGS, onClick = { selectTab(TAB_SETTINGS) }, icon = { Icon(Icons.Default.Settings, contentDescription = null) }, label = { Text(stringResource(R.string.tab_settings)) })
            }
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            when (selectedTab) {
                TAB_DEVICES -> DevicesScreen(devices, connectedPeers, viewModel)
                TAB_APPS -> AppWhitelistScreen(appWhitelist, viewModel, appListViewModel)
                TAB_SETTINGS -> SettingsScreen(
                    autoMode = autoMode,
                    ssidWhitelist = ssidWhitelist,
                    viewModel = viewModel,
                    updateViewModel = updateViewModel,
                    currentSubmenu = openSubmenu,
                    onOpenSubmenu = { settingsSubmenu = it },
                )
            }
        }

        val isPairingDialogOpen by viewModel.isPairingDialogOpen.collectAsStateWithLifecycle()
        if (!isPairingDialogOpen) {
            (status as? ConnectionStatus.PairingRequested)?.let {
                PairingRequestDialog(it, viewModel)
            }
        }
    }
}

@Composable
private fun PairingRequestDialog(s: ConnectionStatus.PairingRequested, viewModel: MainViewModel) {
    AlertDialog(
        // Back declines (an explicit choice), but a stray tap outside must not.
        onDismissRequest = { viewModel.declinePairing() },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.pairing_request_title)) },
        text = { 
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.pairing_verify_code), style = MaterialTheme.typography.labelSmall)
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = s.pin,
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.primary,
                    letterSpacing = 8.sp
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(stringResource(R.string.pairing_device, s.request.deviceName), style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Text(stringResource(R.string.pairing_only_if_match), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(
                onClick = { viewModel.acceptPairing(s.request) },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            ) { Text(stringResource(R.string.pairing_accept)) }
        },
        dismissButton = {
            TextButton(
                onClick = { viewModel.declinePairing() },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.pairing_decline)) }
        },
    )
}
