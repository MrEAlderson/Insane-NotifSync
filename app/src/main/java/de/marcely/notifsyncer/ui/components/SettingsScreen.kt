package de.marcely.notifsyncer.ui.components

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.marcely.notifsyncer.overlay.NotificationOverlayService
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.ui.MainViewModel
import de.marcely.notifsyncer.ui.components.settings.AssistantActionsSettingsUI
import de.marcely.notifsyncer.ui.components.settings.BackupSettingsUI
import de.marcely.notifsyncer.ui.components.settings.DestinationSharingSettingsUI
import de.marcely.notifsyncer.ui.components.settings.HotspotSettingsUI
import de.marcely.notifsyncer.ui.components.settings.OverlaySettingsHub
import de.marcely.notifsyncer.ui.components.settings.OverlaySettingsPage
import de.marcely.notifsyncer.ui.components.settings.SettingsActionItem
import de.marcely.notifsyncer.ui.components.settings.SettingsHeader
import de.marcely.notifsyncer.ui.components.settings.SettingsNavigationItem
import de.marcely.notifsyncer.ui.components.settings.SettingsSubmenu
import de.marcely.notifsyncer.ui.components.settings.SettingsSwitchItem
import de.marcely.notifsyncer.ui.components.settings.ThemeSelector
import de.marcely.notifsyncer.ui.components.settings.WifiWhitelistUI

