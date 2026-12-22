package de.marcely.notifsyncer.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import de.marcely.notifsyncer.ISystemService
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.network.notification.NotificationImages
import de.marcely.notifsyncer.network.notification.NotificationProperty
import de.marcely.notifsyncer.network.notification.NotificationsContainer
import de.marcely.notifsyncer.network.notification.tolerating
import java.util.concurrent.atomic.AtomicReference

class MirrorRenderer(private val context: Context) {

    companion object {
        const val CHANNEL_ID = "mirrored_notifications"
        const val ACTION_CLICK = "de.marcely.notifsyncer.ACTION_CLICK"
        const val EXTRA_SUBSTITUTE_APP_NAME = "android.substName"
        const val EXTRA_SUBSTITUTE_APP_PACKAGE = "android.substPkg"
        const val EXTRA_IS_MIRRORED = "de.marcely.notifsyncer.IS_MIRRORED"
        /** Source package and remote notification ID, so a dismissal in the shade can be synced back. */
        const val EXTRA_SOURCE_PKG = "de.marcely.notifsyncer.SOURCE_PKG"
        const val EXTRA_SOURCE_ID = "de.marcely.notifsyncer.SOURCE_ID"

        /**
         * Local notification ID for a mirrored notification. Remote IDs are only unique per sending
         * package, and posting them as-is could overwrite our own status (100) or destination-sharing
         * (200) notification, so namespace them by package and steer clear of the reserved IDs.
         */
        fun localNotificationId(pkgName: String, remoteId: Int): Int {
            val id = "$pkgName:$remoteId".hashCode()
            return if (id == MessengerSyncService.STATUS_NOTIFICATION_ID ||
                id == de.marcely.notifsyncer.share.DestinationSharingManager.DESTINATION_SHARING_NOTIFICATION_ID ||
                id == de.marcely.notifsyncer.share.DestinationSharingManager.RECEIVED_NOTIFICATION_ID) id.inv() else id
        }
    }

    private fun isStealthMode(): Boolean {
        val app = context.applicationContext as MessengerApp
        return app.settingsManager.stealthModeEnabled
    }

    @Volatile
    private var cachedSystemService: ISystemService? = null

    /** After no answer, the next notifications don't each wait for one. */
    @Volatile
    private var askAgainAt = 0L

    private fun getSystemService(): ISystemService? {
        val cached = cachedSystemService

        if (cached != null && cached.asBinder().isBinderAlive) {
            return cached
        }

        // Fetching blocks for up to 2 s waiting on a broadcast reply; never do that on Main.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            Log.w("MirrorRenderer", "ISystemService binder not cached; refusing to block the main thread")
            return null
        }

        if (android.os.SystemClock.elapsedRealtime() < askAgainAt) return null

        val intent = Intent("de.marcely.notifsyncer.ACTION_REQUEST_BINDER")
        intent.setPackage("android")

        var systemService: AtomicReference<ISystemService> = AtomicReference()
        val latch = CountDownLatch(1)
        val handlerThread = HandlerThread("SystemServiceFetcher").apply { start() }
        val handler = Handler(handlerThread.looper)

