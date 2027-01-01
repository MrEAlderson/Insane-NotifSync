package de.marcely.notifsyncer.share

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.network.ConnectionManager
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.share.maps.MapsLinks
import de.marcely.notifsyncer.share.maps.ShortLinks
import de.marcely.notifsyncer.utils.supervisedScope
import de.marcely.notifsyncer.utils.RootShell
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap

class DestinationSharingManager(private val app: MessengerApp) {
    private val scope = supervisedScope("DestinationSharing", Dispatchers.Main)
    /** Shortcuts are updated one after another, each time as the settings are by then. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val shortcutUpdates = Dispatchers.IO.limitedParallelism(1)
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
    /** Devices whose queued destination was sent and not yet answered. */
    private val awaitingReply: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var lastReceivedTimestamp = 0L

    companion object {
        private val RETRY_PAUSES_MS = longArrayOf(1_000, 3_000, 6_000)
        const val DESTINATION_SHARING_NOTIFICATION_ID = 200
        const val CHANNEL_ID = "destination_sharing"
        const val RECEIVED_NOTIFICATION_ID = 201
        const val RECEIVED_CHANNEL_ID = "destination_received"
        const val FAILED_NOTIFICATION_ID = 202
        const val FAILED_CHANNEL_ID = "destination_failed"
        const val ACTION_CANCEL_DESTINATION_SHARING = "de.marcely.notifsyncer.ACTION_CANCEL_DESTINATION_SHARING"
    }

