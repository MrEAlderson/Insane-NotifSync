package de.marcely.notifsyncer.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.LocusIdCompat
import de.marcely.notifsyncer.ISystemService
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.SyncEvent
import de.marcely.notifsyncer.network.notification.NotificationPropValue
import de.marcely.notifsyncer.network.notification.NotificationProperty
import de.marcely.notifsyncer.network.notification.NotificationsContainer
import de.marcely.notifsyncer.network.notification.get
import java.util.concurrent.atomic.AtomicReference

class MirrorRenderer(private val context: Context) {

    companion object {
        const val CHANNEL_ID = "mirrored_notifications"
        const val ACTION_CLICK = "de.marcely.notifsyncer.ACTION_CLICK"
        const val EXTRA_SUBSTITUTE_APP_NAME = "android.substName"
        const val EXTRA_SUBSTITUTE_APP_PACKAGE = "android.substPkg"
        const val EXTRA_IS_MIRRORED = "de.marcely.notifsyncer.IS_MIRRORED"
    }

    private fun isStealthMode(): Boolean {
        val app = context.applicationContext as MessengerApp
        return app.settingsManager.stealthModeEnabled
    }

    @Volatile
    private var cachedSystemService: ISystemService? = null

    private fun getSystemService(): ISystemService? {
        val cached = cachedSystemService

        if (cached != null && cached.asBinder().isBinderAlive) {
            return cached
        }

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
        }

