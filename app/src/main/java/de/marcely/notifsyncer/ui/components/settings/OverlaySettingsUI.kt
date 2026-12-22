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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.BubbleChart
import androidx.compose.material.icons.filled.DoNotDisturb
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LayersClear
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Swipe
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ViewQuilt
import androidx.compose.material.icons.filled.ViewStream
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.marcely.notifsyncer.overlay.FloatingIconForm
import de.marcely.notifsyncer.overlay.OverlayOtherAudioMode
import de.marcely.notifsyncer.overlay.OverlayPanelPosition
import de.marcely.notifsyncer.overlay.SpeechEngineType
import de.marcely.notifsyncer.overlay.stt.LocalSpeechEngine
import de.marcely.notifsyncer.overlay.stt.ModelState
import de.marcely.notifsyncer.overlay.stt.SpeechModel
import de.marcely.notifsyncer.overlay.ui.FloatingIconView
import de.marcely.notifsyncer.overlay.ui.OverlayTts
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.ui.MainViewModel
import de.marcely.notifsyncer.utils.Utils.round
import java.util.Locale
import kotlin.math.roundToInt

// ---- Labels ------------------------------------------------------------------------------------

private fun contentTypesLabel(types: Set<de.marcely.notifsyncer.overlay.OverlayContentType>): String = when {
    types.isEmpty() -> "Nothing"
    types.size == de.marcely.notifsyncer.overlay.OverlayContentType.entries.size -> "All notifications"
    else -> de.marcely.notifsyncer.overlay.OverlayContentType.entries.filter { it in types }.joinToString(", ") { it.label }
}

private fun contentTypeDescription(type: de.marcely.notifsyncer.overlay.OverlayContentType) = when (type) {
    de.marcely.notifsyncer.overlay.OverlayContentType.CONVERSATIONS -> "Chats and messages"
    de.marcely.notifsyncer.overlay.OverlayContentType.TIMERS_ALARMS -> "Running timers, stopwatches and upcoming or ringing alarms, with a live time"
    de.marcely.notifsyncer.overlay.OverlayContentType.OTHER -> "Everything else: social media, app and system status notifications"
}

private fun positionLabel(pos: OverlayPanelPosition) = when (pos) {
    OverlayPanelPosition.BOTTOM_RIGHT -> "Bottom-Right"
    OverlayPanelPosition.BOTTOM_LEFT -> "Bottom-Left"
    OverlayPanelPosition.TOP_RIGHT -> "Top-Right"
    OverlayPanelPosition.TOP_LEFT -> "Top-Left"
}

private fun engineLabel(engine: SpeechEngineType) = when (engine) {
    SpeechEngineType.GOOGLE -> "Google"
    SpeechEngineType.WHISPER -> "Whisper"
    SpeechEngineType.PARAKEET -> "Parakeet"
}

private fun percent(value: Float) = "${(value * 100).roundToInt()}%"

// ---- Hub ---------------------------------------------------------------------------------------

/**
 * The overlay's main settings page: the two most used switches, then one row per topic with a
 * summary of its current values, so most changes don't need to open anything.
 */
