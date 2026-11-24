package de.marcely.notifsyncer.network

import de.marcely.notifsyncer.network.notification.AppBranding
import de.marcely.notifsyncer.network.notification.NotificationPropDelta
import de.marcely.notifsyncer.network.notification.NotificationPropValue
import de.marcely.notifsyncer.network.notification.NotificationProperty
import de.marcely.notifsyncer.security.EncryptedData
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Serializable
sealed class NetPacket {

    open fun isProtocolEvent(): Boolean = false

    @Serializable
    data class Handshake(
        val magic: Int,
        val version: Int,
        val deviceId: String,
        val deviceName: String,
        val isProbe: Boolean = false
    ) : NetPacket() {
        override fun isProtocolEvent(): Boolean = true
    }

    @Serializable
    data class NotificationAbsolute(
        val packageName: String,
        val notificationId: Int,
        val branding: AppBranding,
        val channelId: String,
        val props: Collection<@Contextual NotificationPropValue<@Contextual Any>>
    ) : NetPacket()

    @Serializable
    data class NotificationDelta(
        val packageName: String,
        val notificationId: Int,
        val additions: Collection<@Contextual NotificationPropValue<@Contextual Any>>,
        val changes: Collection<@Contextual NotificationPropDelta<@Contextual Any>>,
        val removals: Collection<@Contextual NotificationProperty<@Contextual Any>>
    ) : NetPacket()


    @Serializable
    data class NotificationRemoved(
        val packageName: String,
        val notificationId: Int
    ) : NetPacket()

    @Serializable
    data class MessageData(
        val sender: String?,
        val text: String?,
        val timestamp: Long,
        val senderIcon: ByteArray? = null,
        val imageAttachment: ByteArray? = null
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is MessageData) return false
            if (sender != other.sender) return false
            if (text != other.text) return false
            if (timestamp != other.timestamp) return false
            if (!senderIcon.contentEquals(other.senderIcon)) return false
            if (!imageAttachment.contentEquals(other.imageAttachment)) return false
            return true
        }

        override fun hashCode(): Int {
            var result = sender?.hashCode() ?: 0
            result = 31 * result + (text?.hashCode() ?: 0)
            result = 31 * result + timestamp.hashCode()
            result = 31 * result + (senderIcon?.contentHashCode() ?: 0)
            result = 31 * result + (imageAttachment?.contentHashCode() ?: 0)
            return result
        }
    }

    @Serializable
    data class NotificationAction(
        val title: String,
        val actionIndex: Int,
        val isReplyable: Boolean,
        val icon: ByteArray? = null,
        val choices: List<String> = emptyList()
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is NotificationAction) return false
            if (title != other.title) return false
            if (actionIndex != other.actionIndex) return false
            if (isReplyable != other.isReplyable) return false
            if (!icon.contentEquals(other.icon)) return false
            if (choices != other.choices) return false
            return true
        }

        override fun hashCode(): Int {
            var result = title.hashCode()
            result = 31 * result + actionIndex
            result = 31 * result + isReplyable.hashCode()
            result = 31 * result + (icon?.contentHashCode() ?: 0)
            result = 31 * result + choices.hashCode()
            return result
        }
    }

    @Serializable
    data class NotificationActionRequest(
        val packageName: String,
        val notificationId: Int,
        val actionIndex: Int,
        val replyText: String? = null
    ) : NetPacket()

    @Serializable
    data class NotificationSwipeRequest(
        val id: String
    ) : NetPacket()

    @Serializable
    data class PairingRequest(
        val deviceId: String,
        val deviceName: String,
        val publicKey: String
    ) : NetPacket() {
        override fun isProtocolEvent(): Boolean = true
    }

    @Serializable
    data class PairingResponse(
        val accepted: Boolean,
        val deviceId: String,
        val deviceName: String,
        val publicKey: String? = null
    ) : NetPacket() {
        override fun isProtocolEvent(): Boolean = true
    }

    /**
     * Sent by the receiver of a [PairingRequest] right away (before the user decides), so the
     * initiator can derive the same key and show the PIN too. Without it the initiator only
     * learns the PIN after acceptance, and the "verify on both devices" step can't be done.
     */
    @Serializable
    data class PairingKey(
        val deviceId: String,
        val deviceName: String,
        val publicKey: String
    ) : NetPacket() {
        override fun isProtocolEvent(): Boolean = true
    }

    @Serializable
    data class AuthChallenge(
        val deviceId: String,
        val deviceName: String,
        val nonce: String
    ) : NetPacket() {
        override fun isProtocolEvent(): Boolean = true
    }

    @Serializable
    data class AuthResponse(
        val deviceId: String,
        val signature: String
    ) : NetPacket() {
        override fun isProtocolEvent(): Boolean = true
    }

    @Serializable
    data class AuthVerified(
        val signature: String
    ) : NetPacket()

    @Serializable
    data class SyncSettings(
        val isEnabled: Boolean,
        val swipeSyncEnabled: Boolean = false
    ) : NetPacket()

    @Serializable
    data class SecureWrapper(
        val data: EncryptedData
    ) : NetPacket() {
        override fun isProtocolEvent(): Boolean = true
    }

    @Serializable
    object Deauthorize : NetPacket() {
        override fun isProtocolEvent(): Boolean = true
    }

    @Serializable
    data class NotAuthorized(
        val deviceId: String
    ) : NetPacket() {
        override fun isProtocolEvent(): Boolean = true
    }

    @Serializable
    object Ping : NetPacket() {
        override fun isProtocolEvent(): Boolean = true
    }

    @Serializable
    object RequestAll : NetPacket()

    @Serializable
    data class SharedDestination(
        val urlOrText: String,
        val timestamp: Long = System.currentTimeMillis()
    ) : NetPacket()
}
