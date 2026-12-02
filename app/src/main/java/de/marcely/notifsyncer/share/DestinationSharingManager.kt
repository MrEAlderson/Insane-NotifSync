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
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                try {
                    resolveMapsUri(urlOrText)
                } catch (e: Exception) {
                    Log.w("DestinationSharing", "Resolving destination failed", e)
                    parseMapsUri(urlOrText)
                }
            }
            launchMapsUri(context, urlOrText, uri)
        }
    }

    /**
     * Short links (maps.app.goo.gl) are Firebase Dynamic Links. If they end up in a browser they
     * show a Firebase error page, so follow the redirects ourselves and open coordinates directly.
     */
    private fun resolveMapsUri(urlOrText: String): Uri {
        var uri = parseMapsUri(urlOrText)
        var hops = 0
        while (hops++ < 6 && isShortLink(uri)) {
            val conn = java.net.URL(uri.toString()).openConnection() as java.net.HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                if (code !in 300..399 || location == null) break
                uri = Uri.parse(java.net.URL(java.net.URL(uri.toString()), location).toString())
            } finally {
                conn.disconnect()
            }
        }

        val s = Uri.decode(uri.toString())
        val coords = Regex("!3d(-?\\d+\\.\\d+)!4d(-?\\d+\\.\\d+)").find(s)?.destructured
            ?: Regex("[?&](?:q|query|destination|ll)=(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)").find(s)?.destructured
            ?: Regex("@(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)").find(s)?.destructured
        if (coords != null) {
            val (lat, lng) = coords
            val name = Regex("/maps/place/([^/@?]+)").find(uri.toString())?.groupValues?.get(1)
                ?.let { Uri.decode(it).replace('+', ' ') }
            val label = if (name != null) "($name)" else ""
            return Uri.parse("geo:$lat,$lng?q=$lat,$lng${Uri.encode(label, "()")}")
        }
        return if (isShortLink(uri)) parseMapsUri(urlOrText) else uri
    }

    private fun isShortLink(uri: Uri): Boolean {
        val host = uri.host?.lowercase() ?: return false
        return host == "maps.app.goo.gl" || host == "goo.gl" || host == "g.co"
    }

    private suspend fun launchMapsUri(context: Context, urlOrText: String, uri: Uri) {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https" && scheme != "geo") {
            Log.w("DestinationSharing", "Rejected unsafe URI scheme: $scheme")
            return
        }

        // Whatever app handles it on this device; may be Google Maps, a patched build of it, or another navigation app.
        val handlers = findHandlerPackages(context, uri)

        // Prefer the virtual display (e.g. a car launcher) over taking over the phone's screen.
        if (app.settingsManager.destinationSharingRootLaunch &&
            withContext(Dispatchers.IO) { launchViaRoot(uri, handlers) }) return
        if (launchOnSecondaryDisplay(context, uri, handlers.firstOrNull())) return

        try {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                handlers.firstOrNull()?.let { setPackage(it) }
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w("DestinationSharing", "Preferred app launch failed, trying fallback ACTION_VIEW", e)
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

    /**
     * Packages that can open the destination, most map-like first: the default `geo:` handler, other
     * `geo:` handlers, then whatever handles the link itself (e.g. a browser). Resolved at runtime so
     * patched or renamed Google Maps builds and other navigation apps work without hardcoding.
     */
    private fun findHandlerPackages(context: Context, uri: Uri): List<String> {
        val pm = context.packageManager
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=destination"))
        val result = LinkedHashSet<String>()
        try {
            pm.resolveActivity(geo, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName?.let { result.add(it) }
            for (intent in listOf(geo, Intent(Intent.ACTION_VIEW, uri))) {
                pm.queryIntentActivities(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                    .forEach { result.add(it.activityInfo.packageName) }
            }
        } catch (e: Exception) {
            Log.w("DestinationSharing", "Resolving handler apps failed", e)
        }
        // "android" is the resolver/chooser, which is no real target
        result.remove("android")
        result.remove(context.packageName)
        return result.toList()
    }

    /**
     * Without root: try the displays visible to us other than the default one. Android only allows
     * this for displays that accept launches from other apps, so a SecurityException just means
     * "not possible here" and we fall back to the normal launch.
     */
    private fun launchOnSecondaryDisplay(context: Context, uri: Uri, pkg: String?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager ?: return false
        for (display in dm.displays) {
            if (display.displayId == android.view.Display.DEFAULT_DISPLAY) continue
            try {
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    pkg?.let { setPackage(it) }
                }
                val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(display.displayId)
                context.startActivity(intent, options.toBundle())
                Log.i("DestinationSharing", "Opened destination on display ${display.displayId}")
                return true
            } catch (e: Exception) {
                Log.d("DestinationSharing", "Launch on display ${display.displayId} not allowed", e)
            }
        }
        return false
    }

    /** With root: find the display one of the handler apps is already running on and start the link there. */
    private fun launchViaRoot(uri: Uri, handlers: List<String>): Boolean {
        return try {
            val (pkg, displayId) = findHandlerDisplayViaRoot(handlers) ?: return false
            val quoted = "'" + uri.toString().replace("'", "'\\''") + "'"
            val result = runSu("am start --display $displayId -a android.intent.action.VIEW -d $quoted -p $pkg")
            Log.i("DestinationSharing", "Root launch of $pkg on display $displayId: ${result.lineSequence().firstOrNull()}")
            result.isNotEmpty() && !result.contains("Error", ignoreCase = true) && !result.contains("Exception")
        } catch (e: Exception) {
            Log.w("DestinationSharing", "Root launch failed", e)
            false
        }
    }

    /** The highest-priority handler that currently has an activity on a non-default display, and that display. */
    private fun findHandlerDisplayViaRoot(handlers: List<String>): Pair<String, Int>? {
        if (handlers.isEmpty()) return null
        val displayHeader = Regex("""Display #(\d+)|Display\{#(\d+)|mDisplayId=(\d+)""")
        val found = HashMap<String, Int>()
        var currentDisplay = 0
        for (line in runSu("dumpsys activity activities").lineSequence()) {
            displayHeader.find(line)?.let { m ->
                currentDisplay = m.groupValues.drop(1).first { it.isNotEmpty() }.toInt()
            }
            if (currentDisplay == 0) continue
            for (pkg in handlers) {
                if (pkg !in found && line.contains("$pkg/")) found[pkg] = currentDisplay
            }
        }
        return handlers.firstNotNullOfOrNull { pkg -> found[pkg]?.let { pkg to it } }
    }

    private fun runSu(command: String): String {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) process.destroy()
        return output
    }

    private fun parseMapsUri(urlOrText: String): Uri {
        val trimmed = urlOrText.trim()
        val urlMatch = Regex("https?://\\S+").find(trimmed)
        if (urlMatch != null) {
            return Uri.parse(urlMatch.value.trimEnd('.', ',', ')', ';'))
        }
        if (trimmed.startsWith("geo:")) {
            return Uri.parse(trimmed)
        }
        return Uri.parse("https://www.google.com/maps/search/?api=1&query=" + Uri.encode(trimmed))
    }
}