@Composable
fun OverlaySettingsHub(viewModel: MainViewModel, enabled: Boolean, onOpenPage: (SettingsSubmenu) -> Unit) {
    val context = LocalContext.current
    val autoStart by viewModel.overlayAutoStart.collectAsStateWithLifecycle()
    val includeLocal by viewModel.overlayIncludeLocalDevice.collectAsStateWithLifecycle()
    val contentTypes by viewModel.overlayContentTypes.collectAsStateWithLifecycle()
    val maxMessages by viewModel.overlayMaxConversationMessages.collectAsStateWithLifecycle()
    val collapsedMessages by viewModel.overlayCollapsedConversationMessages.collectAsStateWithLifecycle()
    val iconSize by viewModel.overlayIconSizeDp.collectAsStateWithLifecycle()
    val iconOpacity by viewModel.overlayIconOpacity.collectAsStateWithLifecycle()
    val iconForm by viewModel.overlayIconForm.collectAsStateWithLifecycle()
    val hideBackground by viewModel.overlayIconHideBackground.collectAsStateWithLifecycle()
    val position by viewModel.overlayPanelPosition.collectAsStateWithLifecycle()
    val width by viewModel.overlayPanelSizePercent.collectAsStateWithLifecycle()
    val height by viewModel.overlayPanelHeightPercent.collectAsStateWithLifecycle()
    val voiceReplies by viewModel.overlayReplaceTextWithVoice.collectAsStateWithLifecycle()
    val engine by viewModel.overlaySpeechEngine.collectAsStateWithLifecycle()
    val languages by viewModel.overlaySpeechLanguages.collectAsStateWithLifecycle()
    val ttsVolume by viewModel.overlayTtsVolume.collectAsStateWithLifecycle()
    val ttsSpeechRate by viewModel.overlayTtsSpeechRate.collectAsStateWithLifecycle()
    val delayedReset by viewModel.overlayDelayedCounterReset.collectAsStateWithLifecycle()
    val resetDelay by viewModel.overlayCounterResetDelaySec.collectAsStateWithLifecycle()
    val dismissOnlyInOverlay by viewModel.overlayDismissOnlyInOverlay.collectAsStateWithLifecycle()

    Column(modifier = Modifier.fillMaxWidth()) {
        if (!enabled) DisabledHint()

        Column(modifier = Modifier.alpha(if (enabled) 1f else 0.38f)) {
            SettingsSwitchItem(
                title = "Auto-Start Floating Bubble",
                description = "Show the bubble when background sync starts",
                icon = Icons.Default.PlayArrow,
                checked = autoStart,
                enabled = enabled,
                onCheckedChange = { viewModel.setOverlayAutoStart(it) }
            )

            SettingsSwitchItem(
                title = "Include This Phone's Notifications",
                description = "Show this device's own notifications next to the remote ones",
                icon = Icons.Default.PhoneAndroid,
                checked = includeLocal,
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

            PageRow(
                title = "What's Shown",
                summary = "${contentTypesLabel(contentTypes)} · $collapsedMessages / $maxMessages messages",
                icon = Icons.Default.Visibility,
                enabled = enabled
            ) { onOpenPage(SettingsSubmenu.OverlayContent) }

            PageRow(
                title = "Floating Bubble",
                summary = listOf(
                    if (hideBackground) "Icon only" else if (iconForm == FloatingIconForm.SQUARE) "Square" else "Circle",
                    "$iconSize dp",
                    percent(iconOpacity)
                ).joinToString(" · "),
                icon = Icons.Default.BubbleChart,
                enabled = enabled
            ) { onOpenPage(SettingsSubmenu.OverlayBubble) }

            PageRow(
                title = "Notification Center",
                summary = "${positionLabel(position)} · $width % × $height %",
                icon = Icons.Default.ViewQuilt,
                enabled = enabled
            ) { onOpenPage(SettingsSubmenu.OverlayPanel) }

            PageRow(
                title = "Voice & Speech",
                summary = if (voiceReplies) {
                    val langs = if (languages.isEmpty()) "device language" else languages.joinToString(", ") { speechLanguageLabel(it) }
                    "${engineLabel(engine)} · $langs · ${percent(ttsVolume)} · ${"%.1f×".format(ttsSpeechRate)}"
                } else {
                    "Read aloud at ${percent(ttsVolume)}, ${"%.1f×".format(ttsSpeechRate)} · voice replies off"
                },
                icon = Icons.Default.RecordVoiceOver,
                enabled = enabled
            ) { onOpenPage(SettingsSubmenu.OverlayVoice) }

            PageRow(
                title = "Advanced",
                summary = listOfNotNull(
                    if (delayedReset) "Counter reset after $resetDelay s" else "Counter resets at once",
                    if (dismissOnlyInOverlay) "dismiss only here" else null
                ).joinToString(" · "),
                icon = Icons.Default.Settings,
                enabled = enabled
            ) { onOpenPage(SettingsSubmenu.OverlayAdvanced) }
        }
    }
}

/** One of the overlay's settings pages (see [SettingsSubmenu.parent]). */
@Composable
fun OverlaySettingsPage(page: SettingsSubmenu, viewModel: MainViewModel, enabled: Boolean) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (!enabled) DisabledHint()
        Column(modifier = Modifier.alpha(if (enabled) 1f else 0.38f)) {
            when (page) {
                SettingsSubmenu.OverlayContent -> ContentPage(viewModel, enabled)
                SettingsSubmenu.OverlayBubble -> BubblePage(viewModel, enabled)
                SettingsSubmenu.OverlayPanel -> PanelPage(viewModel, enabled)
                SettingsSubmenu.OverlayVoice -> VoicePage(viewModel, enabled)
                SettingsSubmenu.OverlayAdvanced -> AdvancedPage(viewModel, enabled)
                else -> {}
            }
        }
    }
}

// ---- Pages -------------------------------------------------------------------------------------

