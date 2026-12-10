package de.marcely.notifsyncer.ui.components.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.marcely.notifsyncer.settings.SettingsManager.DestinationSharingDirection
import de.marcely.notifsyncer.ui.MainViewModel

@Composable
fun DestinationSharingSettingsUI(viewModel: MainViewModel, enabled: Boolean) {
    val destinationSharingTimeoutMinutes by viewModel.destinationSharingTimeoutMinutes.collectAsStateWithLifecycle()

    val rootLaunch by viewModel.destinationSharingRootLaunch.collectAsStateWithLifecycle()

    val direction by viewModel.destinationSharingDirection.collectAsStateWithLifecycle()
    val canSend = enabled && direction != DestinationSharingDirection.RECEIVE
    val canReceive = enabled && direction != DestinationSharingDirection.SEND

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.38f)
    ) {
        SettingsHeader("Direction")

        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            Text(
                "Whether this device sends destinations, receives them, or both. The share option only appears if it can send.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    DestinationSharingDirection.BOTH to "Both",
                    DestinationSharingDirection.RECEIVE to "Receive",
                    DestinationSharingDirection.SEND to "Send"
                ).forEach { (option, label) ->
                    FilterChip(
                        selected = direction == option,
                        enabled = enabled,
                        onClick = { viewModel.setDestinationSharingDirection(option) },
                        label = { Text(label) }
                    )
                }
            }
        }

        SettingsHeader("Opening Destinations")

        SettingsSwitchItem(
            title = "Open on Virtual Display (Root)",
            description = "Start received destinations on the virtual display where your maps app runs, using root. Not needed for DriveBy-Auto signed with the same key as this app.",
            icon = Icons.Default.Navigation,
            checked = rootLaunch,
            enabled = canReceive,
            onCheckedChange = { viewModel.setDestinationSharingRootLaunch(it) }
        )

        SettingsHeader("Timeout Settings")

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Auto-Cancel Timeout", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text("$destinationSharingTimeoutMinutes minutes", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                "Automatically cancel queued destination sharing operations if target device does not connect within this duration.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            Slider(
                value = destinationSharingTimeoutMinutes.toFloat(),
                enabled = canSend,
                onValueChange = { if (canSend) viewModel.setDestinationSharingTimeoutMinutes(it.toInt()) },
                valueRange = 1f..60f,
                steps = 58,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
