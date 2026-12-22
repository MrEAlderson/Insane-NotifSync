package de.marcely.notifsyncer.ui.components.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.marcely.notifsyncer.update.UpdatePhase
import de.marcely.notifsyncer.update.UpdateViewModel

/** Version, update check and its outcome. */
@Composable
fun UpdateSettingsUI(viewModel: UpdateViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    Column {
        val release = uiState.release
        if (release != null && uiState.phase != UpdatePhase.CHECKING) {
            SettingsActionItem(
                title = "Update to ${release.version}",
                description = "Download and install the new version",
                icon = Icons.Default.NewReleases,
                onClick = viewModel::showDialog
            )
        }

        SettingsSwitchItem(
            title = "Check when I open the app",
            description = "Asks GitHub for a newer release. Never in the background.",
            icon = Icons.Default.SystemUpdate,
            checked = uiState.isCheckOnOpenEnabled,
            onCheckedChange = viewModel::setCheckOnOpenEnabled
        )

        val outcome = when (uiState.phase) {
            UpdatePhase.CHECKING -> "\nChecking…"
            UpdatePhase.UP_TO_DATE -> "\nYou're up to date"
            UpdatePhase.CHECK_FAILED -> "\nCouldn't check. Are you online?"
            else -> ""
        }
        SettingsActionItem(
            title = "Check for updates",
            description = "Installed version: ${uiState.currentVersion}$outcome",
            icon = Icons.Default.Refresh,
            statusIcon = Icons.Default.CheckCircle.takeIf { uiState.phase == UpdatePhase.UP_TO_DATE },
            action = {
                if (uiState.phase == UpdatePhase.CHECKING) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            },
            onClick = viewModel::checkNow
        )
    }
}