@Composable
private fun ContentPage(viewModel: MainViewModel, enabled: Boolean) {
    val contentTypes by viewModel.overlayContentTypes.collectAsStateWithLifecycle()
    val simple by viewModel.overlaySimpleNotificationCenter.collectAsStateWithLifecycle()
    val maxMessages by viewModel.overlayMaxConversationMessages.collectAsStateWithLifecycle()
    val collapsedMessages by viewModel.overlayCollapsedConversationMessages.collectAsStateWithLifecycle()
    val headsUp by viewModel.overlayHeadsUpEnabled.collectAsStateWithLifecycle()
    val clockHeadsUp by viewModel.overlayClockHeadsUpEnabled.collectAsStateWithLifecycle()
    val showImages by viewModel.overlayShowImages.collectAsStateWithLifecycle()
    val hideDeviceName by viewModel.overlayHideRemoteDeviceName.collectAsStateWithLifecycle()
    val devices by viewModel.authorizedDevices.collectAsStateWithLifecycle()

    Text(
        "Show in Notification Center",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)
    )
    de.marcely.notifsyncer.overlay.OverlayContentType.entries.forEach { type ->
        val checked = type in contentTypes
        ListItem(
            headlineContent = { Text(type.label) },
            supportingContent = { Text(contentTypeDescription(type), color = MaterialTheme.colorScheme.onSurfaceVariant) },
            leadingContent = {
                Checkbox(
                    checked = checked,
                    enabled = enabled,
                    onCheckedChange = { viewModel.setOverlayContentType(type, it) }
                )
            },
            modifier = Modifier.clickable(enabled = enabled) { viewModel.setOverlayContentType(type, !checked) }
        )
    }

    SliderSetting(
        title = "Messages When Collapsed",
        valueLabel = "$collapsedMessages",
        description = "Latest messages shown before a conversation is expanded (Android Auto shows 1)",
        value = collapsedMessages.toFloat(),
        range = 1f..10f,
        steps = 8,
        enabled = enabled,
        onChange = { viewModel.setOverlayCollapsedConversationMessages(it.roundToInt()) }
    )

    SliderSetting(
        title = "Messages When Expanded",
        valueLabel = "$maxMessages",
        description = "Latest messages shown when a conversation is expanded",
        value = maxMessages.toFloat(),
        range = 1f..20f,
        steps = 18,
        enabled = enabled,
        onChange = { viewModel.setOverlayMaxConversationMessages(it.roundToInt()) }
    )

    SettingsSwitchItem(
        title = "Keep Notification Center Simple",
        description = "No header title and count, no dismiss buttons and no actions other than Reply",
        icon = Icons.Default.ViewStream,
        checked = simple,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlaySimpleNotificationCenter(it) }
    )

    SettingsSwitchItem(
        title = "Pop-Up for New Messages",
        description = "A banner with Play and Reply when a message arrives while the notification center is closed",
        icon = Icons.Default.NotificationsActive,
        checked = headsUp,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlayHeadsUpEnabled(it) }
    )

    // Only meaningful while timers and alarms are shown at all.
    if (de.marcely.notifsyncer.overlay.OverlayContentType.TIMERS_ALARMS in contentTypes) {
        SettingsSwitchItem(
            title = "Pop-Up for Alarms & Timers",
            description = "A banner with the clock app's buttons when an alarm goes off or a timer runs out. It stays until the ringing stops.",
            icon = Icons.Default.Alarm,
            checked = clockHeadsUp,
            enabled = enabled,
            onCheckedChange = { viewModel.setOverlayClockHeadsUpEnabled(it) }
        )
    }

    SettingsSwitchItem(
        title = "Show Pictures and Stickers",
        description = "Show photos and stickers in the cards, and sync them to the other device. Off saves data.",
        icon = Icons.Default.Image,
        checked = showImages,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlayShowImages(it) }
    )

    val historyEnabled by viewModel.locationHistoryEnabled.collectAsStateWithLifecycle()
    val historyDays by viewModel.locationHistoryDays.collectAsStateWithLifecycle()
    SettingsSwitchItem(
        title = "Location History",
        description = "A button in the notification center's top bar lists the places other devices sent you, so you can navigate to one again. The same place sent twice is listed once. Off by default; turning it off deletes the history",
        icon = Icons.Default.History,
        checked = historyEnabled,
        enabled = enabled,
        onCheckedChange = { viewModel.setLocationHistoryEnabled(it) }
    )
    if (historyEnabled) {
        SliderSetting(
            title = "Keep Locations For",
            valueLabel = if (historyDays == 1) "1 day" else "$historyDays days",
            description = "Older places are removed from the history",
            value = historyDays.toFloat(),
            range = 1f..90f,
            steps = 88,
            enabled = enabled,
            onChange = { viewModel.setLocationHistoryDays(it.roundToInt()) }
        )
    }

    val singleDevice = devices.size <= 1
    SettingsSwitchItem(
        title = "Hide Device Name",
        description = if (singleDevice) "Hidden anyway while only one device is paired"
        else "Don't show which device a notification comes from",
        icon = Icons.Default.Badge,
        checked = hideDeviceName || singleDevice,
        enabled = enabled && !singleDevice,
        onCheckedChange = { viewModel.setOverlayHideRemoteDeviceName(it) }
    )
}

