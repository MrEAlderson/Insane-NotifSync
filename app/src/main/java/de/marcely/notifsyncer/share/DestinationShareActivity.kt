package de.marcely.notifsyncer.share

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.security.SecurityManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class DestinationShareActivity : ComponentActivity() {

    companion object {
        const val EXTRA_TARGET_DEVICE_ID = "de.marcely.notifsyncer.extra.TARGET_DEVICE_ID"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as MessengerApp
        if (app.securityManager.isLoaded) {
            share(app)
            return
        }
        // Sharing started the app: the paired devices are still being loaded.
        lifecycleScope.launch {
            withTimeoutOrNull(5_000) { app.securityManager.awaitLoaded() }
            share(app)
        }
    }

    private fun share(app: MessengerApp) {
        if (!app.settingsManager.canSendDestinations) {
            Toast.makeText(this, R.string.destination_sending_disabled, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val sharedText = extractSharedText(intent)
        if (sharedText.isNullOrBlank()) {
            Toast.makeText(this, R.string.destination_none_found, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val targetDeviceId = intent.getStringExtra(EXTRA_TARGET_DEVICE_ID)
        val devices = app.securityManager.getAuthorizedDevices()

        if (devices.isEmpty()) {
            Toast.makeText(this, R.string.destination_no_devices, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        if (targetDeviceId != null) {
            if (!app.securityManager.isDeviceAuthorized(targetDeviceId)) {
                Toast.makeText(this, R.string.destination_not_authorized, Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            val targetDeviceName = app.securityManager.getDeviceName(targetDeviceId)
            app.destinationSharingManager.queueDestination(targetDeviceId, sharedText)
            Toast.makeText(this, getString(R.string.destination_queued, targetDeviceName), Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        if (devices.size == 1) {
            val device = devices.first()
            app.destinationSharingManager.queueDestination(device.id, sharedText)
            Toast.makeText(this, getString(R.string.destination_queued, device.name), Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    DevicePickerSheet(
                        devices = devices,
                        onDeviceSelected = { device ->
                            app.destinationSharingManager.queueDestination(device.id, sharedText)
                            Toast.makeText(this, getString(R.string.destination_queued, device.name), Toast.LENGTH_SHORT).show()
                            finish()
                        },
                        onDismiss = { finish() }
                    )
                }
            }
        }
    }

    private fun extractSharedText(intent: Intent): String? {
        if (intent.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!text.isNullOrBlank()) return text
            val stream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (stream != null) return stream.toString()
            return intent.dataString
        }
        return intent.dataString
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DevicePickerSheet(
    devices: List<SecurityManager.DeviceInfo>,
    onDeviceSelected: (SecurityManager.DeviceInfo) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(stringResource(R.string.destination_select_device), style = MaterialTheme.typography.titleLarge)
            Spacer(modifier = Modifier.height(16.dp))
            LazyColumn {
                items(devices) { device ->
                    ListItem(
                        headlineContent = { Text(device.name) },
                        modifier = Modifier.clickable { onDeviceSelected(device) }
                    )
                }
            }
        }
    }
}
