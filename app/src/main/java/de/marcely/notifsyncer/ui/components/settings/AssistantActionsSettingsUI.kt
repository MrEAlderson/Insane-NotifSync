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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
            "Ask DriveBy-Auto's assistant in the car for an alarm, a timer or a text message, " +
                "and your phone does it. Turn this on on both devices.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )

        SettingsHeader("This device is")
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            SegmentedButton(
                selected = inCar,
                onClick = { viewModel.setAssistantActionsRole(inCar = true) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(0, 2),
                icon = { SegmentedButtonDefaults.Icon(inCar) { Icon(Icons.Default.DirectionsCar, null, Modifier.size(18.dp)) } }
            ) { Text("In the car") }
            SegmentedButton(
                selected = !inCar,
                onClick = { viewModel.setAssistantActionsRole(inCar = false) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(1, 2),
                icon = { SegmentedButtonDefaults.Icon(!inCar) { Icon(Icons.Default.Smartphone, null, Modifier.size(18.dp)) } }
            ) { Text("My phone") }
        }
        Text(
            if (inCar) "Passes the assistant's requests on to your phone."
            else "Does what the assistant in the car was asked for.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        if (inCar && !driveByAutoInstalled) {
            Text(
                "DriveBy-Auto isn't installed on this device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            )
        }

        if (!inCar) {
            PermissionRow(
                title = "Send text messages",
                granted = canSendSms,
                missing = "Needed for texts you dictate in the car.",
                icon = Icons.Default.Sms,
                enabled = enabled,
                onAllow = { smsPermission.launch(Manifest.permission.SEND_SMS) }
            )
            PermissionRow(
                title = "Start alarms right away",
                granted = canOpenClock,
                missing = "Without \"Display over other apps\", you tap a notification to finish them.",
                icon = Icons.Default.Layers,
                enabled = enabled,
                onAllow = {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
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
            Text("Works together", style = MaterialTheme.typography.titleSmall)
            Text(
                "DriveBy-Auto runs in the car, Insane NotifSync connects it to your phone.",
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
        description = if (granted) "Allowed" else missing,
        icon = icon,
        action = {
            if (granted) Icon(Icons.Default.CheckCircle, contentDescription = "Allowed", tint = MaterialTheme.colorScheme.primary)
            else FilledTonalButton(onClick = onAllow, enabled = enabled) { Text("Allow") }
        },
        onClick = { if (!granted && enabled) onAllow() }
    )
}

