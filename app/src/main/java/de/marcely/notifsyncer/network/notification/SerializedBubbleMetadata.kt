package de.marcely.notifsyncer.network.notification

import android.app.Notification
import android.app.NotificationHidden
import android.graphics.drawable.Icon
import android.os.Build
import androidx.annotation.RequiresApi
import dev.rikka.tools.refine.Refine
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Serializable
@RequiresApi(Build.VERSION_CODES.Q)
data class SerializedBubbleMetadata(
    val icon: @Contextual Icon?,
    val desiredHeight: Int,
    val flags: Int,
    val shortcutId: String?
) {


    fun build(): Notification.BubbleMetadata {
        val builder = if (shortcutId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            Notification.BubbleMetadata.Builder(shortcutId)
        else
            Notification.BubbleMetadata.Builder()

        if (icon != null)
            builder.setIcon(icon)
        builder.setDesiredHeight(desiredHeight)

        val bubble = builder.build()
        val hidden = Refine.unsafeCast<NotificationHidden.BubbleMetadata>(bubble)
        hidden.flags = flags

        return bubble
    }

    companion object {

        @JvmStatic
        fun from(bubble: Notification.BubbleMetadata) : SerializedBubbleMetadata {
            val hidden = Refine.unsafeCast<NotificationHidden.BubbleMetadata>(bubble)
            val shortcutId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                bubble.shortcutId else "meow"

            return SerializedBubbleMetadata(
                icon = bubble.icon,
                desiredHeight = bubble.desiredHeight,
                flags = hidden.flags,
                shortcutId = shortcutId
            )
        }
    }
}