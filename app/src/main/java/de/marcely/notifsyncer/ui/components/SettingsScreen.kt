package de.marcely.notifsyncer.ui.components

import android.content.Intent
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
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.overlay.NotificationOverlayService
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.utils.SystemScreens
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
import de.marcely.notifsyncer.ui.components.settings.UpdateSettingsUI
import de.marcely.notifsyncer.ui.components.settings.WifiWhitelistUI
import de.marcely.notifsyncer.update.UpdateViewModel

@Composable
fun SettingsScreen(
    autoMode: SettingsManager.AutoStartMode,
    ssidWhitelist: Set<String>,
    viewModel: MainViewModel,
    updateViewModel: UpdateViewModel,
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
    val assistantActionsNeeds = stringResource(R.string.settings_assistant_needs)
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
                                    title = stringResource(R.string.settings_show_notifications),
                                    description = stringResource(R.string.settings_show_notifications_text),
                                    icon = Icons.Default.Notifications,
                                    checked = showNotifications,
                                    onCheckedChange = { viewModel.setShowNotifications(it) }
                                )

                                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                                SettingsSwitchItem(
                                    title = stringResource(R.string.settings_status_notification),
                                    description = stringResource(R.string.settings_status_notification_text),
                                    icon = Icons.Default.Notifications,
                                    checked = showNotification,
                                    enabled = showNotifications,
                                    onCheckedChange = { viewModel.setShowPersistentNotification(it) }
                                )

                                SettingsSwitchItem(
                                    title = stringResource(R.string.settings_swipe_sync),
                                    description = stringResource(R.string.settings_swipe_sync_text),
                                    icon = Icons.Default.Notifications,
                                    checked = swipeSyncEnabled,
                                    enabled = showNotifications,
                                    onCheckedChange = { viewModel.setSwipeSyncEnabled(it) }
                                )

                                Column {
                                    SettingsActionItem(
                                        title = stringResource(R.string.settings_stealth),
                                        description = stringResource(R.string.settings_stealth_text),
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
                                        text = stringResource(R.string.settings_stealth_warning),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(start = 56.dp, end = 16.dp, bottom = 4.dp)
                                    )
                                }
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
                                    title = stringResource(R.string.settings_overlay_enable),
                                    description = stringResource(R.string.settings_overlay_enable_text),
                                    icon = Icons.Default.Layers,
                                    checked = overlayEnabled,
                                    onCheckedChange = { newState ->
                                        if (newState && !Settings.canDrawOverlays(context)) {
                                            Toast.makeText(context, R.string.overlay_permission_needed, Toast.LENGTH_LONG).show()
                                            SystemScreens.openOverlayPermission(context)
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
                                    title = stringResource(R.string.settings_destination),
                                    description = stringResource(R.string.settings_destination_text),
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
                                    title = stringResource(R.string.settings_assistant),
                                    description = if (assistantActionsAvailable) stringResource(R.string.settings_assistant_text)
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
                    SettingsHeader(stringResource(R.string.settings_features))

                    SettingsNavigationItem(
                        title = stringResource(R.string.settings_show_notifications),
                        description = stringResource(R.string.settings_show_notifications_summary),
                        icon = Icons.Default.Notifications,
                        checked = showNotifications,
                        onCheckedChange = { viewModel.setShowNotifications(it) },
                        onClick = { onOpenSubmenu(SettingsSubmenu.ShowNotifications) }
                    )

                    SettingsNavigationItem(
                        title = stringResource(R.string.settings_overlay),
                        description = stringResource(R.string.settings_overlay_summary),
                        icon = Icons.Default.Layers,
                        checked = overlayEnabled,
                        onCheckedChange = { newState ->
                            if (newState && !Settings.canDrawOverlays(context)) {
                                Toast.makeText(context, R.string.overlay_permission_needed, Toast.LENGTH_LONG).show()
                                SystemScreens.openOverlayPermission(context)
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
                        title = stringResource(R.string.settings_destination),
                        description = stringResource(R.string.settings_destination_summary),
                        icon = Icons.Default.Navigation,
                        checked = destinationSharingEnabled,
                        onCheckedChange = { viewModel.setDestinationSharingEnabled(it) },
                        onClick = { onOpenSubmenu(SettingsSubmenu.DestinationSharing) }
                    )

                    SettingsNavigationItem(
                        title = stringResource(R.string.settings_assistant),
                        description = if (assistantActionsAvailable) stringResource(R.string.settings_assistant_summary)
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
                    SettingsHeader(stringResource(R.string.settings_automation))
                }

                items(SettingsManager.AutoStartMode.entries) { mode ->
                    val label = when (mode) {
                        SettingsManager.AutoStartMode.ALWAYS -> stringResource(R.string.auto_always)
                        SettingsManager.AutoStartMode.MANUAL -> stringResource(R.string.auto_off)
                        SettingsManager.AutoStartMode.WIFI_WHITELIST -> stringResource(R.string.auto_wifi)
                        SettingsManager.AutoStartMode.HOTSPOT_WHITELIST -> stringResource(R.string.auto_hotspot)
                    }
                    val desc = when (mode) {
                        SettingsManager.AutoStartMode.ALWAYS -> stringResource(R.string.auto_always_text)
                        SettingsManager.AutoStartMode.MANUAL -> stringResource(R.string.auto_off_text)
                        SettingsManager.AutoStartMode.WIFI_WHITELIST -> stringResource(R.string.auto_wifi_text)
                        SettingsManager.AutoStartMode.HOTSPOT_WHITELIST -> stringResource(R.string.auto_hotspot_text)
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
                                    Text(stringResource(R.string.auto_stop_away), style = MaterialTheme.typography.titleSmall)
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        stringResource(
                                            if (autoMode == SettingsManager.AutoStartMode.WIFI_WHITELIST) R.string.auto_stop_away_wifi
                                            else R.string.auto_stop_away_hotspot
                                        ),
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
                        Text(stringResource(R.string.auto_search_duration), style = MaterialTheme.typography.titleSmall)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.auto_search_duration_text),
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
                                valueRange = 5f..SettingsManager.CONSTANT_SEARCH_SECONDS.toFloat(),
                                steps = 34,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Text(
                                if (maxSearchSeconds >= SettingsManager.CONSTANT_SEARCH_SECONDS) stringResource(R.string.auto_search_constantly)
                                else stringResource(R.string.duration_seconds, maxSearchSeconds.toString()),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsHeader(stringResource(R.string.settings_appearance))

                    ListItem(
                        headlineContent = { Text(stringResource(R.string.settings_theme), fontWeight = FontWeight.Medium) },
                        supportingContent = { ThemeSelector(appTheme, viewModel) },
                        leadingContent = { Icon(Icons.Default.Palette, contentDescription = null) }
                    )
                }

                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsHeader(stringResource(R.string.settings_backup))
                    BackupSettingsUI(viewModel)
                }

                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsHeader(stringResource(R.string.settings_updates))
                    UpdateSettingsUI(updateViewModel)
                }
            }
        }
    }
}
