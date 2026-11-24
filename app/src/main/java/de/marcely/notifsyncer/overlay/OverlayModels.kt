package de.marcely.notifsyncer.overlay

import android.graphics.drawable.Drawable
import android.service.notification.StatusBarNotification
import de.marcely.notifsyncer.network.notification.NotificationsContainer

enum class OverlayTypeFilter {
    ALL,
    MESSAGES_SOCIAL_ONLY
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

enum class FloatingIconForm {
    CIRCLE,
    SQUARE
}

data class OverlayConversationMessage(
    val sender: String? = null,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isFromUser: Boolean = false
)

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
    val isSocialMedia: Boolean,
    val isConversation: Boolean = false,
    val isGroupSummary: Boolean = false,
    val actions: List<OverlayNotificationAction> = emptyList(),
    val messages: List<OverlayConversationMessage> = emptyList(),
    val sbn: StatusBarNotification? = null,
    val remoteState: NotificationsContainer.NotificationState? = null) {

    fun getDedupeId(): String {
        val id = StringBuilder()
            .append(this.packageName)
            .append('_')
            .append(this.notificationId)
            .append('_')
            .append(this.title.trim())

        return id.toString()
    }
}

data class OverlayNotificationAction(
    val title: String,
    val icon: Drawable? = null,
    val isReply: Boolean = false,
    val onPerform: (replyText: String?) -> Unit
)
