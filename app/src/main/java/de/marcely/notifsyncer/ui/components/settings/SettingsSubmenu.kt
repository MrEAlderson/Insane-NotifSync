package de.marcely.notifsyncer.ui.components.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.ui.MainViewModel

/**
 * A settings page opened from the main settings list, or from another page ([parent], where back
 * leads). An enum so it survives rotation/process death.
 */
enum class SettingsSubmenu(@StringRes val title: Int, val parent: SettingsSubmenu? = null) {
    ShowNotifications(R.string.settings_show_notifications),
    NotificationsOverlay(R.string.settings_overlay),
    DestinationSharing(R.string.settings_destination),
    AssistantActions(R.string.settings_assistant),
    OverlayContent(R.string.overlay_content, NotificationsOverlay),
    OverlayBubble(R.string.overlay_bubble, NotificationsOverlay),
    OverlayPanel(R.string.overlay_panel, NotificationsOverlay),
    OverlayVoice(R.string.overlay_voice, NotificationsOverlay),
    OverlayAdvanced(R.string.overlay_advanced, NotificationsOverlay);

    /** How many pages deep this is (0 for a page opened from the settings list). */
    val depth: Int get() = generateSequence(parent) { it.parent }.count()
}

@Composable
fun SettingsHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
fun SettingsSwitchItem(
    title: String,
    description: String,
    icon: ImageVector,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    ListItem(
        headlineContent = { Text(title, fontWeight = FontWeight.Medium, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)) },
        supportingContent = { Text(description, color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)) },
        leadingContent = { Icon(icon, contentDescription = null, tint = if (enabled) LocalContentColor.current else LocalContentColor.current.copy(alpha = 0.38f)) },
        trailingContent = {
            Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
        },
        modifier = Modifier.clickable(enabled = enabled) { onCheckedChange(!checked) }
    )
}

@Composable
fun SettingsNavigationItem(
    title: String,
    description: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val dim = if (enabled) 1f else 0.38f
    ListItem(
        headlineContent = { Text(title, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = dim)) },
        supportingContent = { Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = dim)) },
        leadingContent = { Icon(icon, contentDescription = null, tint = LocalContentColor.current.copy(alpha = dim)) },
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
                Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        modifier = Modifier.clickable(onClick = onClick)
    )
}

@Composable
fun SettingsActionItem(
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
                Icon(statusIcon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            } else {
                action()
            }
        },
        modifier = Modifier.clickable(onClick = onClick)
    )
}

@Composable
fun ThemeSelector(currentTheme: SettingsManager.AppTheme, viewModel: MainViewModel) {
    FlowRow(
        modifier = Modifier
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SettingsManager.AppTheme.entries.forEach { theme ->
            val label = when (theme) {
                SettingsManager.AppTheme.SYSTEM -> stringResource(R.string.theme_system)
                SettingsManager.AppTheme.LIGHT -> stringResource(R.string.theme_light)
                SettingsManager.AppTheme.DARK -> stringResource(R.string.theme_dark)
            }
            FilterChip(
                selected = currentTheme == theme,
                onClick = { viewModel.setAppTheme(theme) },
                label = { Text(label) }
            )
        }
    }
}
