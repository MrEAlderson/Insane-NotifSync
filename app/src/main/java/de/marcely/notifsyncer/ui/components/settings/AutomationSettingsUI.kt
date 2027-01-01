package de.marcely.notifsyncer.ui.components.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.ui.MainViewModel

@Composable
fun WifiWhitelistUI(ssidWhitelist: Set<String>, viewModel: MainViewModel) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(stringResource(R.string.wifi_networks), style = MaterialTheme.typography.titleSmall)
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
                    Text(stringResource(R.string.wifi_add_current, currentSsid))
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            var newSsid by remember { mutableStateOf("") }
            OutlinedTextField(
                value = newSsid,
                onValueChange = { newSsid = it },
                label = { Text(stringResource(R.string.wifi_name)) },
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    IconButton(onClick = { if (newSsid.isNotBlank()) viewModel.addSsid(newSsid); newSsid = "" }) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.wifi_add))
                    }
                }
            )

            Spacer(modifier = Modifier.height(8.dp))

            ssidWhitelist.forEach { ssid ->
                ListItem(
                    headlineContent = { Text(ssid) },
                    trailingContent = {
                        IconButton(onClick = { viewModel.removeSsid(ssid) }) {
                            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.delete), tint = MaterialTheme.colorScheme.error)
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                )
            }
        }
    }
}

@Composable
fun HotspotSettingsUI(viewModel: MainViewModel) {
    val devices by viewModel.authorizedDevices.collectAsStateWithLifecycle()
    val whitelist by viewModel.hotspotWhitelist.collectAsStateWithLifecycle()

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(stringResource(R.string.hotspot_title), style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                stringResource(R.string.hotspot_text),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(16.dp))
            val (listed, unlisted) = devices.partition { it.id in whitelist }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.hotspot_devices), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Box {
                    var isMenuOpen by remember { mutableStateOf(false) }
                    IconButton(onClick = { isMenuOpen = true }, enabled = unlisted.isNotEmpty()) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.hotspot_add_device))
                    }
                    DropdownMenu(expanded = isMenuOpen, onDismissRequest = { isMenuOpen = false }) {
                        unlisted.forEach { device ->
                            DropdownMenuItem(
                                text = { Text(device.name) },
                                onClick = {
                                    isMenuOpen = false
                                    viewModel.addHotspotDevice(device.id)
                                }
                            )
                        }
                    }
                }
            }
            Text(
                when {
                    devices.isEmpty() -> stringResource(R.string.hotspot_pair_first)
                    listed.isEmpty() -> stringResource(R.string.hotspot_none_added)
                    else -> stringResource(R.string.hotspot_only_these)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            listed.forEach { device ->
                ListItem(
                    headlineContent = { Text(device.name) },
                    trailingContent = {
                        IconButton(onClick = { viewModel.removeHotspotDevice(device.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.delete), tint = MaterialTheme.colorScheme.error)
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                )
            }
        }
    }
}
