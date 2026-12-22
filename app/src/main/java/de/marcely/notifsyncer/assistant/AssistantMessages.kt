package de.marcely.notifsyncer.assistant

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.service.notification.StatusBarNotification
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.overlay.OverlayConversationMessage
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import java.security.SecureRandom

/**
 * The overlay's unread conversations, for DriveBy-Auto's voice assistant ("read my messages",
 * "reply to Anna", "mark it as read"). They are handed to the Google app as if they were its own
 * notifications, each with a reply and a mark-as-read action that end up here and go the overlay's
 * own way: through the phone the conversation came from, or the app on this device.
 *
 * Only with the overlay on and "Assistant Actions" turned on, and only DriveBy-Auto may ask
 * ([AssistantActionsProvider]).
 */
object AssistantMessages {
    private const val TAG = "AssistantMessages"
    private const val ACTION_REPLY = "de.marcely.notifsyncer.assistant.REPLY"
    private const val ACTION_MARK_READ = "de.marcely.notifsyncer.assistant.MARK_READ"
    private const val SCHEME = "notifsync-conversation"
    private const val EXTRA_TOKEN = "token"
    private const val RESULT_KEY = "reply"
    private const val MAX_CONVERSATIONS = 20
    private const val MAX_MESSAGES = 15
    /**
     * Binder calls carry 1 MB at most: all conversations go to DriveBy-Auto in one, and each on to
     * the assistant in one, every message in it twice. Messages go whole; where they'd be too much,
     * a conversation leaves out its oldest ones and later conversations are left out.
     */
    private const val CONVERSATION_BUDGET = 300_000
    private const val TOTAL_BUDGET = 700_000

    /** Our actions from an earlier start of the app (or from anyone else) do nothing. */
    private val token: String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** The overlay is on and this device is the car (it passes assistant actions on). */
    fun available(app: MessengerApp): Boolean =
        app.settingsManager.overlayEnabled && app.settingsManager.canForwardAssistantActions