@Composable
private fun BubblePage(viewModel: MainViewModel, enabled: Boolean) {
    val size by viewModel.overlayIconSizeDp.collectAsStateWithLifecycle()
    val bgColorHex by viewModel.overlayIconBgColorHex.collectAsStateWithLifecycle()
    val opacity by viewModel.overlayIconOpacity.collectAsStateWithLifecycle()
    val form by viewModel.overlayIconForm.collectAsStateWithLifecycle()
    val hideBackground by viewModel.overlayIconHideBackground.collectAsStateWithLifecycle()
    var showColorPicker by remember { mutableStateOf(false) }

    // Live preview with a sample count, on a neutral surface like a home screen.
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp)
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            FloatingIconView(
                iconSizeDp = size,
                unseenCount = 3,
                bgColorHex = bgColorHex,
                opacity = opacity,
                form = form,
                hideBackground = hideBackground
            )
        }
    }

    BubblePositionSetting(viewModel, enabled, size, bgColorHex, form, hideBackground)

    SettingsHeader("Appearance")

    SliderSetting(
        title = "Size",
        valueLabel = "$size dp",
        value = size.toFloat(),
        range = 36f..200f,
        enabled = enabled,
        onChange = { viewModel.setOverlayIconSizeDp(it.roundToInt()) }
    )

    SliderSetting(
        title = "Opacity",
        valueLabel = percent(opacity),
        value = opacity,
        range = 0.2f..1.0f,
        enabled = enabled,
        onChange = { viewModel.setOverlayIconOpacity(it) }
    )

    SettingsSwitchItem(
        title = "Hide Background",
        description = "Only the bell and the count, without the round or square plate",
        icon = Icons.Default.LayersClear,
        checked = hideBackground,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlayIconHideBackground(it) }
    )

    // Both only shape the background plate.
    val backgroundEnabled = enabled && !hideBackground
    Column(modifier = Modifier.alpha(if (hideBackground) 0.38f else 1f)) {
        if (hideBackground) {
            Text(
                "Form and color only apply to the background.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
        ChipSetting(
            title = "Form",
            options = FloatingIconForm.entries.map { it to if (it == FloatingIconForm.CIRCLE) "Circle" else "Square" },
            selected = form,
            enabled = backgroundEnabled,
            onSelect = { viewModel.setOverlayIconForm(it) }
        )

        ListItem(
            headlineContent = { Text("Background Color", fontWeight = FontWeight.Medium) },
            leadingContent = { Icon(Icons.Default.Palette, contentDescription = null) },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Only once a color was picked: back to the default.
                    if (!bgColorHex.equals(SettingsManager.DEFAULT_ICON_BG_COLOR, ignoreCase = true)) {
                        IconButton(
                            enabled = backgroundEnabled,
                            onClick = { viewModel.setOverlayIconBgColorHex(SettingsManager.DEFAULT_ICON_BG_COLOR) }
                        ) {
                            Icon(Icons.Default.RestartAlt, contentDescription = "Reset to default color", modifier = Modifier.size(20.dp))
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(enabled = backgroundEnabled) { showColorPicker = true }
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
                                        Color(android.graphics.Color.parseColor(bgColorHex))
                                    } catch (_: Exception) {
                                        Color(0xFF1C1E26)
                                    }
                                )
                                .border(1.dp, Color.White, CircleShape)
                        )
                        Text("Select Color", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    }
                }
            }
        )
    }

    if (showColorPicker && backgroundEnabled) {
        FullColorPickerDialog(
            initialColorHex = bgColorHex,
            onColorSelected = { viewModel.setOverlayIconBgColorHex(it) },
            onDismiss = { showColorPicker = false }
        )
    }
}

