package de.marcely.notifsyncer.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.marcely.notifsyncer.ui.MainViewModel

@Composable
fun PermissionWrapper(viewModel: MainViewModel, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showDialog by remember { mutableStateOf(false) }
    var showBackgroundDialog by remember { mutableStateOf(false) }
    
    // Requested together up front for convenience, but only requiredPermissions gates the
    // dialog below: the others (location/NEARBY_WIFI_DEVICES for discovery, RECORD_AUDIO for
    // voice replies, ACCESS_LOCAL_NETWORK) are optional features that already degrade
    // gracefully when denied, so denying them must never leave the user stuck behind a
    // dialog they can't get past.
    val permissionsToRequest = remember {
        mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.RECORD_AUDIO
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            if (Build.VERSION.SDK_INT >= 35) {
                add("android.permission.ACCESS_LOCAL_NETWORK")
            }
        }.toTypedArray()
    }

    // The only permission actually required for the app's core purpose (showing notifications,
    // including the sync status/mirrored ones) to work at all.
    val requiredPermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyArray()
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        if (results.values.all { it }) {
            if ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) && 
                (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED)) {
                showBackgroundDialog = true
            }
        }
    }

    val backgroundLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    fun checkPermissions() {
        val allGranted = permissionsToRequest.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        val requiredGranted = requiredPermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        val isNotificationListenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

        viewModel.updatePermissionStatus(isNotificationListenerEnabled, allGranted)

        if (!requiredGranted || !isNotificationListenerEnabled) {
            showDialog = true
        } else if ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) &&
                   (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED)) {
            showBackgroundDialog = true
        } else {
            showDialog = false
            showBackgroundDialog = false
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                checkPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("Permissions Required") },
            text = { Text("To sync messages automatically, this app needs Notification access, and ideally Location/Nearby devices for WiFi discovery. Please grant them in the next steps.") },
            confirmButton = {
                Button(onClick = {
                    launcher.launch(permissionsToRequest)
                    if (!NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)) {
                        try {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        } catch (_: Exception) {}
                    }
                }) { Text("Grant") }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) { Text("Not Now") }
            },
        )
    }

    if (showBackgroundDialog) {
        AlertDialog(
            onDismissRequest = { showBackgroundDialog = false },
            title = { Text("Background Location Required") },
            text = { Text("To detect WiFi networks while the app is closed, please set Location permission to 'Allow all the time' in the next screen.") },
            confirmButton = {
                Button(onClick = {
                    showBackgroundDialog = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        backgroundLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    }
                }) { Text("Go to Settings") }
            },
            dismissButton = {
                TextButton(onClick = { showBackgroundDialog = false }) { Text("Later") }
            },
        )
    }

    content()
}
