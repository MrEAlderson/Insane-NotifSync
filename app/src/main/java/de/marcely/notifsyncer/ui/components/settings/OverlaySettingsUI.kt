package de.marcely.notifsyncer.ui.components.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DoNotDisturb
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Swipe
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ViewStream
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.overlay.FloatingIconForm
import de.marcely.notifsyncer.overlay.OverlayPanelPosition
import de.marcely.notifsyncer.overlay.OverlayOtherAudioMode
import de.marcely.notifsyncer.overlay.OverlayTypeFilter
import de.marcely.notifsyncer.overlay.SpeechEngineType
import de.marcely.notifsyncer.overlay.stt.LocalSpeechEngine
import de.marcely.notifsyncer.overlay.stt.ModelState
import de.marcely.notifsyncer.overlay.stt.SpeechModel
import de.marcely.notifsyncer.ui.MainViewModel
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun OverlaySettingsUI(viewModel: MainViewModel, enabled: Boolean) {
    val context = LocalContext.current
    val overlayIncludeLocalDevice by viewModel.overlayIncludeLocalDevice.collectAsStateWithLifecycle()
    val overlayTypeFilter by viewModel.overlayTypeFilter.collectAsStateWithLifecycle()
    val overlayIconSizeDp by viewModel.overlayIconSizeDp.collectAsStateWithLifecycle()
    val overlayPanelPosition by viewModel.overlayPanelPosition.collectAsStateWithLifecycle()
    val overlayPanelSizePercent by viewModel.overlayPanelSizePercent.collectAsStateWithLifecycle()
    val overlayPanelMarginDp by viewModel.overlayPanelMarginDp.collectAsStateWithLifecycle()
    val overlayIconBgColorHex by viewModel.overlayIconBgColorHex.collectAsStateWithLifecycle()
    val overlayIconOpacity by viewModel.overlayIconOpacity.collectAsStateWithLifecycle()
    val overlayIconForm by viewModel.overlayIconForm.collectAsStateWithLifecycle()
    val overlaySwipeToCloseEnabled by viewModel.overlaySwipeToCloseEnabled.collectAsStateWithLifecycle()
    val overlayDismissOnlyInOverlay by viewModel.overlayDismissOnlyInOverlay.collectAsStateWithLifecycle()
    val overlaySimpleNotificationCenter by viewModel.overlaySimpleNotificationCenter.collectAsStateWithLifecycle()
    val overlayReplaceTextWithVoice by viewModel.overlayReplaceTextWithVoice.collectAsStateWithLifecycle()
    val overlaySpeechLanguages by viewModel.overlaySpeechLanguages.collectAsStateWithLifecycle()
    val overlayTtsVolume by viewModel.overlayTtsVolume.collectAsStateWithLifecycle()
    val overlayAutoStart by viewModel.overlayAutoStart.collectAsStateWithLifecycle()
    val overlayHeaderReversed by viewModel.overlayHeaderReversed.collectAsStateWithLifecycle()
    val overlayHeadsUpEnabled by viewModel.overlayHeadsUpEnabled.collectAsStateWithLifecycle()
    val overlayOtherAudioMode by viewModel.overlayOtherAudioMode.collectAsStateWithLifecycle()
    val overlayPanelHeightPercent by viewModel.overlayPanelHeightPercent.collectAsStateWithLifecycle()
    val overlayMaxConversationMessages by viewModel.overlayMaxConversationMessages.collectAsStateWithLifecycle()
    val overlayCollapsedConversationMessages by viewModel.overlayCollapsedConversationMessages.collectAsStateWithLifecycle()
    val overlayTapToExpand by viewModel.overlayTapToExpand.collectAsStateWithLifecycle()
    val overlayDelayedCounterReset by viewModel.overlayDelayedCounterReset.collectAsStateWithLifecycle()
    val overlayCounterResetDelaySec by viewModel.overlayCounterResetDelaySec.collectAsStateWithLifecycle()

    val speechEngine by viewModel.overlaySpeechEngine.collectAsStateWithLifecycle()
    val whisperModelSize by viewModel.overlayWhisperModel.collectAsStateWithLifecycle()
    val speechModelStates by viewModel.speechModelStates.collectAsStateWithLifecycle()
    // The recognizer actually used: an on-device engine only once its model is downloaded.
    val effectiveSpeechEngine = remember(speechEngine, whisperModelSize, speechModelStates) {
        val model = SpeechModel.forEngine(speechEngine, whisperModelSize)
        val usable = model != null &&
            speechModelStates[model] == ModelState.Ready &&
            speechModelStates[SpeechModel.SILERO_VAD] == ModelState.Ready
        if (usable) speechEngine else SpeechEngineType.GOOGLE
    }

    var showSpeechLanguagesDialog by remember { mutableStateOf(false) }
    var showColorPicker by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.38f)
    ) {
        SettingsHeader("Behavior & Startup")

        SettingsSwitchItem(
            title = "Auto-Start Floating Bubble",
            description = "Automatically show the floating overlay bubble when background sync starts",
            icon = Icons.Default.PlayArrow,
            checked = overlayAutoStart,
            enabled = enabled,
            onCheckedChange = { viewModel.setOverlayAutoStart(it) }
        )

        SettingsSwitchItem(
            title = "Include Local Device Notifications",
            description = "Show local notifications in addition to remote notifications",
            icon = Icons.Default.PhoneAndroid,
            checked = overlayIncludeLocalDevice,
            enabled = enabled,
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

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SettingsHeader("Content & Filtering")

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Show in Notification Center", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = when (overlayTypeFilter) {
                    OverlayTypeFilter.ALL -> "Every notification, including app and system status notifications"
                    OverlayTypeFilter.MESSAGES_SOCIAL_ONLY -> "Chats plus social media notifications such as likes, follows and posts"
                    OverlayTypeFilter.CONVERSATIONS_ONLY -> "Only chats and messages, like Android Auto"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OverlayTypeFilter.entries.forEach { filter ->
                    val label = when (filter) {
                        OverlayTypeFilter.ALL -> "All Notifications"
                        OverlayTypeFilter.MESSAGES_SOCIAL_ONLY -> "Messages & Social"
                        OverlayTypeFilter.CONVERSATIONS_ONLY -> "Conversations Only"
                    }
                    FilterChip(
                        selected = overlayTypeFilter == filter,
                        enabled = enabled,
                        onClick = { if (enabled) viewModel.setOverlayTypeFilter(filter) },
                        label = { Text(label) }
                    )
                }
            }
        }

        SettingsSwitchItem(
            title = "Keep Notification Center Simple",
            description = "Removes the header title and count, dismiss buttons and non-reply actions",
            icon = Icons.Default.ViewStream,
            checked = overlaySimpleNotificationCenter,
            enabled = enabled,
            onCheckedChange = { viewModel.setOverlaySimpleNotificationCenter(it) }
        )

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Messages When Expanded", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text("$overlayMaxConversationMessages", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                "Most recent messages shown when a conversation is expanded",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = overlayMaxConversationMessages.toFloat(),
                enabled = enabled,
                onValueChange = { if (enabled) viewModel.setOverlayMaxConversationMessages(it.roundToInt()) },
                valueRange = 1f..20f,
                steps = 18,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Messages When Collapsed", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text("$overlayCollapsedConversationMessages", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                "Most recent messages shown before a conversation is expanded (Android Auto shows 1)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = overlayCollapsedConversationMessages.toFloat(),
                enabled = enabled,
                onValueChange = { if (enabled) viewModel.setOverlayCollapsedConversationMessages(it.roundToInt()) },
                valueRange = 1f..10f,
                steps = 8,
                modifier = Modifier.fillMaxWidth()
            )
        }

        SettingsSwitchItem(
            title = "Tap to Expand",
            description = "Tap a notification to expand it instead of holding it. Tapping then no longer reads it aloud; use the Play button for that",
            icon = Icons.Default.TouchApp,
            checked = overlayTapToExpand,
            enabled = enabled,
            onCheckedChange = { viewModel.setOverlayTapToExpand(it) }
        )

        SettingsSwitchItem(
            title = "Pop-Up for New Messages",
            description = "Show a banner with Play and Reply when a new message arrives while the notification center is closed",
            icon = Icons.Default.NotificationsActive,
            checked = overlayHeadsUpEnabled,
            enabled = enabled,
            onCheckedChange = { viewModel.setOverlayHeadsUpEnabled(it) }
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SettingsHeader("Floating Icon Appearance")

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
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
                enabled = enabled,
                onValueChange = { if (enabled) viewModel.setOverlayIconSizeDp(it.toInt()) },
                valueRange = 36f..200f,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Floating Icon Form", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(6.dp))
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
                        enabled = enabled,
                        onClick = { if (enabled) viewModel.setOverlayIconForm(form) },
                        label = { Text(label) }
                    )
                }
            }
        }

        ListItem(
            headlineContent = { Text("Floating Icon Background Color", fontWeight = FontWeight.Medium, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)) },
            leadingContent = { Icon(Icons.Default.Palette, contentDescription = null, tint = if (enabled) LocalContentColor.current else LocalContentColor.current.copy(alpha = 0.38f)) },
            trailingContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(enabled = enabled) { if (enabled) showColorPicker = true }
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
        )

        if (showColorPicker && enabled) {
            FullColorPickerDialog(
                initialColorHex = overlayIconBgColorHex,
                onColorSelected = { viewModel.setOverlayIconBgColorHex(it) },
                onDismiss = { showColorPicker = false }
            )
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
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
                enabled = enabled,
                onValueChange = { if (enabled) viewModel.setOverlayIconOpacity(it) },
                valueRange = 0.2f..1.0f,
                modifier = Modifier.fillMaxWidth()
            )
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SettingsHeader("Panel Layout & Positioning")

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Overlay Position", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(6.dp))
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
                        enabled = enabled,
                        onClick = { if (enabled) viewModel.setOverlayPanelPosition(pos) },
                        label = { Text(label) }
                    )
                }
            }
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Notification Center Width", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text("$overlayPanelSizePercent %", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = overlayPanelSizePercent.toFloat(),
                enabled = enabled,
                onValueChange = { if (enabled) viewModel.setOverlayPanelSizePercent(it.toInt()) },
                valueRange = 40f..100f,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Notification Center Height", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text("$overlayPanelHeightPercent %", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = overlayPanelHeightPercent.toFloat(),
                enabled = enabled,
                onValueChange = { if (enabled) viewModel.setOverlayPanelHeightPercent(it.roundToInt()) },
                valueRange = 30f..100f,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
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
                enabled = enabled,
                onValueChange = { if (enabled) viewModel.setOverlayPanelMarginDp(it.toInt()) },
                valueRange = 0f..48f,
                modifier = Modifier.fillMaxWidth()
            )
        }

        SettingsSwitchItem(
            title = "Reverse Header Order",
            description = "Mirror the top bar of the notification center: close button on the left, title on the right",
            icon = Icons.Default.SwapHoriz,
            checked = overlayHeaderReversed,
            enabled = enabled,
            onCheckedChange = { viewModel.setOverlayHeaderReversed(it) }
        )

        SettingsSwitchItem(
            title = "Swipe to Close Notification Center",
            description = "Swipe in any direction to close the notification center",
            icon = Icons.Default.Swipe,
            checked = overlaySwipeToCloseEnabled,
            enabled = enabled,
            onCheckedChange = { viewModel.setOverlaySwipeToCloseEnabled(it) }
        )

        SettingsSwitchItem(
            title = "Only Dismiss In Notification Center",
            description = "When dismissing a notification in the overlay, keep it in the Android notification bar / remote device",
            icon = Icons.Default.DoNotDisturb,
            checked = overlayDismissOnlyInOverlay,
            enabled = enabled,
            onCheckedChange = { viewModel.setOverlayDismissOnlyInOverlay(it) }
        )

        SettingsSwitchItem(
            title = "Delayed Counter Reset",
            description = "Only clear the unseen counter after the notification center stayed open for a while, so a quick accidental open doesn't mark everything as seen",
            icon = Icons.Default.Timer,
            checked = overlayDelayedCounterReset,
            enabled = enabled,
            onCheckedChange = { viewModel.setOverlayDelayedCounterReset(it) }
        )

        if (overlayDelayedCounterReset) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Counter Reset Delay", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                    Text("$overlayCounterResetDelaySec s", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = overlayCounterResetDelaySec.toFloat(),
                    enabled = enabled,
                    onValueChange = { if (enabled) viewModel.setOverlayCounterResetDelaySec(it.roundToInt()) },
                    valueRange = 1f..15f,
                    steps = 13,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SettingsHeader("Voice Assistant & Speech")

        SettingsSwitchItem(
            title = "Replace Text Message With Voice",
            description = "Use Android Auto-like voice assistant with Google Gemini voice prompts to reply via speech",
            icon = Icons.Default.Mic,
            checked = overlayReplaceTextWithVoice,
            enabled = enabled,
            onCheckedChange = { viewModel.setOverlayReplaceTextWithVoice(it) }
        )

        if (overlayReplaceTextWithVoice) {
            SpeechEngineSettings(viewModel = viewModel, enabled = enabled)
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Other Audio While Speaking", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                "What happens to music while messages are read aloud. Android sets how far \"Lower\" turns it down; while you dictate, music is paused unless this is off.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OverlayOtherAudioMode.entries.forEach { mode ->
                    val label = when (mode) {
                        OverlayOtherAudioMode.OFF -> "Keep Playing"
                        OverlayOtherAudioMode.LOWER -> "Lower"
                        OverlayOtherAudioMode.PAUSE -> "Pause"
                    }
                    FilterChip(
                        selected = overlayOtherAudioMode == mode,
                        enabled = enabled,
                        onClick = { if (enabled) viewModel.setOverlayOtherAudioMode(mode) },
                        label = { Text(label) }
                    )
                }
            }
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("TTS Speech Volume", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
                Text("${(overlayTtsVolume * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium, color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.38f))
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text("Volume of messages read aloud. Above 100% boosts the loudness further. Android's navigation volume applies on top.", style = MaterialTheme.typography.bodySmall, color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f))
            Slider(
                value = overlayTtsVolume,
                enabled = enabled,
                onValueChange = { if (enabled) viewModel.setOverlayTtsVolume(it) },
                valueRange = 0.2f..3.0f,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (overlayReplaceTextWithVoice) {
            val selectedLangSummary = remember(overlaySpeechLanguages) {
                if (overlaySpeechLanguages.isEmpty()) {
                    "Device language (${Locale.getDefault().displayName})"
                } else {
                    val labels = overlaySpeechLanguages.map { code -> speechLanguageLabel(code) }
                    if (labels.size > 1) labels.first() + " (primary), " + labels.drop(1).joinToString(", ")
                    else labels.first()
                }
            }

            ListItem(
                headlineContent = { Text("Speech Recognition Languages", fontWeight = FontWeight.Medium, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)) },
                supportingContent = { Text(selectedLangSummary, color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)) },
                leadingContent = { Icon(Icons.Default.Language, contentDescription = null, tint = if (enabled) LocalContentColor.current else LocalContentColor.current.copy(alpha = 0.38f)) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null, tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)) },
                modifier = Modifier.clickable(enabled = enabled) { if (enabled) showSpeechLanguagesDialog = true }
            )
        }

        if (showSpeechLanguagesDialog && enabled) {
            SpeechLanguagesDialog(
                engine = effectiveSpeechEngine,
                selectedLanguages = overlaySpeechLanguages,
                onLanguagesChanged = { viewModel.setOverlaySpeechLanguages(it) },
                onDismiss = { showSpeechLanguagesDialog = false }
            )
        }
    }
}