@Composable
private fun PanelPage(viewModel: MainViewModel, enabled: Boolean) {
    val position by viewModel.overlayPanelPosition.collectAsStateWithLifecycle()
    val width by viewModel.overlayPanelSizePercent.collectAsStateWithLifecycle()
    val height by viewModel.overlayPanelHeightPercent.collectAsStateWithLifecycle()
    val margin by viewModel.overlayPanelMarginDp.collectAsStateWithLifecycle()
    val headerReversed by viewModel.overlayHeaderReversed.collectAsStateWithLifecycle()
    val tapToExpand by viewModel.overlayTapToExpand.collectAsStateWithLifecycle()
    val swipeToClose by viewModel.overlaySwipeToCloseEnabled.collectAsStateWithLifecycle()
    val closeOnOutsideTap by viewModel.overlayCloseOnOutsideTap.collectAsStateWithLifecycle()

    SettingsHeader("Layout")

    ChipSetting(
        title = "Position",
        options = OverlayPanelPosition.entries.map { it to positionLabel(it) },
        selected = position,
        enabled = enabled,
        onSelect = { viewModel.setOverlayPanelPosition(it) }
    )

    SliderSetting(
        title = "Width",
        valueLabel = "$width %",
        value = width.toFloat(),
        range = 40f..100f,
        enabled = enabled,
        onChange = { viewModel.setOverlayPanelSizePercent(it.roundToInt()) }
    )

    SliderSetting(
        title = "Height",
        valueLabel = "$height %",
        value = height.toFloat(),
        range = 30f..100f,
        enabled = enabled,
        onChange = { viewModel.setOverlayPanelHeightPercent(it.roundToInt()) }
    )

    SliderSetting(
        title = "Corner Margin",
        valueLabel = "$margin dp",
        value = margin.toFloat(),
        range = 0f..48f,
        enabled = enabled,
        onChange = { viewModel.setOverlayPanelMarginDp(it.roundToInt()) }
    )

    SettingsSwitchItem(
        title = "Reverse Header Order",
        description = "Close button on the left, title on the right",
        icon = Icons.Default.SwapHoriz,
        checked = headerReversed,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlayHeaderReversed(it) }
    )

    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
    SettingsHeader("Gestures")

    SettingsSwitchItem(
        title = "Tap to Expand",
        description = "Tap a notification to expand it instead of holding it. Tapping then no longer reads it aloud; use the Play button for that",
        icon = Icons.Default.TouchApp,
        checked = tapToExpand,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlayTapToExpand(it) }
    )

    SettingsSwitchItem(
        title = "Swipe to Close",
        description = "Swipe in any direction to close the notification center",
        icon = Icons.Default.Swipe,
        checked = swipeToClose,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlaySwipeToCloseEnabled(it) }
    )

    SettingsSwitchItem(
        title = "Close When Tapping Outside",
        description = "Tapping anywhere outside the notification center closes it (not while typing a reply)",
        icon = Icons.Default.TouchApp,
        checked = closeOnOutsideTap,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlayCloseOnOutsideTap(it) }
    )
}

