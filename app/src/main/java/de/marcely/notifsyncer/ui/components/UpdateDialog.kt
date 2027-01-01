package de.marcely.notifsyncer.ui.components

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.update.UpdatePhase
import de.marcely.notifsyncer.update.UpdateViewModel

/** Offers a found update and follows it through download and installation. */
@Composable
fun UpdateDialog(viewModel: UpdateViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val release = uiState.release ?: return
    if (!uiState.isDialogVisible) return
    val context = LocalContext.current

    AlertDialog(
        // A running download is only stopped by its Cancel button, not by an accidental tap.
        onDismissRequest = viewModel::dismissDialog,
        icon = { Icon(Icons.Default.SystemUpdate, contentDescription = null) },
        title = {
            Text(
                when (uiState.phase) {
                    UpdatePhase.DOWNLOADING -> stringResource(R.string.update_downloading)
                    UpdatePhase.INSTALLING -> stringResource(R.string.update_installing)
                    UpdatePhase.NEEDS_PERMISSION -> stringResource(R.string.update_one_more_step)
                    UpdatePhase.INSTALL_FAILED -> stringResource(R.string.update_failed)
                    else -> stringResource(R.string.update_available)
                }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (uiState.phase) {
                    UpdatePhase.DOWNLOADING -> {
                        LinearProgressIndicator(
                            progress = { uiState.downloadProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("${(uiState.downloadProgress * 100).toInt()} %")
                    }
                    UpdatePhase.INSTALLING -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(stringResource(R.string.update_app_closes))
                    }
                    UpdatePhase.NEEDS_PERMISSION -> Text(
                        stringResource(R.string.update_needs_permission)
                    )
                    UpdatePhase.INSTALL_FAILED -> Text(uiState.errorMessage?.let { stringResource(it) }.orEmpty())
                    else -> {
                        val size = release.apkSize.takeIf { it > 0 }
                            ?.let { " · " + Formatter.formatShortFileSize(context, it) }.orEmpty()
                        Text(stringResource(R.string.update_version, uiState.currentVersion, release.version) + size)
                        if (release.notes.isNotEmpty()) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = release.notes,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier
                                        // Head units are wide and low: keep the buttons on screen.
                                        .heightIn(max = 160.dp)
                                        .verticalScroll(rememberScrollState())
                                        .padding(12.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when (uiState.phase) {
                UpdatePhase.DOWNLOADING -> TextButton(onClick = viewModel::cancelDownload) { Text(stringResource(R.string.cancel)) }
                UpdatePhase.INSTALLING -> Unit
                UpdatePhase.NEEDS_PERMISSION -> Column {
                    Button(onClick = {
                        // Only reached on Android 8 or newer, which has this screen.
                        @Suppress("InlinedApi")
                        val settings = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}")
                        )
                        runCatching { context.startActivity(settings) }
                    }) { Text(stringResource(R.string.open_settings)) }
                    TextButton(onClick = viewModel::installUpdate) { Text(stringResource(R.string.update_install)) }
                }
                UpdatePhase.INSTALL_FAILED -> Button(onClick = viewModel::installUpdate) { Text(stringResource(R.string.update_try_again)) }
                else -> Button(onClick = viewModel::installUpdate) { Text(stringResource(R.string.update_now)) }
            }
        },
        dismissButton = {
            if (!uiState.isBusy) {
                TextButton(onClick = viewModel::dismissDialog) { Text(stringResource(R.string.update_later)) }
            }
        }
    )
}
