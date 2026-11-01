package de.marcely.notifsyncer.ui.components

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import java.util.Locale
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import de.marcely.notifsyncer.overlay.NotificationOverlayService
import de.marcely.notifsyncer.overlay.OverlayTypeFilter
import de.marcely.notifsyncer.overlay.OverlayPanelPosition
import de.marcely.notifsyncer.overlay.FloatingIconForm
import de.marcely.notifsyncer.overlay.OverlayPanelSize
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.ui.MainViewModel

@Composable
fun SettingsScreen(autoMode: SettingsManager.AutoStartMode, ssidWhitelist: Set<String>, viewModel: MainViewModel) {
    val showNotification by viewModel.showPersistentNotification.collectAsState()
    val appTheme by viewModel.appTheme.collectAsState()
    val swipeSyncEnabled by viewModel.swipeSyncEnabled.collectAsState()
    val isStealthActive by viewModel.isStealthModeActive.collectAsState()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 32.dp)
    ) {
        item {
            SettingsHeader("General")
            
            SettingsSwitchItem(
                title = "Status Notification",
                description = "Show persistent notification while syncing",
                icon = Icons.Default.Notifications,
                checked = showNotification,
                onCheckedChange = { viewModel.setShowPersistentNotification(it) }
            )

            SettingsSwitchItem(
                title = "Swipe Sync",
                description = "Swiping a mirrored notification here removes it from the source device.",
                icon = Icons.Default.Sync,
                checked = swipeSyncEnabled,
                onCheckedChange = { viewModel.setSwipeSyncEnabled(it) }
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            SettingsHeader("Notification Overlay (Android Auto)")
            
            OverlaySettingsUI(viewModel = viewModel)

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            SettingsHeader("Privileged Features")

            SettingsActionItem(
                title = "High Stealth Mode",
                description = if (isStealthActive) "Enabled (Masking active)"
                else "Remove 'via NotifSyncer' text (Requires LSposed module)",
                icon = Icons.Default.Security,
                action = {
                    Switch(
                        checked = isStealthActive,
                        onCheckedChange = { viewModel.toggleStealthMode() }
                    )
                },
                onClick = { viewModel.toggleStealthMode() }
            )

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
                SettingsManager.AutoStartMode.MANUAL -> "Manual"
                SettingsManager.AutoStartMode.WIFI_WHITELIST -> "Wi-Fi Whitelist"
                SettingsManager.AutoStartMode.HOTSPOT_WHITELIST -> "Hotspot Detection"
            }
            val desc = when (mode) {
                SettingsManager.AutoStartMode.MANUAL -> "Start and stop syncing manually"
                SettingsManager.AutoStartMode.WIFI_WHITELIST -> "Automatically start on specific networks"
                SettingsManager.AutoStartMode.HOTSPOT_WHITELIST -> "Automatically start when hotspot is active"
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
                    WifiWhitelistUI(ssidWhitelist, viewModel)
                }
                
                if (autoMode == SettingsManager.AutoStartMode.HOTSPOT_WHITELIST) {
                    HotspotSettingsUI()
                }
            }
        }
    }
}

@Composable
private fun SettingsHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
private fun SettingsSwitchItem(
    title: String,
    description: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    ListItem(
        headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
        supportingContent = { Text(description) },
        leadingContent = { Icon(icon, contentDescription = null) },
        trailingContent = {
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        },
        modifier = Modifier.clickable { onCheckedChange(!checked) }
    )
}

@Composable
private fun SettingsActionItem(
    title: String,
    description: String,
    icon: ImageVector,
    action: @Composable () -> Unit = {},
    statusIcon: ImageVector? = null,
    onClick: () -> Unit
) {
    ListItem(
        headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
        supportingContent = { Text(description) },
        leadingContent = { Icon(icon, contentDescription = null) },
        trailingContent = {
            if (statusIcon != null) {
                Icon(statusIcon, contentDescription = "Active", tint = MaterialTheme.colorScheme.primary)
            } else {
                action()
            }
        },
        modifier = Modifier.clickable(onClick = onClick)
    )
}

@Composable
private fun ThemeSelector(currentTheme: SettingsManager.AppTheme, viewModel: MainViewModel) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SettingsManager.AppTheme.entries.forEach { theme ->
            val label = when (theme) {
                SettingsManager.AppTheme.SYSTEM -> "System"
                SettingsManager.AppTheme.LIGHT -> "Light"
                SettingsManager.AppTheme.DARK -> "Dark"
            }
            FilterChip(
                selected = currentTheme == theme,
                onClick = { viewModel.setAppTheme(theme) },
                label = { Text(label) }
            )
        }
    }
}