@Composable
private fun VoicePage(viewModel: MainViewModel, enabled: Boolean) {
    val context = LocalContext.current
    val voiceReplies by viewModel.overlayReplaceTextWithVoice.collectAsStateWithLifecycle()
    val languages by viewModel.overlaySpeechLanguages.collectAsStateWithLifecycle()
    val ttsVolume by viewModel.overlayTtsVolume.collectAsStateWithLifecycle()
    val ttsSpeechRate by viewModel.overlayTtsSpeechRate.collectAsStateWithLifecycle()
    val soundEnabled by viewModel.overlaySoundEnabled.collectAsStateWithLifecycle()
    val soundVolume by viewModel.overlaySoundVolume.collectAsStateWithLifecycle()
    val soundChannel by viewModel.overlaySoundChannel.collectAsStateWithLifecycle()
    val ttsChannel by viewModel.overlayTtsChannel.collectAsStateWithLifecycle()
    val ttsVoice by viewModel.overlayTtsVoice.collectAsStateWithLifecycle()
    val ttsDetectLanguage by viewModel.overlayTtsDetectLanguage.collectAsStateWithLifecycle()
    val otherAudioMode by viewModel.overlayOtherAudioMode.collectAsStateWithLifecycle()
    val speechEngine by viewModel.overlaySpeechEngine.collectAsStateWithLifecycle()
    val whisperModelSize by viewModel.overlayWhisperModel.collectAsStateWithLifecycle()
    val speechModelStates by viewModel.speechModelStates.collectAsStateWithLifecycle()
    var showLanguagesDialog by remember { mutableStateOf(false) }

    // The recognizer actually used: an on-device engine only once its model is downloaded.
    // Whether the selected engine can run: Google always, an on-device engine once its model and
    // the voice detector are downloaded (until then Google stands in).
    val speechEngineReady = remember(speechEngine, whisperModelSize, speechModelStates) {
        val model = SpeechModel.forEngine(speechEngine, whisperModelSize)
        model == null || (
            speechModelStates[model] == ModelState.Ready &&
                speechModelStates[SpeechModel.SILERO_VAD] == ModelState.Ready
            )
    }

    // For the Test button: speaks like the overlay does, at the chosen volume and language.
    val testTts = remember { OverlayTts(context.applicationContext) }
    DisposableEffect(testTts) { onDispose { testTts.shutdown() } }
    testTts.volume = ttsVolume
    testTts.languages = if (voiceReplies) languages else emptyList()

    // While testing, the sample repeats, and a change of volume or speed restarts it right away
    // with the new value (Android can't change either in the middle of a sentence). Short delay
    // so dragging a slider doesn't restart it on every step.
    var isTesting by remember { mutableStateOf(false) }
    // The voices of the language read aloud in; the engine needs a moment to start.
    val voices by produceState(emptyList<android.speech.tts.Voice>(), testTts, testTts.languages) {
        testTts.getOrCreate()
        repeat(50) {
            if (testTts.isReady) {
                value = testTts.availableVoices()
                return@produceState
            }
            kotlinx.coroutines.delay(100)
        }
    }

    LaunchedEffect(isTesting, enabled, ttsVolume, ttsSpeechRate, ttsChannel, ttsVoice, testTts.languages) {
        if (!isTesting || !enabled) {
            if (isTesting) isTesting = false
            testTts.stop()
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(250)
        while (true) {
            val done = kotlinx.coroutines.CompletableDeferred<Unit>()
            testTts.speak(null, sampleSpeech(testTts.languages.firstOrNull())) { done.complete(Unit) }
            done.await()
            kotlinx.coroutines.delay(700)
        }
    }

    SettingsHeader("Reading Aloud")

    SliderSetting(
        title = "Speech Volume",
        valueLabel = percent(ttsVolume),
        description = "Volume of messages read aloud. Above 100% boosts the loudness further. The system volume of the output below applies on top.",
        value = ttsVolume,
        range = 0.2f..3.0f,
        enabled = enabled,
        onChange = { viewModel.setOverlayTtsVolume(it) }
    )
    SliderSetting(
        title = "Speech Speed",
        valueLabel = "%.1f×".format(ttsSpeechRate),
        description = "How fast messages are read aloud. 1.0× is Android's normal speed.",
        value = ttsSpeechRate,
        range = 0.5f..2.5f,
        steps = 19,
        enabled = enabled,
        onChange = { viewModel.setOverlayTtsSpeechRate((it * 10).roundToInt() / 10f) }
    )
    DropdownSetting(
        title = "Voice",
        description = if (voices.isEmpty()) "No other voices installed for this language" else null,
        options = listOf("" to "Default") + voices.map { it.name to voiceLabel(it) },
        // A voice of another language (after changing the language) isn't used: shown as Default.
        selected = ttsVoice.takeIf { name -> voices.any { it.name == name } } ?: "",
        enabled = enabled && voices.isNotEmpty(),
        onSelect = { viewModel.setOverlayTtsVoice(it) }
    )
    SettingsSwitchItem(
        title = "Read in the Message's Language",
        description = "A German message is read with a German voice, while words like \"Anna says\" keep their own language",
        icon = Icons.Default.Translate,
        checked = ttsDetectLanguage,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlayTtsDetectLanguage(it) }
    )
    DropdownSetting(
        title = "Output",
        options = de.marcely.notifsyncer.overlay.OverlaySoundChannel.entries.map { it to it.label },
        selected = ttsChannel,
        enabled = enabled,
        onSelect = { viewModel.setOverlayTtsChannel(it) }
    )
    Row(modifier = Modifier.padding(horizontal = 16.dp)) {
        OutlinedButton(
            enabled = enabled,
            onClick = { isTesting = !isTesting }
        ) {
            Icon(
                if (isTesting) Icons.Default.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(if (isTesting) "Stop Test" else "Test Voice")
        }
    }
    if (isTesting) {
        Text(
            "Repeats until stopped. Change a setting to hear the difference.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
    }

    ChipSetting(
        title = "Other Audio While Speaking",
        description = "What happens to music while messages are read aloud. Android sets how far \"Lower\" turns it down; while you dictate, music is paused unless this is off.",
        options = OverlayOtherAudioMode.entries.map {
            it to when (it) {
                OverlayOtherAudioMode.OFF -> "Keep Playing"
                OverlayOtherAudioMode.LOWER -> "Lower"
                OverlayOtherAudioMode.PAUSE -> "Pause"
            }
        },
        selected = otherAudioMode,
        enabled = enabled,
        onSelect = { viewModel.setOverlayOtherAudioMode(it) }
    )

    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
    SettingsHeader("Listening Sounds")

    SettingsSwitchItem(
        title = "Play Listening Sounds",
        description = "A short tone when the microphone opens for your reply, and another when it closes",
        icon = Icons.Default.NotificationsActive,
        checked = soundEnabled,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlaySoundEnabled(it) }
    )

    if (soundEnabled) {
        SliderSetting(
            title = "Sound Volume",
            valueLabel = percent(soundVolume),
            value = soundVolume,
            range = 0.1f..3.0f,
            enabled = enabled,
            onChange = { viewModel.setOverlaySoundVolume(it) }
        )

        DropdownSetting(
            title = "Output",
            options = de.marcely.notifsyncer.overlay.OverlaySoundChannel.entries.map { it to it.label },
            selected = soundChannel,
            enabled = enabled,
            onSelect = { viewModel.setOverlaySoundChannel(it) }
        )

        Row(modifier = Modifier.padding(horizontal = 16.dp)) {
            OutlinedButton(
                enabled = enabled,
                onClick = { de.marcely.notifsyncer.overlay.ui.playSound(de.marcely.notifsyncer.overlay.ui.SoundType.BLINK, force = true) }
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Play Sound")
            }
        }
    }

    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
    SettingsHeader("Voice Replies")

    SettingsSwitchItem(
        title = "Reply by Voice",
        description = "Like Android Auto: after reading a message, the overlay asks whether to reply, listens, and reads your message back before sending",
        icon = Icons.Default.Mic,
        checked = voiceReplies,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlayReplaceTextWithVoice(it) }
    )

    if (voiceReplies) {
        val summary = remember(languages) {
            if (languages.isEmpty()) {
                "Device language (${Locale.getDefault().displayName})"
            } else {
                val labels = languages.map { speechLanguageLabel(it) }
                if (labels.size > 1) labels.first() + " (primary), " + labels.drop(1).joinToString(", ") else labels.first()
            }
        }
        SpeechEngineSettings(viewModel = viewModel, enabled = enabled)

        ListItem(
            headlineContent = { Text("Languages", fontWeight = FontWeight.Medium) },
            supportingContent = { Text(summary, color = MaterialTheme.colorScheme.primary) },
            leadingContent = { Icon(Icons.Default.Language, contentDescription = null) },
            trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            modifier = Modifier.clickable(enabled = enabled) { showLanguagesDialog = true }
        )
    }

    if (showLanguagesDialog && enabled) {
        SpeechLanguagesDialog(
            engine = speechEngine,
            engineReady = speechEngineReady,
            selectedLanguages = languages,
            onLanguagesChanged = { viewModel.setOverlaySpeechLanguages(it) },
            onDismiss = { showLanguagesDialog = false }
        )
    }
}

