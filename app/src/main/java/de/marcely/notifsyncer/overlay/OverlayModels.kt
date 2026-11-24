package de.marcely.notifsyncer.overlay

import android.graphics.drawable.Drawable
import android.service.notification.StatusBarNotification
import de.marcely.notifsyncer.network.notification.NotificationsContainer

/** Which notifications the notification center shows. */
enum class OverlayTypeFilter {
    /** Everything. */
    ALL,
    /** Conversations plus social-media notifications (likes, follows, posts, ...). */
    MESSAGES_SOCIAL_ONLY,
    /** Only conversations (chats), like Android Auto. */
    CONVERSATIONS_ONLY
}

enum class OverlayPanelPosition {
    BOTTOM_RIGHT,
    BOTTOM_LEFT,
    TOP_RIGHT,
    TOP_LEFT
}

enum class OverlayPanelSize {
    SMALL,
    MEDIUM,
    LARGE,
    EXTRA_LARGE
}

/** What happens to other audio (music) while the overlay speaks or listens. */
enum class OverlayOtherAudioMode {
    /** Leave other audio alone. */
    OFF,
    /** Lower other audio while reading aloud (Android's fixed duck level); pause it while dictating. */
    LOWER,
    /** Pause other audio while reading aloud and while dictating. */
    PAUSE
}

/** Which speech recognizer voice replies use. */
enum class SpeechEngineType {
    /** Android's (Google's) recognizer service: no download, needs internet for best results. */
    GOOGLE,
    /** OpenAI Whisper, on the device (sherpa-onnx). */
    WHISPER,
    /** NVIDIA Parakeet TDT v3, on the device (sherpa-onnx). */
    PARAKEET
}

/** Size of the on-device Whisper model. */
enum class WhisperModelSize {
    BASE,
    SMALL
}

enum class FloatingIconForm {
    CIRCLE,
    SQUARE
}

data class OverlayConversationMessage(
    val sender: String? = null,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isFromUser: Boolean = false,
    /** Stable identity of the sender (Person key or URI), if the app provided one. */
    val senderKey: String? = null,
    val senderAvatar: android.graphics.Bitmap? = null,
    /** Attached image or sticker: bytes from the other device ... */
    val imageBytes: ByteArray? = null,
    /** ... or the source app's content URI for a local notification (read lazily by the card). */
    val imageUri: android.net.Uri? = null,
    val imageMime: String? = null
) {
    val hasImage: Boolean get() = imageBytes != null || imageUri != null
    val isSticker: Boolean get() = de.marcely.notifsyncer.network.notification.NotificationImages.isStickerMime(imageMime)
}

data class OverlayNotificationItem(
    val key: String,
    val packageName: String,
    val notificationId: Int,
    val appName: String,
    val appIcon: Drawable? = null,
    val avatarBitmap: android.graphics.Bitmap? = null,
    val title: String,
    val text: String,
    val subText: String? = null,
    val postTime: Long = System.currentTimeMillis(),
    val isRemote: Boolean,
    val remoteDeviceName: String? = null,
    /** The device a remote notification came from (part of its [key]). */
    val remotePeerId: String? = null,
    val isSocialMedia: Boolean,
    val isConversation: Boolean = false,
    val isGroupSummary: Boolean = false,
    /** From MessagingStyle's EXTRA_IS_GROUP_CONVERSATION, or inferred from multiple senders. */
    val isGroupConversation: Boolean = false,
    val conversationTitle: String? = null,
    val shortcutId: String? = null,
    val groupKey: String? = null,
    /**
     * The app removed its notification after you replied; the overlay keeps the conversation (with
     * your reply) for a while instead of letting it vanish.
     */
    val isRetained: Boolean = false,
    val actions: List<OverlayNotificationAction> = emptyList(),
    val messages: List<OverlayConversationMessage> = emptyList(),
    val sbn: StatusBarNotification? = null,
    val remoteState: NotificationsContainer.NotificationState? = null,
    /** BigPictureStyle's picture: a Bitmap for local notifications, bytes from the other device. */
    val pictureBitmap: android.graphics.Bitmap? = null,
    val pictureBytes: ByteArray? = null) {

    fun getDedupeId(): String {
        val id = StringBuilder()
            .append(this.packageName)
            .append('_')
            .append(this.notificationId)
            .append('_')
            .append(this.title.trim())

        return id.toString()
    }

    /**
     * Identity of the conversation across notification IDs and devices, like Android Auto's
     * one-card-per-conversation. Falls back to the notification itself for regular notifications.
     */
    fun getConversationKey(): String {
        if (!isConversation) return "notif|" + getDedupeId()
        val identity = shortcutId?.takeIf { it.isNotBlank() }
            ?: conversationTitle?.takeIf { it.isNotBlank() }
            ?: title
        return "convo|" + packageName + "|" + identity.trim().lowercase()
    }

    /** Time of the newest message from someone else; what "unread" is measured against. */
    fun getLatestIncomingTime(): Long =
        messages.filter { !it.isFromUser }.maxOfOrNull { it.timestamp } ?: postTime
}

data class OverlayNotificationAction(
    val title: String,
    val icon: Drawable? = null,
    val isReply: Boolean = false,
    /** Notification.Action semantic action (e.g. SEMANTIC_ACTION_MARK_AS_READ), 0 if none. */
    val semanticAction: Int = 0,
    val onPerform: (replyText: String?) -> Unit
)

/** Notification.Action.SEMANTIC_ACTION_MARK_AS_READ (API 28 constant, usable on all levels). */
const val SEMANTIC_ACTION_MARK_AS_READ = 2

val OverlayNotificationAction.isMarkAsRead: Boolean
    get() = semanticAction == SEMANTIC_ACTION_MARK_AS_READ