@Composable
private fun WifiWhitelistUI(ssidWhitelist: Set<String>, viewModel: MainViewModel) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Approved Networks", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            
            val currentSsid = viewModel.getCurrentSsid()
            if ((currentSsid != null) && !ssidWhitelist.contains(currentSsid)) {
                Button(
                    onClick = { viewModel.addSsid(currentSsid) },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Add current: $currentSsid")
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            var newSsid by remember { mutableStateOf("") }
            OutlinedTextField(
                value = newSsid,
                onValueChange = { newSsid = it },
                label = { Text("Network Name (SSID)") },
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    IconButton(onClick = { if (newSsid.isNotBlank()) viewModel.addSsid(newSsid); newSsid = "" }) {
                        Icon(Icons.Default.Add, contentDescription = "Add")
                    }
                }
            )
            
            Spacer(modifier = Modifier.height(8.dp))

            ssidWhitelist.forEach { ssid ->
                ListItem(
                    headlineContent = { Text(ssid) },
                    trailingContent = {
                        IconButton(onClick = { viewModel.removeSsid(ssid) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error)
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
                )
            }
        }
    }
}

@Composable
private fun HotspotSettingsUI() {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Hotspot Auto-Start", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                "Sync starts automatically when Hotspot is active and a whitelisted device connects. Manage trusted devices in the 'Devices' tab.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun OverlaySettingsUI(viewModel: MainViewModel) {
    val context = LocalContext.current
    val overlayEnabled by viewModel.overlayEnabled.collectAsState()
    val overlayIncludeLocalDevice by viewModel.overlayIncludeLocalDevice.collectAsState()
    val overlayTypeFilter by viewModel.overlayTypeFilter.collectAsState()
    val overlayIconSizeDp by viewModel.overlayIconSizeDp.collectAsState()
    val overlayPanelPosition by viewModel.overlayPanelPosition.collectAsState()
    val overlayPanelSizePercent by viewModel.overlayPanelSizePercent.collectAsState()
    val overlayPanelMarginDp by viewModel.overlayPanelMarginDp.collectAsState()
    val overlayIconBgColorHex by viewModel.overlayIconBgColorHex.collectAsState()
    val overlayIconOpacity by viewModel.overlayIconOpacity.collectAsState()
    val overlayIconForm by viewModel.overlayIconForm.collectAsState()
    val overlaySwipeToCloseEnabled by viewModel.overlaySwipeToCloseEnabled.collectAsState()
    val overlayDismissOnlyInOverlay by viewModel.overlayDismissOnlyInOverlay.collectAsState()
    val overlaySimpleNotificationCenter by viewModel.overlaySimpleNotificationCenter.collectAsState()
    val overlayReplaceTextWithVoice by viewModel.overlayReplaceTextWithVoice.collectAsState()
    val overlaySpeechLanguages by viewModel.overlaySpeechLanguages.collectAsState()

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        // Toggle Switch
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    val newState = !overlayEnabled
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
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Enable Overlay", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Show draggable Android Auto notification floating icon across all apps",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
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
        }

        if (overlayEnabled) {
            Spacer(modifier = Modifier.height(12.dp))

            // 1. Include Local Device Notifications Checkbox
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        val newState = !overlayIncludeLocalDevice
                        viewModel.setOverlayIncludeLocalDevice(newState)
                        if (newState) {
                            val listeners = androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context)
                            if (!listeners.contains(context.packageName)) {
                                Toast.makeText(context, "Please grant Notification Access permission to show local notifications", Toast.LENGTH_LONG).show()
                                try {
                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                } catch (_: Exception) {}
                            }
                        }
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Include Notifications From This Device", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Show local notifications in addition to remote notifications (remote notifications are always included)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = overlayIncludeLocalDevice,
                    onCheckedChange = { newState ->
                        viewModel.setOverlayIncludeLocalDevice(newState)
                        if (newState) {
                            val listeners = androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context)
                            if (!listeners.contains(context.packageName)) {
                                Toast.makeText(context, "Please grant Notification Access permission to show local notifications", Toast.LENGTH_LONG).show()
                                try {
                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                } catch (_: Exception) {}
                            }
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 2. Notification Type Filter Selector
            Text("Notification Types", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OverlayTypeFilter.entries.forEach { filter ->
                    val label = when (filter) {
                        OverlayTypeFilter.ALL -> "All Types"
                        OverlayTypeFilter.MESSAGES_SOCIAL_ONLY -> "Messages / Social Media Only"
                    }
                    FilterChip(
                        selected = overlayTypeFilter == filter,
                        onClick = { viewModel.setOverlayTypeFilter(filter) },
                        label = { Text(label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Floating Icon Size Slider (up to 200 dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Floating Icon Size", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text("${overlayIconSizeDp} dp", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = overlayIconSizeDp.toFloat(),
                onValueChange = { viewModel.setOverlayIconSizeDp(it.toInt()) },
                valueRange = 36f..200f,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Panel Position Selector
            Text("Overlay Position", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OverlayPanelPosition.entries.forEach { pos ->
                    val label = when (pos) {
                        OverlayPanelPosition.BOTTOM_RIGHT -> "Bottom-Right"
                        OverlayPanelPosition.BOTTOM_LEFT -> "Bottom-Left"
                        OverlayPanelPosition.TOP_RIGHT -> "Top-Right"
                        OverlayPanelPosition.TOP_LEFT -> "Top-Left"
                    }
                    FilterChip(
                        selected = overlayPanelPosition == pos,
                        onClick = { viewModel.setOverlayPanelPosition(pos) },
                        label = { Text(label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Notification Center Size % Slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Notification Center Size", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text("$overlayPanelSizePercent %", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = overlayPanelSizePercent.toFloat(),
                onValueChange = { viewModel.setOverlayPanelSizePercent(it.toInt()) },
                valueRange = 40f..100f,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Screen-Corner Margin Slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Corner Margin", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text("${overlayPanelMarginDp} dp", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = overlayPanelMarginDp.toFloat(),
                onValueChange = { viewModel.setOverlayPanelMarginDp(it.toInt()) },
                valueRange = 0f..48f,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Full Color Picker Dialog Trigger
            var showColorPicker by remember { mutableStateOf(false) }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Floating Icon Background Color", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { showColorPicker = true }
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(
                                try {
                                    Color(android.graphics.Color.parseColor(overlayIconBgColorHex))
                                } catch (_: Exception) {
                                    Color(0xFF1C1E26)
                                }
                            )
                            .border(1.dp, Color.White, CircleShape)
                    )
                    Text("Select Color", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                }
            }

            if (showColorPicker) {
                FullColorPickerDialog(
                    initialColorHex = overlayIconBgColorHex,
                    onColorSelected = { viewModel.setOverlayIconBgColorHex(it) },
                    onDismiss = { showColorPicker = false }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Icon Opacity Slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Floating Icon Opacity", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text("${(overlayIconOpacity * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = overlayIconOpacity,
                onValueChange = { viewModel.setOverlayIconOpacity(it) },
                valueRange = 0.2f..1.0f,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Floating Icon Form Selector (Circle vs Square)
            Text("Floating Icon Form", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                FloatingIconForm.entries.forEach { form ->
                    val label = when (form) {
                        FloatingIconForm.CIRCLE -> "Circle"
                        FloatingIconForm.SQUARE -> "Square"
                    }
                    FilterChip(
                        selected = overlayIconForm == form,
                        onClick = { viewModel.setOverlayIconForm(form) },
                        label = { Text(label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Swipe to Close Toggle Switch
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.setOverlaySwipeToCloseEnabled(!overlaySwipeToCloseEnabled) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Swipe to Close Notification Center", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Swipe in any direction to close the notification center",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = overlaySwipeToCloseEnabled,
                    onCheckedChange = { viewModel.setOverlaySwipeToCloseEnabled(it) }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Dismiss Only in Overlay Toggle Switch
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.setOverlayDismissOnlyInOverlay(!overlayDismissOnlyInOverlay) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Only Dismiss In Notification Center", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "When dismissing a notification in the overlay, keep it in the Android notification bar / remote device",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = overlayDismissOnlyInOverlay,
                    onCheckedChange = { viewModel.setOverlayDismissOnlyInOverlay(it) }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Keep Notification Center Simple Toggle Switch
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.setOverlaySimpleNotificationCenter(!overlaySimpleNotificationCenter) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Keep Notification Center Simple", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Removes header title/icon/count, notification tags, dismiss buttons, and non-reply actions",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = overlaySimpleNotificationCenter,
                    onCheckedChange = { viewModel.setOverlaySimpleNotificationCenter(it) }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Replace Text Message With Voice Toggle Switch
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.setOverlayReplaceTextWithVoice(!overlayReplaceTextWithVoice) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Replace Text Message With Voice", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Use Android Auto-like voice assistant with Google Gemini voice prompts to reply via speech",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = overlayReplaceTextWithVoice,
                    onCheckedChange = { viewModel.setOverlayReplaceTextWithVoice(it) }
                )
            }

            if (overlayReplaceTextWithVoice) {
                Spacer(modifier = Modifier.height(12.dp))

                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text("Speech Recognition Languages", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Select languages for voice recognition. If none selected, device default is used.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF2E241E)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(imageVector = Icons.Default.Info, contentDescription = null, tint = Color(0xFFFFB74D), modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "If recognition fails or falls back to text, ensure the corresponding offline speech pack is downloaded in your device settings (Google App -> Voice -> Languages).",
                                color = Color(0xFFFFCC80),
                                fontSize = 11.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    val context = LocalContext.current
                    var installedLanguages by remember { mutableStateOf(setOf("")) }

                    LaunchedEffect(context) {
                        checkInstalledSpeechLanguages(context) { set ->
                            installedLanguages = set
                        }
                    }

                    speechLanguages.forEach { (label, code) ->
                        val isSelected = overlaySpeechLanguages.contains(code)
                        val codeTag = code.lowercase()
                        val codeLang = if (codeTag.contains("-")) codeTag.substringBefore("-") else codeTag
                        val isInstalled = codeTag.isEmpty() || installedLanguages.contains(codeTag) || installedLanguages.contains(codeLang)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val updated = overlaySpeechLanguages.toMutableSet()
                                    if (isSelected) updated.remove(code) else updated.add(code)
                                    viewModel.setOverlaySpeechLanguages(updated)
                                }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        val updated = overlaySpeechLanguages.toMutableSet()
                                        if (checked) updated.add(code) else updated.remove(code)
                                        viewModel.setOverlaySpeechLanguages(updated)
                                    }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(label, color = Color.White, fontSize = 13.sp)
                                    if (!isInstalled && code.isNotEmpty()) {
                                        Text("Not Installed", color = Color(0xFF8D99AE), fontSize = 10.sp)
                                    }
                                }
                            }
                            Icon(
                                imageVector = Icons.Default.DownloadDone,
                                contentDescription = if (isInstalled) "Installed" else "Not installed",
                                tint = if (isInstalled) Color(0xFF4CAF50) else Color(0xFF555B6E),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private val speechLanguages = listOf(
    Pair("Device Default (Auto)", ""),
    Pair("English (US)", "en-US"),
    Pair("English (UK)", "en-GB"),
    Pair("German (DE)", "de-DE"),
    Pair("French (FR)", "fr-FR"),
    Pair("Spanish (ES)", "es-ES"),
    Pair("Italian (IT)", "it-IT"),
    Pair("Portuguese (PT)", "pt-BR"),
    Pair("Dutch (NL)", "nl-NL"),
    Pair("Russian (RU)", "ru-RU"),
    Pair("Chinese (Simplified)", "zh-CN"),
    Pair("Japanese (JP)", "ja-JP")
)

@Composable
private fun FullColorPickerDialog(
    initialColorHex: String,
    onColorSelected: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val parsedColor = try {
        android.graphics.Color.parseColor(initialColorHex)
    } catch (_: Exception) {
        android.graphics.Color.parseColor("#1C1E26")
    }

    var red by remember { mutableStateOf(android.graphics.Color.red(parsedColor).toFloat()) }
    var green by remember { mutableStateOf(android.graphics.Color.green(parsedColor).toFloat()) }
    var blue by remember { mutableStateOf(android.graphics.Color.blue(parsedColor).toFloat()) }

    val currentColor = Color(red.toInt(), green.toInt(), blue.toInt())
    val hexCode = String.format("#%02X%02X%02X", red.toInt(), green.toInt(), blue.toInt())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Full Color Picker") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(currentColor)
                        .border(1.5.dp, Color.White, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(hexCode, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text("Red: ${red.toInt()}", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Slider(value = red, onValueChange = { red = it }, valueRange = 0f..255f)

                Text("Green: ${green.toInt()}", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Slider(value = green, onValueChange = { green = it }, valueRange = 0f..255f)

                Text("Blue: ${blue.toInt()}", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Slider(value = blue, onValueChange = { blue = it }, valueRange = 0f..255f)
            }
        },
        confirmButton = {
            Button(onClick = {
                onColorSelected(hexCode)
                onDismiss()
            }) {
                Text("Select")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private fun checkInstalledSpeechLanguages(context: Context, onResult: (Set<String>) -> Unit) {
    val installed = mutableSetOf("")

    val defaultLocale = Locale.getDefault()
    installed.add(defaultLocale.toLanguageTag().lowercase())
    installed.add(defaultLocale.language.lowercase())

    val localeList = context.resources.configuration.locales
    for (i in 0 until localeList.size()) {
        val loc = localeList.get(i)
        installed.add(loc.toLanguageTag().lowercase())
        installed.add(loc.language.lowercase())
    }

    try {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.enabledInputMethodList?.forEach { ime ->
            val subtypes = imm.getEnabledInputMethodSubtypeList(ime, true)
            subtypes.forEach { subtype ->
                if (subtype.mode == "voice" || ime.id.contains("voice", ignoreCase = true) || ime.id.contains("google", ignoreCase = true)) {
                    val tagStr = subtype.languageTag
                    if (tagStr.isNotBlank()) {
                        val tag = tagStr.replace('_', '-').lowercase()
                        installed.add(tag)
                        installed.add(Locale.forLanguageTag(tag).language.lowercase())
                    }
                }
            }
        }
    } catch (_: Exception) {}

    try {
        Locale.getAvailableLocales().forEach { loc ->
            val tag = loc.toLanguageTag().lowercase()
            if (tag.isNotBlank()) {
                installed.add(tag)
                installed.add(loc.language.lowercase())
            }
        }
    } catch (_: Exception) {}

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && SpeechRecognizer.isRecognitionAvailable(context)) {
        try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            recognizer.checkRecognitionSupport(
                intent,
                context.mainExecutor,
                object : RecognitionSupportCallback {
                    override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                        recognitionSupport.installedOnDeviceLanguages.forEach { tag ->
                            if (tag.isNotBlank()) {
                                val t = tag.replace('_', '-').lowercase()
                                installed.add(t)
                                installed.add(Locale.forLanguageTag(t).language.lowercase())
                            }
                        }
                        recognitionSupport.supportedOnDeviceLanguages.forEach { tag ->
                            if (tag.isNotBlank()) {
                                val t = tag.replace('_', '-').lowercase()
                                installed.add(t)
                                installed.add(Locale.forLanguageTag(t).language.lowercase())
                            }
                        }
                        try { recognizer.destroy() } catch (_: Exception) {}
                        onResult(installed)
                    }

                    override fun onError(error: Int) {
                        try { recognizer.destroy() } catch (_: Exception) {}
                        queryBroadcastReceiversFallback(context, installed, onResult)
                    }
                }
            )
            return
        } catch (_: Exception) {
            queryBroadcastReceiversFallback(context, installed, onResult)
            return
        }
    }

    queryBroadcastReceiversFallback(context, installed, onResult)
}

private fun queryBroadcastReceiversFallback(context: Context, installed: MutableSet<String>, onResult: (Set<String>) -> Unit) {
    val intent = Intent(RecognizerIntent.ACTION_GET_LANGUAGE_DETAILS).apply {
        setPackage("com.google.android.googlequicksearchbox")
    }
    try {
        context.sendOrderedBroadcast(intent, null, object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                val extras = getResultExtras(true)
                if (extras != null) {
                    val supportedLangs = extras.getStringArrayList(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES)
                    supportedLangs?.forEach { lang ->
                        if (!lang.isNullOrBlank()) {
                            val tag = lang.replace('_', '-').lowercase()
                            installed.add(tag)
                            installed.add(Locale.forLanguageTag(tag).language.lowercase())
                        }
                    }
                    val pref = extras.getString(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE)
                    if (!pref.isNullOrBlank()) {
                        val tag = pref.replace('_', '-').lowercase()
                        installed.add(tag)
                        installed.add(Locale.forLanguageTag(tag).language.lowercase())
                    }
                }
                onResult(installed)
            }
        }, null, Activity.RESULT_OK, null, null)
    } catch (_: Exception) {
        onResult(installed)
    }
}

