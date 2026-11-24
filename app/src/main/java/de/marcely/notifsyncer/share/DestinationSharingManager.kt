package de.marcely.notifsyncer.share

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.network.NetPacket
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap

class DestinationSharingManager(private val app: MessengerApp) {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    data class QueuedDestination(
        val targetDeviceId: String,
        val targetDeviceName: String,
        val urlOrText: String,
        val queuedAt: Long = System.currentTimeMillis(),
        val expiresAt: Long
    )

    private val queuedDestinations = ConcurrentHashMap<String, QueuedDestination>()
    private val timeoutJobs = ConcurrentHashMap<String, Job>()

    companion object {
        const val DESTINATION_SHARING_NOTIFICATION_ID = 200
        const val CHANNEL_ID = "destination_sharing"
        const val ACTION_CANCEL_DESTINATION_SHARING = "de.marcely.notifsyncer.ACTION_CANCEL_DESTINATION_SHARING"
    }

    fun init() {
        createNotificationChannel()
        updateShortcuts()

        // Observe connected peers to send queued destinations when target device connects
        scope.launch {
            app.connectionManager.connectedPeers.collect { connectedSet ->
                if (!app.settingsManager.destinationSharingEnabled) return@collect
                for (deviceId in connectedSet) {
                    val queued = queuedDestinations[deviceId]
                    if (queued != null) {
                        sendQueuedDestination(queued)
                    }
                }
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Destination Sharing",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Notifications for active destination sharing operations"
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    fun updateShortcuts() {
        if (!app.settingsManager.destinationSharingEnabled) {
            ShortcutManagerCompat.removeAllDynamicShortcuts(app)
            return
        }

        val devices = app.securityManager.getAuthorizedDevices()
        if (devices.isEmpty()) {
            ShortcutManagerCompat.removeAllDynamicShortcuts(app)
            return
        }

        val shortcuts = devices.map { device ->
            val intent = Intent(app, DestinationShareActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "text/plain"
                putExtra(DestinationShareActivity.EXTRA_TARGET_DEVICE_ID, device.id)
            }
            ShortcutInfoCompat.Builder(app, "dest_share_${device.id}")
                .setShortLabel(device.name)
                .setLongLabel("Send destination to ${device.name}")
                .setIcon(IconCompat.createWithResource(app, R.drawable.ic_notification))
                .setIntent(intent)
                .setCategories(setOf("de.marcely.notifsyncer.category.SHARE_DESTINATION"))
                .setLongLived(true)
                .build()
        }

        ShortcutManagerCompat.setDynamicShortcuts(app, shortcuts)
    }

    fun queueDestination(targetDeviceId: String, urlOrText: String) {
        if (!app.settingsManager.destinationSharingEnabled) return
        val deviceName = app.securityManager.getDeviceName(targetDeviceId)
        val timeoutMinutes = app.settingsManager.destinationSharingTimeoutMinutes
        val expiresAt = System.currentTimeMillis() + (timeoutMinutes * 60 * 1000L)

        val item = QueuedDestination(
            targetDeviceId = targetDeviceId,
            targetDeviceName = deviceName,
            urlOrText = urlOrText,
            expiresAt = expiresAt
        )

        // Silently replace any existing queued item for this device
        queuedDestinations[targetDeviceId] = item

        // Schedule / reset auto-cancel timeout
        timeoutJobs[targetDeviceId]?.cancel()
        timeoutJobs[targetDeviceId] = scope.launch {
            delay(timeoutMinutes * 60 * 1000L)
            if (queuedDestinations.remove(targetDeviceId) != null) {
                Log.i("DestinationSharing", "Destination share for $targetDeviceId timed out.")
                updateNotification()
            }
        }

        // Check if device is already connected
        val isConnected = app.connectionManager.currentPeerId == targetDeviceId ||
                app.connectionManager.connectedPeers.value.contains(targetDeviceId)

        if (isConnected) {
            sendQueuedDestination(item)
        } else {
            updateNotification()
        }
    }

    private fun sendQueuedDestination(item: QueuedDestination) {
        scope.launch {
            // Display syncing state in notification briefly
            updateNotification(syncingDeviceName = item.targetDeviceName)

            app.connectionManager.sendEvent(NetPacket.SharedDestination(item.urlOrText))

            // Remove from queue after sending
            queuedDestinations.remove(item.targetDeviceId)
            timeoutJobs.remove(item.targetDeviceId)?.cancel()

            delay(1000)
            updateNotification()
        }
    }

    private fun updateNotification(syncingDeviceName: String? = null) {
        if (queuedDestinations.isEmpty() && syncingDeviceName == null) {
            notificationManager.cancel(DESTINATION_SHARING_NOTIFICATION_ID)
            return
        }

        val cancelIntent = Intent(app, DestinationSharingCancelReceiver::class.java).apply {
            action = ACTION_CANCEL_DESTINATION_SHARING
        }
        val cancelPendingIntent = PendingIntent.getBroadcast(
            app,
            0,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusText = when {
            syncingDeviceName != null -> "Syncing destination to $syncingDeviceName..."
            queuedDestinations.size == 1 -> {
                val targetName = queuedDestinations.values.first().targetDeviceName
                "Waiting for $targetName to connect..."
            }
            else -> "Waiting for ${queuedDestinations.size} target devices to connect..."
        }

        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Destination Sharing")
            .setContentText(statusText)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(R.drawable.ic_notification, "Cancel", cancelPendingIntent)
            .build()

        notificationManager.notify(DESTINATION_SHARING_NOTIFICATION_ID, notification)
    }

    fun cancelAll() {
        queuedDestinations.clear()
        timeoutJobs.values.forEach { it.cancel() }
        timeoutJobs.clear()
        notificationManager.cancel(DESTINATION_SHARING_NOTIFICATION_ID)
    }

    fun handleIncomingSharedDestination(event: NetPacket.SharedDestination) {
        if (!app.settingsManager.destinationSharingEnabled) {
            Log.i("DestinationSharing", "Ignored shared destination: destination sharing is disabled.")
            return
        }
        scope.launch(Dispatchers.Main) {
            val urlOrText = event.urlOrText
            Toast.makeText(app, "Received shared destination", Toast.LENGTH_SHORT).show()
            openDestinationInMaps(app, urlOrText)
        }
    }

    private fun openDestinationInMaps(context: Context, urlOrText: String) {
        val uri = parseMapsUri(urlOrText)
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https" && scheme != "geo") {
            Log.w("DestinationSharing", "Rejected unsafe URI scheme: $scheme")
            return
        }

        try {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                setPackage("com.google.android.apps.maps")
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w("DestinationSharing", "Google Maps package launch failed, trying fallback ACTION_VIEW", e)
            try {
                val fallbackIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallbackIntent)
            } catch (e2: Exception) {
                Log.e("DestinationSharing", "Failed to launch maps intent for: $urlOrText", e2)
            }
        }
    }

    private fun parseMapsUri(urlOrText: String): Uri {
        val trimmed = urlOrText.trim()
        val urlMatch = Regex("https?://[\\w\\.\\-%/\\?=&+#]+").find(trimmed)
        if (urlMatch != null) {
            return Uri.parse(urlMatch.value)
        }
        if (trimmed.startsWith("geo:")) {
            return Uri.parse(trimmed)
        }
        return Uri.parse("https://www.google.com/maps/search/?api=1&query=" + Uri.encode(trimmed))
    }
}