/**
 * Picks the speech languages, in order: the first one is the primary language (used for the
 * spoken prompts, the read-aloud voice and, where an engine needs one, recognition). What the
 * dialog explains depends on [engine], the recognizer that is actually used.
 */
@Composable
private fun SpeechLanguagesDialog(
    engine: SpeechEngineType,
    selectedLanguages: List<String>,
    onLanguagesChanged: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    // Downloaded Google speech packs; null while checking or when Android can't tell.
    var installedLanguages by remember { mutableStateOf<Set<String>?>(null) }
    var installedCheckDone by remember { mutableStateOf(false) }

    if (engine == SpeechEngineType.GOOGLE) {
        LaunchedEffect(context) {
            checkInstalledSpeechLanguages(context) { set ->
                installedLanguages = set
                installedCheckDone = true
            }
        }
    }

    // Unknown tags (set by an older version) stay listed so they can be removed.
    val rows = remember(selectedLanguages) {
        speechLanguages + selectedLanguages.filter { code -> speechLanguages.none { it.second == code } }
            .map { speechLanguageLabel(it) to it }
    }

    val infoText = when (engine) {
        SpeechEngineType.GOOGLE ->
            "If recognition fails or falls back to text, make sure the offline speech pack is downloaded in your device settings (Google App -> Voice -> Languages)."
        SpeechEngineType.WHISPER ->
            "Whisper works offline, no language pack needed. With one language it listens for exactly that one; with several it detects which one you speak."
        SpeechEngineType.PARAKEET ->
            "Parakeet works offline and detects the language by itself, among 25 European languages. For other primary languages, Google is used."
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Speech Recognition Languages") },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
            ) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF2E241E)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(imageVector = Icons.Default.Info, contentDescription = null, tint = Color(0xFFFFB74D), modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = infoText, color = Color(0xFFFFCC80), fontSize = 11.sp)
                        }
                    }
                }

                item {
                    Text(
                        text = if (selectedLanguages.isEmpty()) "Nothing selected: your device language (${Locale.getDefault().displayName}) is used."
                        else "The first language is the primary one: prompts and the read-aloud voice use it.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }

                if (engine == SpeechEngineType.GOOGLE && installedCheckDone && installedLanguages == null) {
                    item {
                        Text(
                            text = "Downloaded speech packs can only be checked on Android 13 and newer with Google's speech recognition.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }
                }

                items(rows, key = { it.second }) { (label, code) ->
                    val index = selectedLanguages.indexOf(code)
                    val isSelected = index >= 0
                    val isPrimary = index == 0
                    // null: unknown, so no icon instead of a guess.
                    val isInstalled: Boolean? =
                        if (engine != SpeechEngineType.GOOGLE) null
                        else installedLanguages?.let { isSpeechPackInstalled(code, it) }
                    val unsupported = when (engine) {
                        SpeechEngineType.PARAKEET -> LocalSpeechEngine.baseLanguage(code) !in LocalSpeechEngine.parakeetLanguages
                        SpeechEngineType.WHISPER -> LocalSpeechEngine.baseLanguage(code) !in LocalSpeechEngine.whisperLanguages
                        SpeechEngineType.GOOGLE -> false
                    }

                    fun toggle(checked: Boolean) {
                        onLanguagesChanged(if (checked) selectedLanguages + code else selectedLanguages - code)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { toggle(!isSelected) }
                            .padding(vertical = 2.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Checkbox(checked = isSelected, onCheckedChange = { toggle(it) })
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                val notes = buildList {
                                    if (isPrimary && selectedLanguages.size > 1) add("Primary")
                                    if (unsupported) add(if (engine == SpeechEngineType.PARAKEET) "Not supported by Parakeet" else "Not supported by Whisper")
                                    if (isInstalled == false) add("Not installed")
                                }
                                if (notes.isNotEmpty()) {
                                    Text(
                                        notes.joinToString(" · "),
                                        color = if (unsupported) MaterialTheme.colorScheme.error else Color(0xFF8D99AE),
                                        fontSize = 10.sp
                                    )
                                }
                            }
                        }
                        if (isSelected && !isPrimary) {
                            TextButton(onClick = { onLanguagesChanged(listOf(code) + (selectedLanguages - code)) }) {
                                Text("Make primary", fontSize = 11.sp)
                            }
                        } else if (isInstalled == true) {
                            Icon(
                                imageVector = Icons.Default.DownloadDone,
                                contentDescription = "Installed",
                                tint = Color(0xFF4CAF50),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Done")
            }
        },
        dismissButton = {
            if (selectedLanguages.isNotEmpty()) {
                TextButton(onClick = { onLanguagesChanged(emptyList()) }) {
                    Text("Use device language")
                }
            }
        }
    )
}

private val speechLanguages = listOf(
    Pair("English (US)", "en-US"),
    Pair("English (UK)", "en-GB"),
    Pair("German (DE)", "de-DE"),
    Pair("French (FR)", "fr-FR"),
    Pair("Spanish (ES)", "es-ES"),
    Pair("Italian (IT)", "it-IT"),
    Pair("Portuguese (PT)", "pt-PT"),
    Pair("Portuguese (BR)", "pt-BR"),
    Pair("Dutch (NL)", "nl-NL"),
    Pair("Polish (PL)", "pl-PL"),
    Pair("Russian (RU)", "ru-RU"),
    Pair("Ukrainian (UA)", "uk-UA"),
    Pair("Turkish (TR)", "tr-TR"),
    Pair("Chinese (Simplified)", "zh-CN"),
    Pair("Japanese (JP)", "ja-JP")
)

/** The list's label for [code], or the system's name for a tag that isn't listed. */
private fun speechLanguageLabel(code: String): String =
    speechLanguages.firstOrNull { it.second == code }?.first
        ?: Locale.forLanguageTag(code).displayName.ifBlank { code }

@Composable
fun FullColorPickerDialog(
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

/** Lower-case, '-'-separated language tag ("de_DE" -> "de-de"). */
private fun normalizeLanguageTag(tag: String): String = tag.trim().replace('_', '-').lowercase(Locale.ROOT)

/**
 * Whether the speech pack for [code] is among [installed] (normalized tags). A pack for the exact
 * region counts, and so does a language-only pack ("de" covers "de-DE"); a pack for another
 * region of the same language does not.
 */
private fun isSpeechPackInstalled(code: String, installed: Set<String>): Boolean {
    val tag = normalizeLanguageTag(code)
    if (tag in installed) return true
    val language = tag.substringBefore('-')
    return language in installed
}

/**
 * Reports the downloaded on-device speech recognition packs, or null when this can't be determined
 * (before Android 13, or when the recognition service doesn't answer). Only the recognizer's own
 * "installed on device" list counts: system/keyboard languages, the JVM's locales and languages
 * that are merely downloadable are not installed speech packs.
 */
private fun checkInstalledSpeechLanguages(context: Context, onResult: (Set<String>?) -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !SpeechRecognizer.isRecognitionAvailable(context)) {
        onResult(null)
        return
    }
    try {
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        }
        recognizer.checkRecognitionSupport(
            intent,
            context.mainExecutor,
            object : RecognitionSupportCallback {
                override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                    val installed = recognitionSupport.installedOnDeviceLanguages
                        .filter { it.isNotBlank() }
                        .mapTo(HashSet()) { normalizeLanguageTag(it) }
                    try { recognizer.destroy() } catch (_: Exception) {}
                    onResult(installed)
                }

                override fun onError(error: Int) {
                    try { recognizer.destroy() } catch (_: Exception) {}
                    onResult(null)
                }
            }
        )
    } catch (_: Exception) {
        onResult(null)
    }
}
