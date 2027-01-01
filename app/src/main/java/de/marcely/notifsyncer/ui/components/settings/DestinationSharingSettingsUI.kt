package de.marcely.notifsyncer.ui.components.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.marcely.notifsyncer.R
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
        SettingsHeader(stringResource(R.string.destination_direction))

        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            Text(
                stringResource(R.string.destination_direction_text),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    DestinationSharingDirection.BOTH to stringResource(R.string.destination_both),
                    DestinationSharingDirection.RECEIVE to stringResource(R.string.destination_receive),
                    DestinationSharingDirection.SEND to stringResource(R.string.destination_send)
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

        SettingsHeader(stringResource(R.string.destination_opening))

        SettingsSwitchItem(
            title = stringResource(R.string.destination_root),
            description = stringResource(R.string.destination_root_text),
            icon = Icons.Default.Navigation,
            checked = rootLaunch,
            enabled = canReceive,
            onCheckedChange = { viewModel.setDestinationSharingRootLaunch(it) }
        )

        SettingsHeader(stringResource(R.string.destination_timeout_header))

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.destination_timeout),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f).padding(end = 12.dp)
                )
                Text(pluralStringResource(R.plurals.destination_minutes, destinationSharingTimeoutMinutes, destinationSharingTimeoutMinutes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                stringResource(R.string.destination_timeout_text),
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
