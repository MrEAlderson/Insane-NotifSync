package de.marcely.notifsyncer.network.notification

import android.app.Notification
import android.graphics.drawable.Icon
import android.os.Build
import androidx.annotation.RequiresApi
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


    /**
     * Null if it can't be rebuilt here: a bubble without a shortcut needs the source app's
     * PendingIntent, which can't be sent.
     */
    fun build(): Notification.BubbleMetadata? {
        if (shortcutId == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        // A shortcut bubble takes its icon from the shortcut; setting one throws.
        return Notification.BubbleMetadata.Builder(shortcutId)
            .setDesiredHeight(desiredHeight)
            .setAutoExpandBubble(flags and FLAG_AUTO_EXPAND_BUBBLE != 0)
            .setSuppressNotification(flags and FLAG_SUPPRESS_NOTIFICATION != 0)
            .build()
    }

    companion object {

        // Values of Notification.BubbleMetadata's hidden flags, as sent by older versions too.
        private const val FLAG_AUTO_EXPAND_BUBBLE = 1
        private const val FLAG_SUPPRESS_NOTIFICATION = 2

        @JvmStatic
        fun from(bubble: Notification.BubbleMetadata) : SerializedBubbleMetadata {
            // Public getters only: the hidden getFlags() is gone on newer Android versions.
            var flags = 0
            if (bubble.autoExpandBubble) flags = flags or FLAG_AUTO_EXPAND_BUBBLE
            if (bubble.isNotificationSuppressed) flags = flags or FLAG_SUPPRESS_NOTIFICATION

            return SerializedBubbleMetadata(
                icon = bubble.icon,
                desiredHeight = bubble.desiredHeight,
                flags = flags,
                shortcutId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) bubble.shortcutId else null
            )
        }
    }
}
