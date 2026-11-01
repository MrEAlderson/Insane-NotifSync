package de.marcely.notifsyncer.network.notification

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Serializable
data class SerializedNotificationAction(
    val title: String,
    @Contextual val icon: Icon?,
    val remoteInputs: Array<@Contextual RemoteInput>?,
    val allowGeneratedReplies: Boolean,
    val semanticAction: Int,
    val authRequired: Boolean
) {

    fun build(): Notification.Action {
        return Notification.Action.Builder(icon, title, null).apply {
            if (remoteInputs != null) {
                for (input in remoteInputs)
                    addRemoteInput(input)
            }

            setAllowGeneratedReplies(allowGeneratedReplies)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                setSemanticAction(semanticAction)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                setAuthenticationRequired(authRequired)
        }.build()
    }

    fun buildCompat(context: Context): NotificationCompat.Action {
        val iconCompat: IconCompat? = icon?.let { IconCompat.createFromIcon(context, it) }

        return NotificationCompat.Action.Builder(iconCompat, title, null).apply {
            if (remoteInputs != null) {
                for (input in remoteInputs) {
                    val compatInput = androidx.core.app.RemoteInput.Builder(input.resultKey)
                        .setLabel(input.label)
                        .setChoices(input.choices)
                        .setAllowFreeFormInput(input.allowFreeFormInput)
                        .addExtras(input.extras)
                        .build()
                    addRemoteInput(compatInput)
                }
            }
        }.build()
    }

    companion object {

        @JvmStatic
        fun from(action: Notification.Action): SerializedNotificationAction {
            val semanticAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                action.semanticAction
            else 0 /* SEMANTIC_ACTION_NONE */
            val isAuthRequired = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                action.isAuthenticationRequired
            else false

            return SerializedNotificationAction(
                title = action.title.toString(),
                icon = action.getIcon(),
                remoteInputs = action.remoteInputs,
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
        result = 31 * result + (remoteInputs?.contentHashCode() ?: 0)
        return result
    }
}
