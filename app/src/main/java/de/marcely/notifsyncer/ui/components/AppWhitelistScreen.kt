package de.marcely.notifsyncer.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SyncDisabled
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.ui.AppListViewModel
import de.marcely.notifsyncer.ui.MainViewModel

@Composable
fun AppWhitelistScreen(whitelist: Set<String>, viewModel: MainViewModel, appListViewModel: AppListViewModel) {
    val apps by appListViewModel.apps.collectAsStateWithLifecycle()
    val isLoading by appListViewModel.isLoading.collectAsStateWithLifecycle()
    val syncAll by viewModel.syncAllApps.collectAsStateWithLifecycle()
    val searchQuery by appListViewModel.searchQuery.collectAsStateWithLifecycle()
    val devices by viewModel.authorizedDevices.collectAsStateWithLifecycle()
    
    val allSyncDisabled = devices.isNotEmpty() && devices.all { !it.isSyncEnabled }

    Column {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.apps_sync_all), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(end = 16.dp))
            Switch(checked = syncAll, onCheckedChange = { viewModel.setSyncAllApps(it) })
        }
        
        if (allSyncDisabled) {
            AllSyncDisabledWarning()
        }

        if (!syncAll) {
            AppListWithSearch(searchQuery, appListViewModel, whitelist, viewModel, apps, isLoading)
        } else {
            SyncAllActiveInfo()
        }
    }
}

@Composable
private fun AllSyncDisabledWarning() {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.SyncDisabled, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                stringResource(R.string.apps_sync_disabled),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

@Composable
private fun AppListWithSearch(
    searchQuery: String, 
    appListViewModel: AppListViewModel, 
    whitelist: Set<String>, 
    viewModel: MainViewModel,
    apps: List<de.marcely.notifsyncer.ui.AppInfo>,
    isLoading: Boolean
) {
    OutlinedTextField(
        value = searchQuery,
        onValueChange = { appListViewModel.setSearchQuery(it) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        placeholder = { Text(stringResource(R.string.apps_search)) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = if (searchQuery.isNotEmpty()) {
            { IconButton(onClick = { appListViewModel.setSearchQuery("") }) { Icon(Icons.Default.Clear, contentDescription = null) } }
        } else null,
        singleLine = true,
    )

    Text(
        stringResource(R.string.apps_whitelist, whitelist.size),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    Spacer(modifier = Modifier.height(8.dp))
    
    if (whitelist.isEmpty() && !isLoading) {
        NoAppsSelectedWarning()
    }

    if (isLoading) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
    }
    
    LazyColumn {
        items(apps, key = { it.packageName }) { app ->
            val isWhitelisted = whitelist.contains(app.packageName)
            ListItem(
                modifier = Modifier.clickable { viewModel.toggleAppWhitelist(app.packageName) },
                headlineContent = { Text(app.appName) },
                leadingContent = {
                    app.icon?.let {
                        Image(bitmap = it.asImageBitmap(), contentDescription = null, modifier = Modifier.size(32.dp))
                    }
                },
                trailingContent = {
                    Checkbox(checked = isWhitelisted, onCheckedChange = { viewModel.toggleAppWhitelist(app.packageName) })
                },
            )
        }
    }
}

@Composable
private fun NoAppsSelectedWarning() {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                stringResource(R.string.apps_none_selected),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun SyncAllActiveInfo() {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp).fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                stringResource(R.string.apps_syncing_all),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                stringResource(R.string.apps_syncing_all_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}