@Composable
fun SettingsScreen(
    autoMode: SettingsManager.AutoStartMode,
    ssidWhitelist: Set<String>,
    viewModel: MainViewModel,
    currentSubmenu: SettingsSubmenu?,
    onOpenSubmenu: (SettingsSubmenu) -> Unit,
) {
    val context = LocalContext.current
    val showNotification by viewModel.showPersistentNotification.collectAsStateWithLifecycle()
    val showNotifications by viewModel.showNotifications.collectAsStateWithLifecycle()
    val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
    val swipeSyncEnabled by viewModel.swipeSyncEnabled.collectAsStateWithLifecycle()
    val overlayEnabled by viewModel.overlayEnabled.collectAsStateWithLifecycle()
    val destinationSharingEnabled by viewModel.destinationSharingEnabled.collectAsStateWithLifecycle()
    val assistantActionsEnabled by viewModel.assistantActionsEnabled.collectAsStateWithLifecycle()
    val assistantActionsAvailable by viewModel.assistantActionsAvailable.collectAsStateWithLifecycle()
    // DriveBy-Auto may have been installed or removed while the app was away.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        viewModel.refreshAssistantActionsAvailability()
        onPauseOrDispose {}
    }
    val assistantActionsNeeds = "Needs DriveBy-Auto here or on a paired device"
    val maxSearchSeconds by viewModel.automationMaxSearchSeconds.collectAsStateWithLifecycle()
    val stopSearchWhenAway by viewModel.stopSearchWhenAway.collectAsStateWithLifecycle()

    AnimatedContent(
        targetState = currentSubmenu,
        transitionSpec = {
            // Opening a page slides it in from the end; going back slides it out the same way.
            val forward = (targetState?.depth ?: -1) > (initialState?.depth ?: -1)
            (slideInHorizontally { w -> if (forward) w / 4 else -w / 4 } + fadeIn())
                .togetherWith(slideOutHorizontally { w -> if (forward) -w / 4 else w / 4 } + fadeOut())
        },
        label = "settingsSubmenu",
    ) { submenu ->
        if (submenu != null) {
            Box(modifier = Modifier.fillMaxSize()) {
                when (submenu) {
                    SettingsSubmenu.ShowNotifications -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 32.dp, top = 8.dp)
                        ) {
                            item {
                                SettingsSwitchItem(
                                    title = "Show Notifications",
                                    description = "Enable or disable showing received notifications within Android's notification center.",
                                    icon = Icons.Default.Notifications,
                                    checked = showNotifications,
                                    onCheckedChange = { viewModel.setShowNotifications(it) }
                                )

                                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                                SettingsSwitchItem(
                                    title = "Status Notification",
                                    description = "Show persistent notification while syncing",
                                    icon = Icons.Default.Notifications,
                                    checked = showNotification,
                                    enabled = showNotifications,
                                    onCheckedChange = { viewModel.setShowPersistentNotification(it) }
                                )

                                SettingsSwitchItem(
                                    title = "Swipe Sync",
                                    description = "Swiping a mirrored notification here removes it from the source device.",
                                    icon = Icons.Default.Notifications,
                                    checked = swipeSyncEnabled,
                                    enabled = showNotifications,
                                    onCheckedChange = { viewModel.setSwipeSyncEnabled(it) }
                                )
                            }
                        }
                    }
                    SettingsSubmenu.NotificationsOverlay -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 32.dp, top = 8.dp)
                        ) {
                            item {
                                SettingsSwitchItem(
                                    title = "Enable Overlay",
                                    description = "Show draggable Android Auto-like notification floating bubble",
                                    icon = Icons.Default.Layers,
                                    checked = overlayEnabled,
                                    onCheckedChange = { newState ->
                                        if (newState && !Settings.canDrawOverlays(context)) {
                                            Toast.makeText(context, "Please enable 'Display over other apps' permission", Toast.LENGTH_LONG).show()
                                            val intent = Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                            context.startActivity(intent)
                                        } else {
                                            viewModel.setOverlayEnabled(newState)
                                            if (newState) {
                                                val intent = Intent(context, NotificationOverlayService::class.java)
                                                context.startService(intent)
                                            }
                                        }
                                    }
                                )

                                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                                OverlaySettingsHub(viewModel = viewModel, enabled = overlayEnabled, onOpenPage = onOpenSubmenu)
                            }
                        }
                    }
                    SettingsSubmenu.OverlayContent,
                    SettingsSubmenu.OverlayBubble,
                    SettingsSubmenu.OverlayPanel,
                    SettingsSubmenu.OverlayVoice,
                    SettingsSubmenu.OverlayAdvanced -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 32.dp, top = 8.dp)
                        ) {
                            item {
                                OverlaySettingsPage(page = submenu, viewModel = viewModel, enabled = overlayEnabled)
                            }
                        }
                    }
                    SettingsSubmenu.DestinationSharing -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 32.dp, top = 8.dp)
                        ) {
                            item {
                                SettingsSwitchItem(
                                    title = "Destination Sharing",
                                    description = "Enable or disable sharing Google Maps destinations to authorized devices.",
                                    icon = Icons.Default.Navigation,
                                    checked = destinationSharingEnabled,
                                    onCheckedChange = { viewModel.setDestinationSharingEnabled(it) }
                                )

                                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                                DestinationSharingSettingsUI(viewModel = viewModel, enabled = destinationSharingEnabled)
                            }
                        }
                    }
                    SettingsSubmenu.AssistantActions -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 32.dp, top = 8.dp)
                        ) {
                            item {
                                SettingsSwitchItem(
                                    title = "Assistant Actions",
                                    description = if (assistantActionsAvailable) "Alarms, timers and texts you ask for in the car are done on your phone."
                                    else "$assistantActionsNeeds.",
                                    icon = Icons.Default.Alarm,
                                    checked = assistantActionsEnabled && assistantActionsAvailable,
                                    enabled = assistantActionsAvailable,
                                    onCheckedChange = { viewModel.setAssistantActionsEnabled(it) }
                                )

                                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                                AssistantActionsSettingsUI(viewModel = viewModel, enabled = assistantActionsEnabled && assistantActionsAvailable)
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp)
            ) {
                item {
                    SettingsHeader("Features")

                    SettingsNavigationItem(
                        title = "Show Notifications",
                        description = "Manage notification sync and display settings",
                        icon = Icons.Default.Notifications,
                        checked = showNotifications,
                        onCheckedChange = { viewModel.setShowNotifications(it) },
                        onClick = { onOpenSubmenu(SettingsSubmenu.ShowNotifications) }
                    )

                    SettingsNavigationItem(
                        title = "Notifications Overlay",
                        description = "Floating notification overlay settings",
                        icon = Icons.Default.Layers,
                        checked = overlayEnabled,
                        onCheckedChange = { newState ->
                            if (newState && !Settings.canDrawOverlays(context)) {
                                Toast.makeText(context, "Please enable 'Display over other apps' permission", Toast.LENGTH_LONG).show()
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                                context.startActivity(intent)
                            } else {
                                viewModel.setOverlayEnabled(newState)
                                if (newState) {
                                    val intent = Intent(context, NotificationOverlayService::class.java)
                                    context.startService(intent)
                                }
                            }
                        },
                        onClick = { onOpenSubmenu(SettingsSubmenu.NotificationsOverlay) }
                    )

                    SettingsNavigationItem(
                        title = "Destination Sharing",
                        description = "Share Google Maps destinations to authorized devices",
                        icon = Icons.Default.Navigation,
                        checked = destinationSharingEnabled,
                        onCheckedChange = { viewModel.setDestinationSharingEnabled(it) },
                        onClick = { onOpenSubmenu(SettingsSubmenu.DestinationSharing) }
                    )

                    SettingsNavigationItem(
                        title = "Assistant Actions",
                        description = if (assistantActionsAvailable) "Voice alarms, timers and texts from the car, done on your phone"
                        else assistantActionsNeeds,
                        icon = Icons.Default.Alarm,
                        checked = assistantActionsEnabled && assistantActionsAvailable,
                        enabled = assistantActionsAvailable,
                        onCheckedChange = { viewModel.setAssistantActionsEnabled(it) },
                        onClick = { onOpenSubmenu(SettingsSubmenu.AssistantActions) }
                    )

                    // Experimental car apps, on the phone that has the apps. Here rather than in
                    // the overlay settings: that phone usually doesn't use the overlay.
                    /*val carAppsShare by viewModel.carAppsShareEnabled.collectAsStateWithLifecycle()
                    val carAppsImagesOnMobileData by viewModel.carAppsImagesOnMobileData.collectAsStateWithLifecycle()
                    SettingsSwitchItem(
                        title = "Share Apps & Media (Experimental)",
                        description = "Lets the connected device list this phone's Android Auto apps, see and control what plays, and browse media apps (Car Apps in its overlay)",
                        icon = Icons.Default.Apps,
                        checked = carAppsShare,
                        onCheckedChange = { viewModel.setCarAppsShareEnabled(it) }
                    )
                    if (carAppsShare) {
                        SettingsSwitchItem(
                            title = "Load Pictures Over Mobile Data",
                            description = "Album and playlist pictures for the other device may be downloaded over mobile data",
                            icon = Icons.Default.SignalCellularAlt,
                            checked = carAppsImagesOnMobileData,
                            onCheckedChange = { viewModel.setCarAppsImagesOnMobileData(it) }
                        )
                    }*/

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsHeader("Privileged Features")

                    Column {
                        SettingsActionItem(
                            title = "High Stealth Mode",
                            description = "Disabled (Currently unstable)",
                            icon = Icons.Default.Security,
                            action = {
                                Switch(
                                    checked = false,
                                    enabled = false,
                                    onCheckedChange = {}
                                )
                            },
                            onClick = {}
                        )
                        Text(
                            text = "Warning: High Stealth Mode is currently unstable and has been disabled.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(start = 56.dp, end = 16.dp, bottom = 4.dp)
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsHeader("Appearance")
                
                    ListItem(
                        headlineContent = { Text("Theme", fontWeight = FontWeight.Medium) },
                        supportingContent = { ThemeSelector(appTheme, viewModel) },
                        leadingContent = { Icon(Icons.Default.Palette, contentDescription = null) }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsHeader("Automation")
                }

                items(SettingsManager.AutoStartMode.entries) { mode ->
                    val label = when (mode) {
                        SettingsManager.AutoStartMode.ALWAYS -> "Always"
                        SettingsManager.AutoStartMode.MANUAL -> "Off"
                        SettingsManager.AutoStartMode.WIFI_WHITELIST -> "Wi-Fi Whitelist"
                        SettingsManager.AutoStartMode.HOTSPOT_WHITELIST -> "Hotspot Detection"
                    }
                    val desc = when (mode) {
                        SettingsManager.AutoStartMode.ALWAYS -> "Connect automatically on startup and whenever the network changes"
                        SettingsManager.AutoStartMode.MANUAL -> "Never search automatically, only when you connect by hand"
                        SettingsManager.AutoStartMode.WIFI_WHITELIST -> "Automatically start on specific networks"
                        SettingsManager.AutoStartMode.HOTSPOT_WHITELIST -> "Automatically start when this phone's hotspot is on"
                    }
                
                    ListItem(
                        headlineContent = { Text(label) },
                        supportingContent = { Text(desc) },
                        leadingContent = {
                            RadioButton(selected = autoMode == mode, onClick = { viewModel.setAutoStartMode(mode) })
                        },
                        modifier = Modifier.clickable { viewModel.setAutoStartMode(mode) }
                    )
                }

                item {
                    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                        if (autoMode == SettingsManager.AutoStartMode.WIFI_WHITELIST) {
                            BackgroundLocationPrompt()
                            WifiWhitelistUI(ssidWhitelist, viewModel)
                        }
                    
                        if (autoMode == SettingsManager.AutoStartMode.HOTSPOT_WHITELIST) {
                            HotspotSettingsUI(viewModel)
                        }

                        if (autoMode == SettingsManager.AutoStartMode.WIFI_WHITELIST ||
                            autoMode == SettingsManager.AutoStartMode.HOTSPOT_WHITELIST) {
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Stop searching when away", style = MaterialTheme.typography.titleSmall)
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        (if (autoMode == SettingsManager.AutoStartMode.WIFI_WHITELIST) {
                                            "No automatic searching outside your listed Wi-Fi networks."
                                        } else {
                                            "No automatic searching while this phone's hotspot is off."
                                        }) + " You can still connect by hand.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(modifier = Modifier.width(16.dp))
                                Switch(
                                    checked = stopSearchWhenAway,
                                    onCheckedChange = { viewModel.setStopSearchWhenAway(it) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        Text("Search Duration", style = MaterialTheme.typography.titleSmall)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "How long each search for your other device lasts. If it isn't found, " +
                                "the app tries again after a pause of up to 2 minutes. Longer uses more battery.\n" +
                                "Only one side needs to find the other. On a hotspot, the device that " +
                                "joined it is usually quicker.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Slider(
                                value = maxSearchSeconds.toFloat(),
                                onValueChange = { viewModel.setAutomationMaxSearchSeconds(it.toInt()) },
                                valueRange = 5f..180f,
                                steps = 34,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Text("${maxSearchSeconds}s", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsHeader("Backup")
                    BackupSettingsUI(viewModel)
                }
            }
        }
    }
}