/** A short sample in the primary language (or the device's), for the Test button. */
private fun sampleSpeech(languageTag: String?): String {
    val language = (languageTag?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()).language
    return when (language) {
        "de" -> "So laut werden deine Nachrichten vorgelesen."
        "fr" -> "Voici le volume de lecture de vos messages."
        "es" -> "Así de alto se leerán tus mensajes."
        else -> "This is how loud your messages will be read."
    }
}

@Composable
private fun AdvancedPage(viewModel: MainViewModel, enabled: Boolean) {
    val dismissOnlyInOverlay by viewModel.overlayDismissOnlyInOverlay.collectAsStateWithLifecycle()
    val delayedReset by viewModel.overlayDelayedCounterReset.collectAsStateWithLifecycle()
    val resetDelay by viewModel.overlayCounterResetDelaySec.collectAsStateWithLifecycle()

    SettingsSwitchItem(
        title = "Only Dismiss in Notification Center",
        description = "Dismissing a notification here keeps it in the Android notification bar and on the other device",
        icon = Icons.Default.DoNotDisturb,
        checked = dismissOnlyInOverlay,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlayDismissOnlyInOverlay(it) }
    )

    SettingsSwitchItem(
        title = "Delayed Counter Reset",
        description = "Only clear the unseen counter after the notification center stayed open for a while, so a quick accidental open doesn't mark everything as seen",
        icon = Icons.Default.Timer,
        checked = delayedReset,
        enabled = enabled,
        onCheckedChange = { viewModel.setOverlayDelayedCounterReset(it) }
    )

    if (delayedReset) {
        SliderSetting(
            title = "Counter Reset Delay",
            valueLabel = "$resetDelay s",
            value = resetDelay.toFloat(),
            range = 0.1f..3f,
            steps = 30,
            enabled = enabled,
            onChange = { viewModel.setOverlayCounterResetDelaySec(it.round(1)) }
        )
    }

    /*val carAppsEnabled by viewModel.experimentalCarAppsEnabled.collectAsStateWithLifecycle()
    SettingsSwitchItem(
        title = "Car Apps (Experimental)",
        description = "Adds an Apps button to the notification center that lists the other device's Android Auto apps: messengers such as WhatsApp, and media apps such as Spotify with playback controls, search and their library. The other device needs this app version with \"Share Apps & Media\" turned on",
        icon = Icons.Default.Apps,
        checked = carAppsEnabled,
        enabled = enabled,
        onCheckedChange = { viewModel.setExperimentalCarAppsEnabled(it) }
    )*/
}

