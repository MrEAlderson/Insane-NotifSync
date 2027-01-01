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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.marcely.notifsyncer.R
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
                title = stringResource(R.string.update_to, release.version),
                description = stringResource(R.string.update_to_text),
                icon = Icons.Default.NewReleases,
                onClick = viewModel::showDialog
            )
        }

        SettingsSwitchItem(
            title = stringResource(R.string.update_on_open),
            description = stringResource(R.string.update_on_open_text),
            icon = Icons.Default.SystemUpdate,
            checked = uiState.isCheckOnOpenEnabled,
            onCheckedChange = viewModel::setCheckOnOpenEnabled
        )

        val outcome = when (uiState.phase) {
            UpdatePhase.CHECKING -> stringResource(R.string.update_checking)
            UpdatePhase.UP_TO_DATE -> stringResource(R.string.update_up_to_date)
            UpdatePhase.CHECK_FAILED -> stringResource(R.string.update_check_failed)
            else -> null
        }
        SettingsActionItem(
            title = stringResource(R.string.update_check),
            description = listOfNotNull(stringResource(R.string.update_installed, uiState.currentVersion), outcome).joinToString("\n"),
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
