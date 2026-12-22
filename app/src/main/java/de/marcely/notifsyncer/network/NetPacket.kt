package de.marcely.notifsyncer.network

import de.marcely.notifsyncer.network.notification.AppBranding
import de.marcely.notifsyncer.network.notification.NotificationPropDelta
import de.marcely.notifsyncer.network.notification.NotificationPropValue
import de.marcely.notifsyncer.network.notification.NotificationProperty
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
        val isProbe: Boolean = false,
        /**
         * Optional packets this side understands (see [ConnectionManager.FEATURE_CAR_APPS]). Older
         * versions don't send it and skip it when reading, so it doesn't break the exact version
         * match. A packet behind a feature must only be sent to a peer that lists it: decoding an
         * unknown packet type fails on the other side.
         */
        val features: List<String> = emptyList(),
        /**
         * The user of the connecting device asked for this connection, so "Hotspot Detection" on
         * the other side accepts it even from a device that isn't on its list.
         */
        val userRequested: Boolean = false,
        /**
         * Random per socket, never 0. Lets both ends agree which of several sockets to the same
         * peer survives (see [DuplicateSocketPolicy]). Older versions don't send it (0).
         */
        val socketTieBreak: Long = 0L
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
        val replyText: String? = null,
        /**
         * Experimental car apps: a reply to a recent conversation whose notification may be gone.
         * Only this exact notification (or its remembered reply action) may be used, never another
         * one of the app. Only sent to peers with [ConnectionManager.FEATURE_CAR_RECENT_REPLIES].
         */
        val fromRecent: Boolean = false,
        /**
         * For the [NotificationActionResult], 0 if none is wanted. Only sent to peers with
         * [ConnectionManager.FEATURE_ACTION_RESULT].
         */
        val requestId: Long = 0L
    ) : NetPacket()

    /**
     * Whether a [NotificationActionRequest] could be carried out. Feature-gated by
     * [ConnectionManager.FEATURE_ACTION_RESULT].
     */
    @Serializable
    data class NotificationActionResult(
        val requestId: Long,
        val success: Boolean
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
        val deviceName: String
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
    data class SyncSettings(
        val isEnabled: Boolean,
        val swipeSyncEnabled: Boolean = false
    ) : NetPacket()

    /** Any other packet, encrypted for this one connection. */
    @Serializable
    class SecureWrapper(
        /** Counts up with each packet, so that none can be sent a second time. */
        val number: Long,
        val data: ByteArray
    ) : NetPacket() {
        override fun isProtocolEvent(): Boolean = true
    }

    /** The sender removed the pairing. Only valid encrypted: else anybody could end one. */
    @Serializable
    object Deauthorize : NetPacket()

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

    /** Experimental car apps: asks the other device for its [CarAppsList]. Feature-gated. */
    @Serializable
    object CarAppsRequest : NetPacket()

    /** Experimental car apps: the Android Auto apps installed on the sending device. Feature-gated. */
    @Serializable
    data class CarAppsList(
        val apps: List<CarAppInfo>,
        /** The sending device doesn't share its apps and media (its own setting). */
        val sharingDisabled: Boolean = false
    ) : NetPacket()

    @Serializable
    data class CarAppInfo(
        val branding: AppBranding,
        /** Names of [de.marcely.notifsyncer.carapps.CarAppKind]; unknown names are ignored. */
        val kinds: List<String>
    )

    /**
     * Experimental car media: the receiver wants [MediaStates] (while its Apps view is open) or
     * no longer does. Feature-gated by [ConnectionManager.FEATURE_CAR_MEDIA].
     */
    @Serializable
    data class MediaSubscribe(
        val active: Boolean,
        /**
         * Still watching (sent every minute): keeps the subscription alive without resending
         * everything. A subscription that isn't renewed runs out.
         */
        val renew: Boolean = false
    ) : NetPacket()

    /** Experimental car media: every app with an active media session on the sending device. */
    @Serializable
    data class MediaStates(
        val states: List<MediaStateInfo>
    ) : NetPacket()

    @Serializable
    data class MediaStateInfo(
        val packageName: String,
        val appName: String,
        val title: String? = null,
        val subtitle: String? = null,
        val album: String? = null,
        val durationMs: Long = 0,
        /** android.media.session.PlaybackState.STATE_* */
        val state: Int = 0,
        /** Position when this was sent; -1 if unknown. The receiver moves it on while playing. */
        val positionMs: Long = -1,
        val speed: Float = 1f,
        /** android.media.session.PlaybackState.ACTION_* bits. */
        val actions: Long = 0,
        /** Identifies the artwork; [art] is only sent the first time a key comes up. */
        val artKey: String? = null,
        val art: ByteArray? = null,
        /** The app's own buttons (like, shuffle, skip 30 s …), as Android Auto shows them. */
        val customActions: List<MediaCustomAction> = emptyList(),
        /** Identifies the queue; [queue] is only filled ([queueIncluded]) when it changed. */
        val queueKey: String? = null,
        val queueIncluded: Boolean = false,
        val queue: List<MediaQueueItem> = emptyList(),
        val queueTitle: String? = null,
        val activeQueueItemId: Long = -1
    )

    @Serializable
    data class MediaCustomAction(
        val action: String,
        val name: String,
        /** A small PNG of the app's icon for it. */
        val icon: ByteArray? = null
    )

    @Serializable
    data class MediaQueueItem(
        val id: Long,
        val title: String? = null,
        val subtitle: String? = null
    )

    /** Experimental car media: a playback command for one app. */
    @Serializable
    data class MediaCommand(
        val packageName: String,
        /** Name of [de.marcely.notifsyncer.carapps.MediaCommandType]. */
        val command: String,
        val query: String? = null,
        /** For PLAY_ITEM: the browse item to play. */
        val mediaId: String? = null,
        /** For CUSTOM_ACTION: [MediaCustomAction.action]. */
        val customAction: String? = null,
        /** For SEEK_TO. */
        val positionMs: Long = -1,
        /** For SKIP_TO_QUEUE_ITEM: [MediaQueueItem.id]. */
        val queueItemId: Long = -1
    ) : NetPacket()

    /**
     * Experimental car media browsing: the children of [parentId] (null: the app's root), or the
     * app's search results for [query]. Feature-gated by [ConnectionManager.FEATURE_CAR_MEDIA_BROWSE].
     */
    @Serializable
    data class MediaBrowseRequest(
        val requestId: Int,
        val packageName: String,
        val parentId: String? = null,
        val query: String? = null,
        /** Items before this were already received ("Load more"). */
        val offset: Int = 0
    ) : NetPacket()

    @Serializable
    data class MediaBrowseResult(
        val requestId: Int,
        val packageName: String,
        val items: List<MediaBrowseItem> = emptyList(),
        /** Where [items] start in the full list. */
        val offset: Int = 0,
        /** More items follow; ask with offset = offset + items.size. */
        val hasMore: Boolean = false,
        /** Why there are no items (the app refused, timed out …); null on success. */
        val error: String? = null,
        /** The app only allowed its "recent" root (what Android's media resumption sees). */
        val recentOnly: Boolean = false,
        /** The app's root says it can search. */
        val searchSupported: Boolean = false,
        /** The app asks for these items to be shown as a grid. */
        val grid: Boolean = false
    ) : NetPacket()

    @Serializable
    data class MediaBrowseItem(
        val mediaId: String,
        val title: String? = null,
        val subtitle: String? = null,
        val browsable: Boolean = false,
        val playable: Boolean = false,
        /** A small JPEG; missing if the app gives none or it couldn't be loaded. */
        val icon: ByteArray? = null,
        /** How the app wants this item's children shown: 0 unknown, 1 list, 2 grid. */
        val childrenStyle: Int = 0
    )

    /** Experimental car media: a [MediaCommand] couldn't be carried out. */
    @Serializable
    data class MediaCommandFailed(
        val packageName: String,
        val reason: String
    ) : NetPacket()

    @Serializable
    data class SharedDestination(
        val urlOrText: String,
        val timestamp: Long = System.currentTimeMillis()
    ) : NetPacket()

    /**
     * Answer to a [SharedDestination]: whether the receiver takes it, or rejects it because it
     * doesn't receive destinations. Feature-gated by [ConnectionManager.FEATURE_DESTINATION_RESULT].
     */
    @Serializable
    data class SharedDestinationResult(
        /** [SharedDestination.timestamp] of the answered one. */
        val timestamp: Long,
        val accepted: Boolean
    ) : NetPacket()

    /**
     * An alarm, timer or text message of DriveBy-Auto's assistant, to be carried out by the
     * receiver. Feature-gated by [ConnectionManager.FEATURE_ASSISTANT_ACTIONS]; always answered
     * with an [AssistantActionResult].
     */
    @Serializable
    data class AssistantActionRequest(
        val requestId: Long,
        val action: AssistantActionData
    ) : NetPacket()

    @Serializable
    data class AssistantActionData(
        /**
         * "alarm", "timer", "sms", "stop_timer", "stop_alarm" or "snooze_alarm" ([minute]: its
         * length, 0 = the clock app's); others are answered with FAILED.
         */
        val kind: String,
        val hour: Int = 0,
        val minute: Int = 0,
        /** As AlarmClock.EXTRA_DAYS (Calendar.SUNDAY = 1 ...). */
        val days: List<Int> = emptyList(),
        val seconds: Int = 0,
        val message: String? = null,
        val to: String? = null,
        val text: String? = null,
        /** Stopping / snoozing: the phone's notification of that timer or alarm; null = whichever rings, else the newest. */
        val targetPackage: String? = null,
        val targetId: Int? = null
    )

    @Serializable
    data class AssistantActionResult(
        /** [AssistantActionRequest.requestId] of the answered one. */
        val requestId: Long,
        /** A name of [de.marcely.notifsyncer.assistant.AssistantActionResultCode]; unknown ones count as FAILED. */
        val result: String
    ) : NetPacket()
}