        context.sendOrderedBroadcast(
            intent,
            null,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    try {
                        val extras = getResultExtras(true)
                        val customBinder = extras.getBinder("service_binder")

                        if (customBinder != null) {
                            systemService.set(ISystemService.Stub.asInterface(customBinder))
                        }
                    } finally {
                        latch.countDown()
                        handlerThread.quitSafely()
                    }
                }
            },
            handler,
            android.app.Activity.RESULT_OK,
            null,
            null
        )

        try {
            latch.await(2, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Log.e("MirrorRenderer", "Interrupted while waiting for ISystemService binder", e)
        } finally {
            // The receiver quits it when answered; this covers the case where nobody answers.
            handlerThread.quitSafely()
        }

        if (systemService.get() != null) {
            cachedSystemService = systemService.get()
        } else {
            askAgainAt = android.os.SystemClock.elapsedRealtime() + 60_000L
        }

        return systemService.get()
    }

    fun renderAndPost(
        state: NotificationsContainer.NotificationState,
        notificationManager: NotificationManager,
        isUpdate: Boolean = false,
        processingActionIndex: Int = -1
    ) {
        val notification = render(
            state,
            processingActionIndex = processingActionIndex,
            channelId = state.channelId,
            isUpdate = isUpdate)

        val isStealth = isStealthMode()
        Log.d("MirrorRenderer", "Posting notification for ${state.branding.name} (Stealth: $isStealth, Update: $isUpdate)")

        if (isStealth) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(state.channelId, state.branding.name, NotificationManager.IMPORTANCE_HIGH)
                val systemService = getSystemService()

                if (systemService != null) {
                    try {
                        systemService.publishNotification(
                            notification,
                            state.id,
                            channel,
                            state.branding.pkgName,
                            state.branding.name
                        )
                    } catch (e: Exception) {
                        Log.e("MirrorRenderer", "Failed to publish notification via ISystemService", e)
                    }
                } else {
                    Log.e("MirrorRenderer", "ISystemService binder is null, cannot publish in stealth mode")
                }
            } else {
                Log.e("MirrorRenderer", "Stealth mode requires Android API 26 or higher")
            }
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(state.channelId, state.branding.name, NotificationManager.IMPORTANCE_HIGH)
                notificationManager.createNotificationChannel(channel)
            }

            notificationManager.notify(localNotificationId(state.branding.pkgName, state.id), notification)
        }
    }

    /** Cancels the mirrored notification for the given remote package and notification ID. */
    fun cancel(pkgName: String, remoteId: Int) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancel(localNotificationId(pkgName, remoteId))
    }

    fun render(
        state: NotificationsContainer.NotificationState,
        processingActionIndex: Int = -1,
        channelId: String = CHANNEL_ID,
        isUpdate: Boolean = false,
        shortcutId: String? = null
    ): Notification {

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, channelId)
        } else {
            Notification.Builder(context)
        }

        for ((type, value) in state.props) {
            tolerating("${type.name} of the mirror") { type.deserializeBuilder(builder, value, context) }
        }

        // Timers and stopwatches: the live chronometer counts from the source's "when", not
        // from the post time the props set.
        builder.extras?.let { received ->
            if (received.containsKey(NotificationProperty.EXTRA_SOURCE_WHEN)) {
                builder.setWhen(received.getLong(NotificationProperty.EXTRA_SOURCE_WHEN))
            }
            if (received.getBoolean(android.app.Notification.EXTRA_SHOW_CHRONOMETER, false)) {
                builder.setUsesChronometer(true)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                    builder.setChronometerCountDown(received.getBoolean(android.app.Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false))
                }
            }
        }

        // Pictures and message images arrive as bytes; Android needs Bitmaps and readable URIs.
        // On a copy: the builder holds the received state's own bundle, which the overlay reads too.
        builder.extras?.let { received ->
            builder.setExtras(android.os.Bundle(received).also { NotificationImages.restoreForMirror(context, it) })
        }

        @Suppress("UNCHECKED_CAST")
        if (!state.props.containsKey(NotificationProperty.SMALL_ICON as NotificationProperty<Any>)) {
            builder.setSmallIcon(R.drawable.ic_notification)
        }

        val mirroredExtras = android.os.Bundle().apply {
            putBoolean(EXTRA_IS_MIRRORED, true)
            putString(EXTRA_SOURCE_PKG, state.branding.pkgName)
            putInt(EXTRA_SOURCE_ID, state.id)
            if (isStealthMode()) {
                putString(EXTRA_SUBSTITUTE_APP_NAME, state.branding.name)
                putString(EXTRA_SUBSTITUTE_APP_PACKAGE, state.branding.pkgName)
            }
        }
        builder.addExtras(mirroredExtras)

        val notification = builder.build()

        // Dumping every extra is expensive (toString of bitmaps, bundles, message text): debug builds only.
        if (de.marcely.notifsyncer.BuildConfig.DEBUG) {
            Log.d(
                "MirrorRenderer",
                "Rendered notification: $notification ${
                    notification.extras.keySet().joinToString(separator = ", ") { key ->
                        "$key:${notification.extras.get(key)}"
                    }
                }"
            )
        }

        return notification
    }
}
