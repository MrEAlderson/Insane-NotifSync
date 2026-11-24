package de.marcely.notifsyncer.ui.components.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import de.marcely.notifsyncer.ui.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings backup: export all settings to a file the user picks (any storage, Google Drive
 * included via Android's file picker), and import such a file. Speech models and pairings are
 * never included; after an import the selected speech model is downloaded again.
 */
@Composable
fun BackupSettingsUI(viewModel: MainViewModel) {
    var confirmImport by remember { mutableStateOf<android.net.Uri?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) viewModel.exportSettings(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) confirmImport = uri
    }

    Column {
        SettingsActionItem(
            title = "Export Settings",
            description = "Save all settings to a file, e.g. on this device or in Google Drive",
            icon = Icons.Default.FileUpload
        ) {
            val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
            exportLauncher.launch("notifsyncer-settings-$date.json")
        }

        SettingsActionItem(
            title = "Import Settings",
            description = "Replace all settings with those from an exported file",
            icon = Icons.Default.FileDownload
        ) {
            importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
    }

    confirmImport?.let { uri ->
        AlertDialog(
            onDismissRequest = { confirmImport = null },
            title = { Text("Import Settings?") },
            text = {
                Text(
                    "All current settings are replaced by the ones in the file, and the app restarts. Paired devices stay as they are. " +
                        "If the file uses an on-device speech engine, its model is downloaded again (best over Wi-Fi)."
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmImport = null
                    viewModel.importSettings(uri)
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { confirmImport = null }) { Text("Cancel") } }
        )
    }
}
