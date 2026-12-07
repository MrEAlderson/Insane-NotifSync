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
import de.marcely.notifsyncer.share.maps.MapsLinks
import de.marcely.notifsyncer.share.maps.ShortLinks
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
            openDestination(urlOrText)
        }
    }

    /** Opens the destination in [urlOrText] in maps, wherever the settings want it. */
    fun openDestination(urlOrText: String) {
        val context: Context = app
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
        val link = parseMapsUri(urlOrText).toString()
        val resolved = ShortLinks.follow(link)
        MapsLinks.pointOf(resolved)?.let { return Uri.parse(it) }
        return Uri.parse(if (MapsLinks.isShortLink(resolved)) link else resolved)
    }

    private suspend fun launchMapsUri(context: Context, urlOrText: String, uri: Uri) {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https" && scheme != "geo") {
            Log.w("DestinationSharing", "Rejected unsafe URI scheme: $scheme")
            return
        }

        // Whatever app handles it on this device; may be Google Maps, a patched build of it, or another navigation app.
        val handlers = findHandlerPackages(context, uri)

        // A link no geo app claims must not be forced into one of them.
        val handler = handlers.firstOrNull { canOpen(context, uri, it) }

        // Prefer the virtual display (e.g. a car launcher) over taking over the phone's screen.
        var carLauncher = false
        if (app.settingsManager.destinationSharingRootLaunch) {
            if (offerToDriveByAuto(context, uri)) return
            if (withContext(Dispatchers.IO) { launchViaRoot(uri, handlers) }) return
            carLauncher = withContext(Dispatchers.IO) { mayShowCarScreens(context) }
        }
        // Between DriveBy-Auto's car screens a phone app has no place: it opens on the phone instead.
        if (!carLauncher && launchOnSecondaryDisplay(context, uri, handler)) return

        try {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                handler?.let { setPackage(it) }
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

    private fun canOpen(context: Context, uri: Uri, pkg: String): Boolean =
        context.packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg), 0) != null

    /** Whether one of DriveBy-Auto's car screens took the destination. */
    private suspend fun offerToDriveByAuto(context: Context, uri: Uri): Boolean {
        if (!DriveByAuto.isInstalled(context)) return false
        val destination = MapsLinks.destinationOf(uri.toString()) ?: return false
        val answer = withContext(Dispatchers.IO) {
            try {
                DriveByAuto.offer(destination, ::runSu)
            } catch (e: Exception) {
                Log.w("DestinationSharing", "Offering the destination to DriveBy-Auto failed", e)
                DriveByAuto.Answer.UNAVAILABLE
            }
        }
        if (answer == DriveByAuto.Answer.NOT_LISTENING) {
            Toast.makeText(context, "To navigate in DriveBy-Auto, turn on \"Assistant commands in car apps\" there.", Toast.LENGTH_LONG).show()
        }
        return answer == DriveByAuto.Answer.TAKEN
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
            val result = runSu("am start --display $displayId -a android.intent.action.VIEW -d ${DriveByAuto.quote(uri.toString())} -p $pkg")
            Log.i("DestinationSharing", "Root launch of $pkg on display $displayId: ${result.lineSequence().firstOrNull()}")
            result.isNotEmpty() && !result.contains("Error", ignoreCase = true) && !result.contains("Exception")
        } catch (e: Exception) {
            Log.w("DestinationSharing", "Root launch failed", e)
            false
        }
    }

    /** Whether DriveBy-Auto has a car screen on a virtual display, or root doesn't let us find out. */
    private fun mayShowCarScreens(context: Context): Boolean {
        if (!DriveByAuto.isInstalled(context)) return false
        return try {
            val dump = runSu(ActivityDump.COMMAND)
            val displays = ActivityDump.displaysOf(dump, DriveByAuto.PACKAGE)
            "Display #" !in dump || displays.any { it != 0 }
        } catch (e: Exception) {
            Log.w("DestinationSharing", "Looking for car screens failed", e)
            true
        }
    }

    /** The highest-priority handler that currently has an activity on a non-default display, and that display. */
    private fun findHandlerDisplayViaRoot(handlers: List<String>): Pair<String, Int>? {
        if (handlers.isEmpty()) return null
        val dump = runSu(ActivityDump.COMMAND)
        return handlers.firstNotNullOfOrNull { pkg ->
            ActivityDump.displaysOf(dump, pkg).firstOrNull { it != 0 }?.let { pkg to it }
        }
    }

    private fun runSu(command: String): String {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        // The timed wait needs Android 8; the output has ended by now, so waiting is short anyway.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) process.waitFor()
        else if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) process.destroy()
        return output
    }

    private fun parseMapsUri(urlOrText: String): Uri {
        val trimmed = urlOrText.trim()
        // Among several addresses, the one of a maps service is the destination.
        MapsLinks.findIn(trimmed).firstOrNull()?.let { return Uri.parse(it) }
        val urlMatch = Regex("https?://\\S+").find(trimmed)
        if (urlMatch != null) {
            return Uri.parse(MapsLinks.normalize(urlMatch.value.trimEnd('.', ',', ')', ';')))
        }
        if (trimmed.startsWith("geo:")) {
            return Uri.parse(trimmed)
        }
        return Uri.parse("https://www.google.com/maps/search/?api=1&query=" + Uri.encode(trimmed))
    }
}