    fun init() {
        createNotificationChannel()
        updateShortcuts()

        // Observe connected peers to send queued destinations when target device connects
        scope.launch {
            app.connectionManager.connectedPeers.collect { connectedSet ->
                if (!app.settingsManager.canSendDestinations) return@collect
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
                app.getString(R.string.settings_destination),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = app.getString(R.string.destination_channel_text)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    /** In the background: it asks several system services, and needs the pairings loaded. */
    fun updateShortcuts() {
        scope.launch(shortcutUpdates) {
            try {
                app.securityManager.awaitLoaded()
                updateShortcutsNow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only the share sheet lacks its entries then.
                Log.e("DestinationSharing", "Updating the shortcuts failed", e)
            }
        }
    }

    private fun updateShortcutsNow() {
        val canSend = app.settingsManager.canSendDestinations
        // The entry in the share sheet only exists while this device sends destinations.
        val component = ComponentName(app, DestinationShareActivity::class.java)
        val wanted = if (canSend) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        if (app.packageManager.getComponentEnabledSetting(component) != wanted) {
            app.packageManager.setComponentEnabledSetting(component, wanted, PackageManager.DONT_KILL_APP)
        }
        if (!canSend) {
            ShortcutManagerCompat.removeAllDynamicShortcuts(app)
            return
        }

        // More than Android allows would be an error.
        val devices = app.securityManager.getAuthorizedDevices().take(ShortcutManagerCompat.getMaxShortcutCountPerActivity(app))
        if (devices.isEmpty()) {
            ShortcutManagerCompat.removeAllDynamicShortcuts(app)
            return
        }

        val shortcuts = devices.map { device ->
            // A shortcut without a name is an error, and the name is what the other device says.
            val name = device.name.ifBlank { app.getString(R.string.device_paired) }
            val intent = Intent(app, DestinationShareActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "text/plain"
                putExtra(DestinationShareActivity.EXTRA_TARGET_DEVICE_ID, device.id)
            }
            ShortcutInfoCompat.Builder(app, "dest_share_${device.id}")
                .setShortLabel(name)
                .setLongLabel(app.getString(R.string.destination_send_to, name))
                .setIcon(IconCompat.createWithResource(app, R.drawable.ic_notification))
                .setIntent(intent)
                .setCategories(setOf("de.marcely.notifsyncer.category.SHARE_DESTINATION"))
                .setLongLived(true)
                .build()
        }

        ShortcutManagerCompat.setDynamicShortcuts(app, shortcuts)
    }

    fun queueDestination(targetDeviceId: String, urlOrText: String) {
        if (!app.settingsManager.canSendDestinations) return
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
        awaitingReply.remove(targetDeviceId)
        notificationManager.cancel(targetDeviceId, FAILED_NOTIFICATION_ID)

        // Schedule / reset auto-cancel timeout
        timeoutJobs[targetDeviceId]?.cancel()
        timeoutJobs[targetDeviceId] = scope.launch {
            delay(timeoutMinutes * 60 * 1000L)
            val sent = targetDeviceId in awaitingReply
            if (queuedDestinations.remove(targetDeviceId) != null) {
                Log.i("DestinationSharing", "Destination share for $targetDeviceId timed out.")
                awaitingReply.remove(targetDeviceId)
                updateNotification()
                reportFailure(
                    item,
                    if (sent) app.getString(R.string.destination_not_confirmed, deviceName)
                    else app.resources.getQuantityString(R.plurals.destination_not_connected, timeoutMinutes, timeoutMinutes, deviceName)
                )
            }
        }

        // Only a verified connection counts: anything sent before that is blocked and would be lost.
        if (app.connectionManager.connectedPeers.value.contains(targetDeviceId)) {
            sendQueuedDestination(item)
        } else {
            updateNotification()
        }
    }

    private fun sendQueuedDestination(item: QueuedDestination) {
        scope.launch {
            // Replaced, cancelled or timed out in the meantime.
            if (queuedDestinations[item.targetDeviceId] !== item) return@launch

            // Display syncing state in notification briefly
            updateNotification(syncingDeviceName = item.targetDeviceName)

            val answers = app.connectionManager.peerSupports(ConnectionManager.FEATURE_DESTINATION_RESULT)
            if (answers) awaitingReply.add(item.targetDeviceId)
            app.connectionManager.sendEvent(NetPacket.SharedDestination(item.urlOrText, item.queuedAt))
            // Older versions don't answer: sent is all there is to know. Otherwise it stays queued
            // until the answer (or the timeout), and is sent again should the device reconnect.
            if (!answers) removeFromQueue(item.targetDeviceId)

            delay(1000)
            updateNotification()
        }
    }

    fun handleSharedDestinationResult(event: NetPacket.SharedDestinationResult) {
        scope.launch {
            val item = queuedDestinations.values.firstOrNull { it.queuedAt == event.timestamp } ?: return@launch
            removeFromQueue(item.targetDeviceId)
            updateNotification()
            if (!event.accepted) {
                reportFailure(item, app.getString(R.string.destination_receiving_off, item.targetDeviceName))
            }
        }
    }

    private fun removeFromQueue(targetDeviceId: String) {
        queuedDestinations.remove(targetDeviceId)
        awaitingReply.remove(targetDeviceId)
        timeoutJobs.remove(targetDeviceId)?.cancel()
    }

    private fun reportFailure(item: QueuedDestination, reason: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager.createNotificationChannel(
                NotificationChannel(FAILED_CHANNEL_ID, app.getString(R.string.destination_channel_failed), NotificationManager.IMPORTANCE_HIGH)
            )
        }
        notificationManager.notify(
            item.targetDeviceId,
            FAILED_NOTIFICATION_ID,
            NotificationCompat.Builder(app, FAILED_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(app.getString(R.string.destination_not_received))
                .setContentText(reason)
                .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
        )
        Toast.makeText(app, reason, Toast.LENGTH_LONG).show()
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
            syncingDeviceName != null -> app.getString(R.string.destination_syncing, syncingDeviceName)
            awaitingReply.containsAll(queuedDestinations.keys) && queuedDestinations.size == 1 ->
                app.getString(R.string.destination_waiting_confirm, queuedDestinations.values.first().targetDeviceName)
            queuedDestinations.size == 1 -> {
                val targetName = queuedDestinations.values.first().targetDeviceName
                app.getString(R.string.destination_waiting_connect, targetName)
            }
            else -> app.resources.getQuantityString(R.plurals.destination_waiting_many, queuedDestinations.size, queuedDestinations.size)
        }

        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(app.getString(R.string.settings_destination))
            .setContentText(statusText)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(R.drawable.ic_notification, app.getString(R.string.cancel), cancelPendingIntent)
            .build()

        notificationManager.notify(DESTINATION_SHARING_NOTIFICATION_ID, notification)
    }

    fun cancelAll() {
        queuedDestinations.clear()
        awaitingReply.clear()
        timeoutJobs.values.forEach { it.cancel() }
        timeoutJobs.clear()
        notificationManager.cancel(DESTINATION_SHARING_NOTIFICATION_ID)
    }

    fun handleIncomingSharedDestination(event: NetPacket.SharedDestination) {
        val accepted = app.settingsManager.canReceiveDestinations
        // Tell the sender either way, so it doesn't assume a rejected destination arrived.
        if (app.connectionManager.peerSupports(ConnectionManager.FEATURE_DESTINATION_RESULT)) {
            app.connectionManager.sendEvent(NetPacket.SharedDestinationResult(event.timestamp, accepted))
        }
        if (!accepted) {
            Log.i("DestinationSharing", "Rejected shared destination: receiving destinations is disabled.")
            return
        }
        scope.launch(Dispatchers.Main) {
            // Sent again if our answer got lost with the connection: open it only once.
            if (event.timestamp == lastReceivedTimestamp) return@launch
            lastReceivedTimestamp = event.timestamp
            val urlOrText = event.urlOrText
            recordInHistory(urlOrText)
            Toast.makeText(app, R.string.destination_received_shared, Toast.LENGTH_SHORT).show()
            openDestination(urlOrText)
        }
    }

    /** Remembers a place another device sent, if the location history is on. */
    fun recordInHistory(urlOrText: String, sender: String? = null) {
        if (!app.settingsManager.locationHistoryEnabled) return
        val name = sender ?: app.connectionManager.currentPeerId?.let { app.securityManager.getDeviceName(it) } ?: app.getString(R.string.device_other)
        app.locationHistory.record(urlOrText, name, app.settingsManager.locationHistoryDays)
    }

    /** Opens the destination in [urlOrText] in maps, wherever the settings want it. */
    fun openDestination(urlOrText: String) {
        val context: Context = app
        scope.launch {
            val uri = resolveWithRetries(urlOrText)
            if (uri == null) {
                // The short link itself leads nowhere but to an error page in a browser.
                Toast.makeText(context, R.string.destination_link_failed, Toast.LENGTH_LONG).show()
                return@launch
            }
            launchMapsUri(context, urlOrText, uri)
        }
    }

    /**
     * The address to open for [urlOrText], null for a short link that couldn't be followed. A link
     * Maps has only just made for sharing can be unknown (HTTP 404) for a moment: asked again.
     */
    private suspend fun resolveWithRetries(urlOrText: String): Uri? {
        var pauses = 0
        while (true) {
            try {
                return withContext(Dispatchers.IO) { resolveMapsUri(urlOrText) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("DestinationSharing", "Resolving destination failed", e)
                if (pauses == RETRY_PAUSES_MS.size) break
                delay(RETRY_PAUSES_MS[pauses++])
            }
        }
        return parseMapsUri(urlOrText).takeUnless { MapsLinks.isShortLink(it.toString()) }
    }

    /**
     * Short links (maps.app.goo.gl) are Firebase Dynamic Links. If they end up in a browser they
     * show a Firebase error page, so follow the redirects ourselves and open coordinates directly.
     */
    private fun resolveMapsUri(urlOrText: String): Uri {
        val link = parseMapsUri(urlOrText).toString()
        val resolved = ShortLinks.follow(link)
        MapsLinks.pointOf(resolved)?.let { return Uri.parse(it) }
        // A route from somewhere else: Maps can only start guidance from where you are.
        MapsLinks.routeFromHere(resolved)?.let { return Uri.parse(it) }
        return Uri.parse(if (MapsLinks.isShortLink(resolved)) link else resolved)
    }

    private suspend fun launchMapsUri(context: Context, urlOrText: String, uri: Uri) {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https" && scheme != "geo") {
            Log.w("DestinationSharing", "Rejected unsafe URI scheme: $scheme")
            return
        }

        // Whatever app handles it on this device; may be Google Maps, a patched build of it, or another navigation app.
        var effectiveUri = uri
        var handlers = findHandlerPackages(context, uri)
        // A link no geo app claims must not be forced into one of them, nor into an app that merely
        // claims every web link (browsers, app managers).
        var handler = specificHandler(context, uri, handlers)

        // No map app claims the web link: try its destination as the `geo:` address (or, with stops
        // on the way, `google.navigation:`), which one does. It carries the points, names and every
        // stop of the link; only if an app takes it is it used, else the link itself stays.
        if (handler == null && (scheme == "http" || scheme == "https")) {
            MapsLinks.destinationOf(uri.toString())?.let(Uri::parse)?.let { converted ->
                val convertedHandlers = findHandlerPackages(context, converted)
                specificHandler(context, converted, convertedHandlers)?.let {
                    effectiveUri = converted
                    handlers = convertedHandlers
                    handler = it
                }
            }
        }

        val root = app.settingsManager.destinationSharingRootLaunch
        // A car screen of DriveBy-Auto on show takes it directly; it reads the destination out of the original link.
        if (offerToDriveByAuto(context, uri, root)) return
        if (root && withContext(Dispatchers.IO) { launchViaRoot(effectiveUri, handlers) }) return

        // No display is named: Android hands the link to the app where it already runs, be that a
        // launcher's virtual display or the main screen, and else opens it on the main screen.
        try {
            val intent = Intent(Intent.ACTION_VIEW, effectiveUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                handler?.let { setPackage(it) }
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w("DestinationSharing", "Preferred app launch failed, trying fallback ACTION_VIEW", e)
            try {
                // The link as it was shared, with everything it says.
                val fallbackIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallbackIntent)
            } catch (e2: Exception) {
                Log.e("DestinationSharing", "Failed to launch maps intent for: $urlOrText", e2)
                Toast.makeText(context, R.string.destination_no_app, Toast.LENGTH_LONG).show()
                return
            }
        }
        // Without the overlay permission Android drops launches from the background, with no error.
        if (!Settings.canDrawOverlays(context)) offerAsNotification(effectiveUri)
    }

    private fun offerAsNotification(uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager.createNotificationChannel(
                NotificationChannel(RECEIVED_CHANNEL_ID, app.getString(R.string.destination_channel_received), NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val open = PendingIntent.getActivity(
            app,
            0,
            Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        notificationManager.notify(
            RECEIVED_NOTIFICATION_ID,
            NotificationCompat.Builder(app, RECEIVED_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(app.getString(R.string.destination_received))
                .setContentText(app.getString(R.string.destination_tap_to_open))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
        )
    }

    private fun canOpen(context: Context, uri: Uri, pkg: String): Boolean =
        context.packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg), 0) != null

    private fun specificHandler(context: Context, uri: Uri, handlers: List<String>): String? =
        handlers.firstOrNull { canOpen(context, uri, it) && !opensAnyLink(context, it) }

    private fun opensAnyLink(context: Context, pkg: String): Boolean =
        canOpen(context, Uri.parse("https://any.invalid/"), pkg)

    /** Whether one of DriveBy-Auto's car screens took the destination. */
    private suspend fun offerToDriveByAuto(context: Context, uri: Uri, root: Boolean): Boolean {
        if (!DriveByAuto.isInstalled(context)) return false
        val destination = MapsLinks.destinationOf(uri.toString()) ?: return false
        val answer = withContext(Dispatchers.IO) {
            try {
                DriveByAuto.offer(context, destination, if (root) ::runSu else null)
            } catch (e: Exception) {
                Log.w("DestinationSharing", "Offering the destination to DriveBy-Auto failed", e)
                DriveByAuto.Answer.UNAVAILABLE
            }
        }
        if (answer == DriveByAuto.Answer.NOT_LISTENING) {
            val sameKey = context.packageManager.checkSignatures(context.packageName, DriveByAuto.PACKAGE) ==
                PackageManager.SIGNATURE_MATCH
            val hint = if (sameKey) R.string.destination_driveby_hint
            else R.string.destination_driveby_key
            Toast.makeText(context, hint, Toast.LENGTH_LONG).show()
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
                    .map { it.activityInfo.packageName }
                    // Without a default the system's order is arbitrary, and other apps claim geo: too
                    // (head unit receivers, app managers): maps apps go first.
                    .sortedBy { if (it == DriveByAuto.MAPS_PACKAGE) 0 else if ("maps" in it) 1 else 2 }
                    .forEach { result.add(it) }
            }
        } catch (e: Exception) {
            Log.w("DestinationSharing", "Resolving handler apps failed", e)
        }
        // "android" is the resolver/chooser, which is no real target
        result.remove("android")
        result.remove(context.packageName)
        return result.toList()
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

    /** The highest-priority handler that currently has an activity on a non-default display, and that display. */
    private fun findHandlerDisplayViaRoot(handlers: List<String>): Pair<String, Int>? {
        if (handlers.isEmpty()) return null
        val dump = runSu(ActivityDump.COMMAND)
        return handlers.firstNotNullOfOrNull { pkg ->
            ActivityDump.displaysOf(dump, pkg).firstOrNull { it != 0 }?.let { pkg to it }
        }
    }

    private fun runSu(command: String): String = RootShell.run(command)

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