    /**
     * The unread conversations, newest first, laid out as Android Auto hands conversations to the
     * assistant (its MessagingInfo bundle: DriveBy-Auto only adds the class name).
     */
    fun snapshot(app: MessengerApp): ArrayList<Bundle> {
        // Conversations as the assistant knows them (MessagingStyle with people): Android 9 on.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return ArrayList()
        val manager = app.overlayManager
        val marks = manager.readMarks.value
        val replies = manager.sentReplies.value
        val conversations = manager.filteredNotifications.value
            .filter { it.isConversation && !it.isGroupSummary && it.messages.any { m -> !m.isFromUser } }
            // Copies of one conversation (local and remote, several IDs): the newest.
            .groupBy { it.getConversationKey() }
            .mapValues { (_, copies) -> copies.maxBy { it.getLatestIncomingTime() } }
            .filter { (key, item) -> item.getLatestIncomingTime() > (marks[key] ?: 0L) }
            .entries.sortedByDescending { it.value.getLatestIncomingTime() }
            .take(MAX_CONVERSATIONS)
        val result = ArrayList<Bundle>()
        var left = TOTAL_BUDGET
        for ((key, item) in conversations) {
            val messages = fitting(item.messages + replies[key].orEmpty(), minOf(CONVERSATION_BUDGET, left))
            // Too much even alone: one of the others may still fit.
            if (messages.isEmpty()) continue
            left -= messages.sumOf { sizeOf(it) }
            try {
                messagingInfoOf(app, key, item, messages)?.let(result::add)
            } catch (e: Exception) {
                Log.w(TAG, "Can't hand over ${item.packageName}", e)
            }
        }
        return result
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    private fun messagingInfoOf(
        app: MessengerApp,
        key: String,
        item: OverlayNotificationItem,
        chosen: List<OverlayConversationMessage>,
    ): Bundle? {
        val title = item.conversationTitle?.takeIf { it.isNotBlank() } ?: item.title
        val messages = Bundle()
        var index = 0
        for (message in chosen) {
            val body = bodyOf(message)
            if (body.isEmpty()) continue
            val sender = if (message.isFromUser) SELF else message.sender?.takeIf { it.isNotBlank() && it != "You" } ?: title
            messages.putBundle((index++).toString(), Bundle().apply {
                putString("sender", if (message.isFromUser) "You" else sender)
                putString("sender_id", if (message.isFromUser) SELF else message.senderKey ?: sender)
                putString("body", body)
                // A message without a time counts as none at all.
                putLong("timestamp", message.timestamp.coerceAtLeast(1L))
            })
        }
        if (index == 0) return null
        val lastSender = item.messages.lastOrNull { !it.isFromUser }?.sender?.takeIf { it.isNotBlank() } ?: title
        return Bundle().apply {
            putParcelable("NOTIFICATION", notificationOf(app, key, item, chosen))
            putString("SENDER_DISPLAY_NAME", lastSender)
            putLong("LAST_READ_MILLIS", app.overlayManager.readMarks.value[key] ?: 0L)
            putParcelable("READ_PENDING_INTENT", pendingIntent(app, ACTION_MARK_READ, key, mutable = false))
            putBundle("MESSAGES_LIST_BUNDLE", messages)
            putString("CONVERSATION_TITLE", title)
            putString("PACKAGE_NAME", item.packageName)
            putBoolean("IS_GROUP_CONVERSATION", item.isGroupConversation)
            putString("SELF_SENDER_ID_KEY", SELF)
            if (item.actions.any { it.isReply }) {
                putParcelable("REPLY_PENDING_INTENT", pendingIntent(app, ACTION_REPLY, key, mutable = true))
                putParcelable("REMOTE_INPUT", RemoteInput.Builder(RESULT_KEY).setLabel("Reply").build())
            }
        }
    }

    private const val SELF = "self"

    private fun bodyOf(message: OverlayConversationMessage): String =
        message.text.ifBlank { if (message.hasImage) "Photo" else "" }

    /** Bytes a message takes in a parcel, roughly: its text twice (bundle and notification), UTF-16. */
    private fun sizeOf(message: OverlayConversationMessage): Int = bodyOf(message).length * 4 + 200

    /**
     * The newest [MAX_MESSAGES] in order, as many as fit [budget] (WhatsApp's longest message does,
     * 65,536 characters).
     */
    private fun fitting(all: List<OverlayConversationMessage>, budget: Int): List<OverlayConversationMessage> {
        val newestFirst = all.sortedByDescending { it.timestamp }.take(MAX_MESSAGES)
        val chosen = ArrayList<OverlayConversationMessage>()
        var used = 0
        for (message in newestFirst) {
            val size = sizeOf(message)
            if (used + size > budget) break
            chosen += message
            used += size
        }
        return chosen.reversed()
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    private fun notificationOf(
        app: MessengerApp,
        key: String,
        item: OverlayNotificationItem,
        messages: List<OverlayConversationMessage>,
    ): StatusBarNotification {
        val conversationTitle = item.conversationTitle?.takeIf { it.isNotBlank() } ?: item.title
        val latest = messages.lastOrNull { !it.isFromUser } ?: messages.last()

        val builder = Notification.Builder(app, "assistant_messages")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(conversationTitle)
            .setContentText(bodyOf(latest))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setWhen(item.getLatestIncomingTime())
            .setShowWhen(true)
        builder.setStyle(styleOf(item, conversationTitle, messages))

        val icon = Icon.createWithResource(app, R.drawable.ic_notification)
        if (item.actions.any { it.isReply }) {
            val input = RemoteInput.Builder(RESULT_KEY).setLabel("Reply").build()
            builder.addAction(Notification.Action.Builder(icon, "Reply", pendingIntent(app, ACTION_REPLY, key, mutable = true))
                .addRemoteInput(input)
                .setAllowGeneratedReplies(true)
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                .build())
        }
        builder.addAction(Notification.Action.Builder(icon, "Mark as read", pendingIntent(app, ACTION_MARK_READ, key, mutable = false))
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .build())

        val notification = builder.build()
        // The app's name where it isn't installed here (a conversation from the phone).
        notification.extras.putString("android.substName", item.appName)

        val uid = try {
            app.packageManager.getApplicationInfo(item.packageName, 0).uid
        } catch (e: Exception) {
            Process.myUid()
        }
        @Suppress("DEPRECATION")
        return StatusBarNotification(
            item.packageName, item.packageName, key.hashCode(), TAG_PREFIX, uid, 0, 0,
            notification, Process.myUserHandle(), item.getLatestIncomingTime()
        )
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    private fun styleOf(item: OverlayNotificationItem, title: String, messages: List<OverlayConversationMessage>): Notification.Style {
        val me = Person.Builder().setName("You").build()
        val style = Notification.MessagingStyle(me)
        if (item.isGroupConversation) {
            style.conversationTitle = title
            style.isGroupConversation = true
        }
        val people = HashMap<String, Person>()
        for (message in messages) {
            val sender = if (message.isFromUser) null else {
                val name = message.sender?.takeIf { it.isNotBlank() && it != "You" } ?: title
                people.getOrPut(name) { Person.Builder().setName(name).apply { message.senderKey?.let { setKey(it) } }.build() }
            }
            val text = bodyOf(message)
            if (text.isEmpty()) continue
            style.addMessage(Notification.MessagingStyle.Message(text, message.timestamp, sender))
        }
        return style
    }

    private fun pendingIntent(app: MessengerApp, action: String, key: String, mutable: Boolean): PendingIntent {
        // The conversation is in the data: who sends it may fill in extras, but not replace that.
        val intent = Intent(action, Uri.fromParts(SCHEME, key, null), app, Receiver::class.java)
            .putExtra(EXTRA_TOKEN, token)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (mutable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE
            else if (mutable) 0 else PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(app, 0, intent, flags)
    }

    private const val TAG_PREFIX = "notifsync-assistant"

    /** The assistant replied to or read a conversation. Not exported: only through our PendingIntents. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val app = context.applicationContext as? MessengerApp ?: return
            if (intent.getStringExtra(EXTRA_TOKEN) != token || !available(app)) return
            val key = intent.data?.takeIf { it.scheme == SCHEME }?.schemeSpecificPart ?: return
            val manager = app.overlayManager
            val item = manager.filteredNotifications.value
                .filter { it.isConversation && it.getConversationKey() == key }
                .maxByOrNull { it.getLatestIncomingTime() } ?: return
            when (intent.action) {
                ACTION_REPLY -> {
                    val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(RESULT_KEY)?.toString()?.trim()
                    if (text.isNullOrEmpty()) return
                    val reply = item.actions.firstOrNull { it.isReply } ?: return
                    Log.i(TAG, "The assistant replies to ${item.packageName}")
                    if (!manager.sendReply(item, reply, text)) {
                        android.widget.Toast.makeText(app, "Your reply couldn't be sent: the device isn't connected", android.widget.Toast.LENGTH_LONG).show()
                        return
                    }
                    // As in Android Auto: what was answered counts as read.
                    manager.markAsRead(item)
                }
                ACTION_MARK_READ -> manager.markAsRead(item)
            }
        }
    }
}