// ---- Building blocks ---------------------------------------------------------------------------

@Composable
private fun DisabledHint() {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                "Turn on the overlay to change these settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** A row that opens a settings page, with a summary of what's set there. */
@Composable
private fun PageRow(title: String, summary: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
        supportingContent = { Text(summary, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) },
        leadingContent = { Icon(icon, contentDescription = null, tint = LocalContentColor.current) },
        trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick)
    )
}

/** Title with the current value on the right, an optional description, and a slider. */
@Composable
internal fun SliderSetting(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    description: String? = null,
    steps: Int = 0,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Text(valueLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        if (description != null) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = value,
            enabled = enabled,
            onValueChange = { if (enabled) onChange(it) },
            valueRange = range,
            steps = steps,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** A setting whose value is picked from a dropdown; the current value is shown on the right. */
@Composable
private fun <T> DropdownSetting(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean,
    description: String? = null,
    onSelect: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selected }?.second.orEmpty()
    Box {
        ListItem(
            headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
            supportingContent = description?.let { { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        selectedLabel,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 200.dp)
                    )
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                }
            },
            modifier = Modifier.clickable(enabled = enabled) { expanded = true }
        )
        Box(modifier = Modifier.align(Alignment.TopEnd)) {
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.heightIn(max = 360.dp)
            ) {
                options.forEach { (value, label) ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        trailingIcon = if (value == selected) { { Icon(Icons.Default.Check, contentDescription = "Selected") } } else null,
                        onClick = {
                            expanded = false
                            onSelect(value)
                        }
                    )
                }
            }
        }
    }
}

/**
 * A voice as people can tell them apart: region, the engine's short voice code and whether it
 * needs internet ("Germany · deb · offline").
 */
private fun voiceLabel(voice: android.speech.tts.Voice): String {
    val code = if ("-x-" in voice.name) voice.name.substringAfter("-x-").substringBefore('-') else voice.name
    return listOfNotNull(
        voice.locale.displayCountry.takeIf { it.isNotBlank() },
        code,
        if (voice.isNetworkConnectionRequired) "online" else "offline"
    ).joinToString(" · ")
}

/** Title, optional description and one chip per option. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChipSetting(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean,
    description: String? = null,
    onSelect: (T) -> Unit
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        if (description != null) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(modifier = Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            options.forEach { (option, label) ->
                FilterChip(
                    selected = selected == option,
                    enabled = enabled,
                    onClick = { if (enabled) onSelect(option) },
                    label = { Text(label) }
                )
            }
        }
    }
}

/**
 * Picks the speech languages, in order: the first one is the primary language (used for the
 * spoken prompts, the read-aloud voice and, where an engine needs one, recognition). What the
 * dialog explains depends on [engine], the recognizer selected in the settings.
 */
@Composable
private fun SpeechLanguagesDialog(
    engine: SpeechEngineType,
    /** The engine's model is downloaded (always true for Google). */
    engineReady: Boolean,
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
    } + if (engineReady) "" else
        " Its model isn't downloaded yet (see Speech Recognition Engine); until then Google is used."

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
                        text = if (selectedLanguages.isEmpty()) "Nothing selected: your device language (${LocalConfiguration.current.locales[0].displayName}) is used."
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
