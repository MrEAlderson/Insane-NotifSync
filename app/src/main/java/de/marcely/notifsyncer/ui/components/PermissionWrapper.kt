package de.marcely.notifsyncer.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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
    var showBatteryDialog by remember { mutableStateOf(false) }
    // Asked once per launch until granted: "Not Now" must not bring it back on every resume.
    var batteryDialogDismissed by rememberSaveable { mutableStateOf(false) }
    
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

    // Background location is no longer requested here: only the Wi-Fi Whitelist auto-start mode
    // needs it, so BackgroundLocationPrompt asks for it when that mode is selected.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ -> }

    fun checkPermissions() {
        val allGranted = permissionsToRequest.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        val requiredGranted = requiredPermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        val isNotificationListenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

        viewModel.updatePermissionStatus(isNotificationListenerEnabled, allGranted)

        showDialog = !requiredGranted || !isNotificationListenerEnabled

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        showBatteryDialog = !powerManager.isIgnoringBatteryOptimizations(context.packageName)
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

    // After the permissions dialog, never on top of it.
    if (showBatteryDialog && !showDialog && !batteryDialogDismissed) {
        AlertDialog(
            onDismissRequest = { batteryDialogDismissed = true },
            title = { Text("Stay connected") },
            text = { Text("Battery optimisation pauses the app while the screen is off, which disconnects your devices. Allow the app to run in the background to keep the connection.") },
            confirmButton = {
                Button(onClick = {
                    batteryDialogDismissed = true
                    requestBatteryExemption(context)
                }) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = { batteryDialogDismissed = true }) { Text("Not Now") }
            },
        )
    }

    content()
}

@SuppressLint("BatteryLife")
private fun requestBatteryExemption(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        )
    } catch (_: Exception) {
        // Some head units don't have the request screen; the list may still be there.
        try {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {}
    }
}

/**
 * Shown under the Wi-Fi Whitelist auto-start option. Reading the SSID while the app is in the
 * background needs location "Allow all the time" (API 29+); without it the SSID reads as
 * "<unknown ssid>" and the whitelist can never match.
 */
@Composable
fun BackgroundLocationPrompt() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    var fineGranted by remember { mutableStateOf(granted(Manifest.permission.ACCESS_FINE_LOCATION)) }
    var backgroundGranted by remember { mutableStateOf(granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                fineGranted = granted(Manifest.permission.ACCESS_FINE_LOCATION)
                backgroundGranted = granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val backgroundLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        backgroundGranted = it
    }
    // Android only allows asking for background location once foreground location is granted.
    val fineLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        fineGranted = it
        if (it) backgroundLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }

    if (backgroundGranted) return

    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Text(
            "Wi-Fi Whitelist needs location access set to \"Allow all the time\" to read the Wi-Fi name while the app is closed.",
            style = MaterialTheme.typography.bodyMedium
        )
        Button(
            onClick = {
                if (fineGranted) backgroundLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                else fineLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
            },
            modifier = Modifier.padding(top = 8.dp)
        ) { Text("Allow location") }
    }
}
