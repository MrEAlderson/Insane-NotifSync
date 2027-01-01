package de.marcely.notifsyncer.ui.components.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.AssistChip
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.assistant.AssistantActionsProvider
import de.marcely.notifsyncer.ui.MainViewModel

/**
 * DriveBy-Auto's assistant actions: what they are, what each device does with them, and what the
 * phone needs to carry them out.
 */
@Composable
fun AssistantActionsSettingsUI(viewModel: MainViewModel, enabled: Boolean) {
    val context = LocalContext.current
    val forward by viewModel.assistantActionsForward.collectAsStateWithLifecycle()
    val receive by viewModel.assistantActionsReceive.collectAsStateWithLifecycle()
    // Looked at again whenever the user comes back (from Android's settings, say).
    var checks by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        checks++
        onPauseOrDispose {}
    }
    val driveByAutoInstalled = remember(checks) {
        AssistantActionsProvider.certDigest(context, AssistantActionsProvider.DRIVE_BY_AUTO) != null
    }
    val canSendSms = remember(checks) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
    }
    val canOpenClock = remember(checks) { Settings.canDrawOverlays(context) }
    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { checks++ }

    // One role per device. Both on (the old default) counts as what fits this device.
    val inCar = when {
        forward && !receive -> true
        receive && !forward -> false
        else -> driveByAutoInstalled
    }

    Column(modifier = Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.38f)) {
        Text(
            stringResource(R.string.assistant_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )

        SettingsHeader(stringResource(R.string.assistant_this_device))
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            SegmentedButton(
                selected = inCar,
                onClick = { viewModel.setAssistantActionsRole(inCar = true) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(0, 2),
                icon = { SegmentedButtonDefaults.Icon(inCar) { Icon(Icons.Default.DirectionsCar, null, Modifier.size(18.dp)) } }
            ) { Text(stringResource(R.string.assistant_in_car)) }
            SegmentedButton(
                selected = !inCar,
                onClick = { viewModel.setAssistantActionsRole(inCar = false) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(1, 2),
                icon = { SegmentedButtonDefaults.Icon(!inCar) { Icon(Icons.Default.Smartphone, null, Modifier.size(18.dp)) } }
            ) { Text(stringResource(R.string.assistant_my_phone)) }
        }
        Text(
            if (inCar) stringResource(R.string.assistant_in_car_text)
            else stringResource(R.string.assistant_my_phone_text),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        if (inCar && !driveByAutoInstalled) {
            Text(
                stringResource(R.string.assistant_not_installed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            )
        }

        if (!inCar) {
            PermissionRow(
                title = stringResource(R.string.assistant_sms),
                granted = canSendSms,
                missing = stringResource(R.string.assistant_sms_missing),
                icon = Icons.Default.Sms,
                enabled = enabled,
                onAllow = { smsPermission.launch(Manifest.permission.SEND_SMS) }
            )
            PermissionRow(
                title = stringResource(R.string.assistant_clock),
                granted = canOpenClock,
                missing = stringResource(R.string.assistant_clock_missing),
                icon = Icons.Default.Layers,
                enabled = enabled,
                onAllow = {
                    de.marcely.notifsyncer.utils.SystemScreens.openOverlayPermission(context)
                }
            )
        }

        ProjectLinks()
    }
}

/** The two apps that work together here, each on GitHub. */
@Composable
private fun ProjectLinks() {
    val context = LocalContext.current
    fun open(url: String) = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    OutlinedCard(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(stringResource(R.string.assistant_together), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.assistant_together_text),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = { open(DRIVE_BY_AUTO_URL) },
                    label = { Text("DriveBy-Auto") },
                    leadingIcon = { Icon(Icons.Default.DirectionsCar, null, Modifier.size(18.dp)) },
                    trailingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(16.dp)) }
                )
                AssistChip(
                    onClick = { open(NOTIF_SYNC_URL) },
                    label = { Text("Insane NotifSync") },
                    leadingIcon = { Icon(Icons.Default.Smartphone, null, Modifier.size(18.dp)) },
                    trailingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(16.dp)) }
                )
            }
        }
    }
}

private const val DRIVE_BY_AUTO_URL = "https://github.com/MrEAlderson/DriveBy-Auto"
private const val NOTIF_SYNC_URL = "https://github.com/MrEAlderson/Insane-NotifSync"

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    missing: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean,
    onAllow: () -> Unit
) {
    SettingsActionItem(
        title = title,
        description = if (granted) stringResource(R.string.allowed) else missing,
        icon = icon,
        action = {
            if (granted) Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.allowed), tint = MaterialTheme.colorScheme.primary)
            else FilledTonalButton(onClick = onAllow, enabled = enabled) { Text(stringResource(R.string.allow)) }
        },
        onClick = { if (!granted && enabled) onAllow() }
    )
}