        if (systemService.get() != null) {
            cachedSystemService = systemService.get()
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

            notificationManager.notify(state.id, notification)
        }
    }

    fun cancel(id: Int) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancel(id)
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
            Log.i("MirrorRender", "Rendering prop: ${type.name} = $value")
            if (value is Bundle) {
                Log.d(
                    "MirrorRenderer",
                    "Reasdasdn: ${
                        value.keySet().joinToString(separator = ", ") { key ->
                            "$key:${value.get(key)}"
                        }
                    }"
                )
            }

            type.deserializeBuilder(builder, value, context)
        }

        /*val extras = event.extras ?: android.os.Bundle()

        builder.setShortcutId(shortcutId)
            .setLocusId(shortcutId?.let { LocusIdCompat(it) })
            .addExtras(android.os.Bundle().apply {
                putBoolean(EXTRA_IS_MIRRORED, true)

                if (event.isMessage) {
                    putBoolean("android.is_conversation", true)
                }

                if (isStealthMode()) {
                    putString(EXTRA_SUBSTITUTE_APP_NAME, event.appName)
                    putString(EXTRA_SUBSTITUTE_APP_PACKAGE, event.packageName)
                    putString("android.originalPackageName", event.packageName)
                    putString("android.message_style_app_name", event.appName)
                } else {
                    putString(EXTRA_SUBSTITUTE_APP_NAME, event.appName)
                }
            })

        if (processingActionIndex != -1) {
            builder.setProgress(0, 0, true)
        }

        val launchIntent = if (isStealthMode()) {
            context.packageManager.getLaunchIntentForPackage(event.packageName)
        } else null

        if (launchIntent != null) {
            builder.setContentIntent(PendingIntent.getActivity(context, event.id.hashCode(), launchIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        } else {
            val clickIntent = Intent(context, MessengerSyncService::class.java).apply {
                action = ACTION_CLICK
                putExtra("appName", event.appName)
            }
            builder.setContentIntent(PendingIntent.getService(context, event.id.hashCode(), clickIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }

        if (event.smallIcon == null) {
            builder.setSmallIcon(R.drawable.ic_launcher_foreground)
        }

        val attachmentUris = applyStylesAndExtras(builder, event, extras)

        applyActions(builder, event, processingActionIndex)

        if (event.isMessage) {
            val extender = NotificationCompat.CarExtender()
            event.largeIcon?.let { extender.setLargeIcon(it) }
            event.props[NotificationProperty.COLOR]?.let { extender.setColor(it) }
            builder.extend(extender)
        }*/

        val notification = builder.build()

        /*if (attachmentUris.isNotEmpty()) {
            try {
                val clipData = ClipData.newRawUri("attachments", attachmentUris[0])
                for (i in 1 until attachmentUris.size) {
                    clipData.addItem(ClipData.Item(attachmentUris[i]))
                }

                try {
                    Notification::class.java.getField("clipData").set(notification, clipData)
                } catch(_: Throwable) {}

                val field = Notification::class.java.getField("flags")
                val currentFlags = field.getInt(notification)
                field.setInt(notification, currentFlags or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
        }*/

        Log.d(
            "MirrorRenderer",
            "Rendered notification: $notification ${
                notification.extras.keySet().joinToString(separator = ", ") { key ->
                    "$key:${notification.extras.get(key)}"
                }
            }"
        )

        return notification
    }

    /*private fun applyStylesAndExtras(
        builder: NotificationCompat.Builder,
        event: SyncEvent.NotificationAbsolute,
        extras: android.os.Bundle
    ): List<android.net.Uri> {
        val attachmentUris = mutableListOf<android.net.Uri>()

        val title = event.title
        val text = event.text
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()

        if (title != null) builder.setContentTitle(title)
        if (text != null) builder.setContentText(text)
        if (subText != null) builder.setSubText(subText)

        if (extras.containsKey(Notification.EXTRA_PROGRESS)) {
            val max = extras.getInt(Notification.EXTRA_PROGRESS_MAX)
            val current = extras.getInt(Notification.EXTRA_PROGRESS)
            val ind = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
            builder.setProgress(max, current, ind)
        }

        if (extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) {
            builder.setShowWhen(true)
            builder.setUsesChronometer(true)
            builder.setChronometerCountDown(extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        }

        val hasMedia = extras.containsKey(Notification.EXTRA_MEDIA_SESSION) || extras.containsKey("notifsyncer.media_title")
        if (hasMedia) {
            val actionsCount = event.actions?.size ?: 0
            val showInCompact = when {
                actionsCount >= 3 -> intArrayOf(0, 1, 2)
                actionsCount == 2 -> intArrayOf(0, 1)
                actionsCount == 1 -> intArrayOf(0)
                else -> intArrayOf()
            }

            val style = androidx.media.app.NotificationCompat.MediaStyle()
                .setShowActionsInCompactView(*showInCompact)
            builder.setStyle(style)

            val mediaTitle = extras.getString("notifsyncer.media_title") ?: title
            val mediaArtist = extras.getString("notifsyncer.media_artist") ?: text
            if (mediaTitle != null) builder.setContentTitle(mediaTitle)
            if (mediaArtist != null) builder.setContentText(mediaArtist)

            val duration = extras.getLong("notifsyncer.media_duration", 0L)
            val position = extras.getLong("notifsyncer.media_position", 0L)
            if (duration > 0) {
                builder.setProgress(duration.toInt(), position.toInt(), false)
            }
        } else if (event.isMessage) {
            val user = Person.Builder().setName("Me").build()
            val style = NotificationCompat.MessagingStyle(user)

            val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString() ?: title
            style.conversationTitle = conversationTitle
            val isGroup = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
            } else {
                extras.getBoolean("android.isGroupConversation")
            }
            style.isGroupConversation = isGroup

            style.addMessage(text ?: "", event.timestamp, Person.Builder().setName(title ?: event.appName).build())
            builder.setStyle(style)
        } else if (bigText != null) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
        }

        return attachmentUris
    }

    private fun applyActions(
        builder: NotificationCompat.Builder,
        event: SyncEvent.NotificationAbsolute,
        processingActionIndex: Int = -1
    ) {
        event.actions?.forEachIndexed { index, action ->
            val isProcessing = index == processingActionIndex
            val title = if (isProcessing) "${action.title} \u231B" else action.title

            val intent = Intent(context, MessengerSyncService::class.java).apply {
                this.action = MessengerSyncService.ACTION_REMOTE_INPUT
                putExtra("notificationId", event.id)
                putExtra("actionIndex", index)
            }
            val pendingIntent = PendingIntent.getService(context, event.id.hashCode() + index, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)

            val actionCompat = action.buildCompat(context)
            val actionBuilder = NotificationCompat.Action.Builder(actionCompat.iconCompat, title, pendingIntent)

            actionCompat.remoteInputs?.forEach { ri ->
                actionBuilder.addRemoteInput(ri)
            }

            builder.addAction(actionBuilder.build())
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> applyProp(builder: NotificationCompat.Builder, propValue: NotificationPropValue<T>) {
        propValue.type.deserializeBuilder(builder, propValue.value)
    }*/
}
