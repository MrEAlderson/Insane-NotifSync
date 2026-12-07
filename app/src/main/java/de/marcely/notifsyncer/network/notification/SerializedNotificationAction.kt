package de.marcely.notifsyncer.network.notification

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import de.marcely.notifsyncer.sync.MirrorRenderer
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Serializable
data class SerializedNotificationAction(
    val title: String,
    @Contextual val icon: Icon?,
    val remoteInputs: Array<@Contextual RemoteInput>,
    val allowGeneratedReplies: Boolean,
    val semanticAction: Int,
    val authRequired: Boolean
) {

    private fun getSafeIntent(context: Context): PendingIntent {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (remoteInputs.isNotEmpty()) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            }
        } else {
            if (remoteInputs.isNotEmpty()) {
                PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            }
        }
        return PendingIntent.getBroadcast(
            context,
            0,
            Intent(MirrorRenderer.ACTION_CLICK).setPackage(context.packageName),
            flags
        )
    }

    fun build(context: Context): Notification.Action {
        return Notification.Action.Builder(icon, title, getSafeIntent(context)).apply {
            for (input in remoteInputs)
                addRemoteInput(input)

            setAllowGeneratedReplies(allowGeneratedReplies)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                setSemanticAction(semanticAction)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                setAuthenticationRequired(authRequired)
        }.build()
    }

    fun buildCompat(context: Context): NotificationCompat.Action {
        val iconCompat: IconCompat? = icon?.let { IconCompat.createFromIcon(context, it) }

        return NotificationCompat.Action.Builder(iconCompat, title, getSafeIntent(context)).apply {
            for (input in remoteInputs) {
                val compatInput = androidx.core.app.RemoteInput.Builder(input.resultKey)
                    .setLabel(input.label)
                    .setChoices(input.choices)
                    .setAllowFreeFormInput(input.allowFreeFormInput)
                    .addExtras(input.extras)
                    .build()
                addRemoteInput(compatInput)
            }
        }.build()
    }

    companion object {

        /**
         * An unreadable action is replaced rather than left out: replies name actions by their
         * position, so the others must keep theirs.
         */
        fun fromOrPlaceholder(action: Notification.Action): SerializedNotificationAction =
            tolerating("an action") { from(action) } ?: SerializedNotificationAction(
                title = tolerating("an action title") { action.title?.toString() }.orEmpty(),
                icon = null,
                remoteInputs = emptyArray(),
                allowGeneratedReplies = false,
                semanticAction = 0,
                authRequired = false
            )

        @JvmStatic
        fun from(action: Notification.Action): SerializedNotificationAction {
            val semanticAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                action.semanticAction
            else 0 /* SEMANTIC_ACTION_NONE */
            val isAuthRequired = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                action.isAuthenticationRequired
            else false

            val filteredRemoteInputs = action.remoteInputs?.filterNotNull()?.toTypedArray() ?: emptyArray()

            return SerializedNotificationAction(
                title = action.title?.toString() ?: "",
                icon = tolerating("an action icon") { action.getIcon() },
                remoteInputs = filteredRemoteInputs,
                allowGeneratedReplies = action.allowGeneratedReplies,
                semanticAction = semanticAction,
                authRequired = isAuthRequired
            )
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as SerializedNotificationAction

        if (allowGeneratedReplies != other.allowGeneratedReplies) return false
        if (semanticAction != other.semanticAction) return false
        if (authRequired != other.authRequired) return false
        if (title != other.title) return false
        if (icon != other.icon) return false
        if (!remoteInputs.contentEquals(other.remoteInputs)) return false

        return true
    }

    override fun hashCode(): Int {
        var result = allowGeneratedReplies.hashCode()
        result = 31 * result + semanticAction
        result = 31 * result + authRequired.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + (icon?.hashCode() ?: 0)
        result = 31 * result + remoteInputs.contentHashCode()
        return result
    }
}
