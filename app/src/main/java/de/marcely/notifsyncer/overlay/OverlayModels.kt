package de.marcely.notifsyncer.overlay

import android.graphics.drawable.Drawable
import android.service.notification.StatusBarNotification
import androidx.annotation.StringRes
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.network.notification.NotificationsContainer

/** Kinds of notifications the notification center can show; any combination can be chosen. */
enum class OverlayContentType(@StringRes val label: Int) {
    CONVERSATIONS(R.string.content_conversations),
    TIMERS_ALARMS(R.string.content_timers),
    OTHER(R.string.content_other)
}

/** Clock notifications get a card of their own (big live time, the clock app's buttons). */
enum class OverlayItemKind { NORMAL, TIMER, STOPWATCH, ALARM }

/** What a clock notification is and its live time (see [detectClockKind]). */
data class ClockInfo(
    val kind: OverlayItemKind,
    /** Notification.when: the timer's end, the stopwatch's start. */
    val base: Long = 0L,
    /** Android shows a live chronometer for it (a running timer / stopwatch). */
    val running: Boolean = false,
    /** The time the clock app shows right now, for a paused one ("4:32"); empty if unknown. */
    val shownTime: String = "",
    /** Further texts of the clock app's own layout: "Lap 3", the timer's label. */
    val details: List<String> = emptyList(),
    /** An alarm or timer going off right now. */
    val ringing: Boolean = false
)

/**
 * An alarm or timer going off, on any brand:
 * - a full-screen alert in the alarm category or from a clock app (Google / AOSP Clock and most
 *   others ring this way, alarms and timers alike);
 * - or, without one, an alarm-category notification from a foreground service that shows no live
 *   time (Samsung's extra "it's ringing" notification).
 *
 * Not ringing: a running timer, which Google / AOSP Clock post in the alarm category from a
 * foreground service too, but with a live time ([hasLiveTime]); and upcoming-alarm reminders.
 */
fun isRingingAlarm(
    category: String?,
    packageName: String,
    hasFullScreenIntent: Boolean,
    isForegroundService: Boolean,
    hasLiveTime: Boolean
): Boolean {
    val isAlarmCategory = category == "alarm"
    if (hasFullScreenIntent && (isAlarmCategory || isClockPackage(packageName))) return true
    return isAlarmCategory && isForegroundService && !hasLiveTime
}

fun isRingingAlarm(notification: android.app.Notification, packageName: String, hasClockLayout: Boolean): Boolean =
    // Samsung rings in a screen of its own: its notification only says so by its channel.
    (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && // channels came with Android 8
        isClockPackage(packageName) && notification.flags and android.app.Notification.FLAG_FOREGROUND_SERVICE != 0 &&
        notification.channelId.orEmpty().lowercase().let { "firing" in it || "ringing" in it }) ||
    isRingingAlarm(
        category = notification.category,
        packageName = packageName,
        hasFullScreenIntent = notification.fullScreenIntent != null,
        isForegroundService = notification.flags and android.app.Notification.FLAG_FOREGROUND_SERVICE != 0,
        hasLiveTime = hasClockLayout || notification.extras?.getBoolean(android.app.Notification.EXTRA_SHOW_CHRONOMETER, false) == true
    )

// Words in titles, texts and channel IDs (channel IDs are usually English on every phone).
private val timerWords = listOf(
    "timer", "time's up", "times up", "minuteur", "temporizador", "temporizzatore", "zeit abgelaufen", "minutnik", "zamanlayıcı",
    "таймер", "タイマー", "计时器", "計時器", "倒计时", "倒數", "타이머", "hẹn giờ", "pengatur waktu", "जाइमर", "टाइमर"
)
private val alarmWords = listOf(
    "alarm", "wecker", "réveil", "reveil", "sveglia", "despertador", "будильник", "budzik", "wekker", "alarme", "alarma",
    "herätys", "väckarklocka", "vekkerklokke", "vækkeur", "ξυπνητήρι", "çalar saat", "アラーム", "闹钟", "鬧鐘", "알람", "báo thức", "अलार्म"
)
private val stopwatchWords = listOf(
    "stopwatch", "stoppuhr", "chronomètre", "cronómetro", "cronometro", "cronômetro", "секундомер", "секундомір", "stoper", "kronometre",
    "ストップウォッチ", "秒表", "碼錶", "스톱워치", "bấm giờ"
)

/**
 * Recognizes timers, stopwatches and alarms (upcoming or ringing). A running timer is any
 * notification with a counting-down chronometer; otherwise the category and, for clock apps, the
 * wording decide, so paused timers and "Upcoming alarm" notifications are found too.
 */
fun detectClockKind(
    packageName: String,
    category: String?,
    title: String,
    text: String,
    `when`: Long,
    usesChronometer: Boolean,
    countDown: Boolean,
    /** What the clock app's own layout shows (see ClockViews), if it draws one. */
    layout: ClockViews.Info? = null,
    /** See [isRingingAlarm]. */
    ringing: Boolean = false,
    /** The notification channel's ID, often a plain English hint ("timer", "stopwatch", "upcoming_alarm"). */
    channelId: String? = null
): ClockInfo {
    val words = listOf(title, text, channelId.orEmpty().replace('_', ' ').replace('-', ' ')).joinToString(" ").lowercase()
    // What the notification says outweighs its channel ("firing_alarm_and_timer" names both).
    val said = "$title $text".lowercase()
    val saysAlarm = alarmWords.any { it in said } && timerWords.none { it in said }
    val isClockApp = isClockPackage(packageName)

    if (layout != null) {
        // The layout's chronometer is the live truth: a countdown is a timer, else a stopwatch.
        val layoutWords = words + " " + layout.details.joinToString(" ").lowercase()
        val kind = when {
            // A ringing alarm may draw a counting layout too (Samsung): its words tell.
            ringing && saysAlarm && timerWords.none { it in layoutWords } -> OverlayItemKind.ALARM
            layout.countDown || timerWords.any { it in layoutWords } -> OverlayItemKind.TIMER
            ringing -> OverlayItemKind.ALARM
            else -> OverlayItemKind.STOPWATCH
        }
        return ClockInfo(kind, layout.base, layout.running, layout.shownTime, layout.details, ringing)
    }
    if (ringing) {
        val kind = if (!saysAlarm && timerWords.any { it in words }) OverlayItemKind.TIMER else OverlayItemKind.ALARM
        // A ringing timer with Android's own chronometer keeps its live (over)time.
        return ClockInfo(kind, `when`, running = usesChronometer, ringing = true)
    }
    if (usesChronometer && countDown) return ClockInfo(OverlayItemKind.TIMER, `when`, true)
    if (category == "stopwatch") return ClockInfo(OverlayItemKind.STOPWATCH, `when`, usesChronometer)
    if (isClockApp) {
        when {
            !saysAlarm && timerWords.any { it in words } -> return ClockInfo(OverlayItemKind.TIMER, `when`, usesChronometer && countDown)
            stopwatchWords.any { it in words } || usesChronometer -> return ClockInfo(OverlayItemKind.STOPWATCH, `when`, usesChronometer)
            category == "alarm" || alarmWords.any { it in words } -> return ClockInfo(OverlayItemKind.ALARM, `when`)
        }
        return ClockInfo(OverlayItemKind.NORMAL)
    }
    // Other apps: Android's stopwatch category, or a running chronometer in the alarm category.
    if (category == "alarm" && usesChronometer) return ClockInfo(OverlayItemKind.TIMER, `when`, true)
    if (category == "alarm") return ClockInfo(OverlayItemKind.ALARM, `when`)
    return ClockInfo(OverlayItemKind.NORMAL)
}

/**
 * Whether a notification without MessagingStyle data is a conversation. The message category alone
 * isn't enough, as any app can declare it (a banking app's ads do): it takes a reply action or a
 * known messenger too. Without the category, it takes both; a reply action alone (mail, calendar)
 * or a social app's likes and posts are regular notifications.
 */
fun isConversationWithoutMessagingStyle(category: String?, hasReplyAction: Boolean, isMessenger: Boolean): Boolean =
    if (category == "msg") hasReplyAction || isMessenger else hasReplyAction && isMessenger

/** Which notifications the notification center showed before it became a set of [OverlayContentType]. */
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

/** Audio stream the listening tones play on; each follows its own system volume. */
enum class OverlaySoundChannel(@StringRes val label: Int, val usage: Int) {
    NOTIFICATION(R.string.channel_notification, android.media.AudioAttributes.USAGE_NOTIFICATION),
    MEDIA(R.string.channel_media, android.media.AudioAttributes.USAGE_MEDIA),
    /** Same stream as messages read aloud. */
    NAVIGATION(R.string.channel_voice, android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE),
    ASSISTANT(R.string.channel_assistant, android.media.AudioAttributes.USAGE_ASSISTANT),
    CALL(R.string.channel_call, android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION),
    ALARM(R.string.channel_alarm, android.media.AudioAttributes.USAGE_ALARM)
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

    /**
     * The text to show next to the image itself: empty if it only stands in for the image
     * ("📷 Photo", "Sent a photo", "Foto", "Sticker"), the caption without the camera emoji if the
     * image has one ("📷 Look at this" → "Look at this").
     */
    val imageCaption: String get() = imageCaptionOf(text)

    /**
     * Only a stand-in text like "📷 Photo" without the image (yet): messengers often post that
     * first and add the picture a moment later.
     */
    val isImagePlaceholderOnly: Boolean get() = !hasImage && text.isNotBlank() && imageCaptionOf(text).isEmpty()
}

private val leadingMediaEmojis = Regex("^[\\s\\x{1F4F7}\\x{1F4F8}\\x{1F5BC}\\x{1F39E}\\x{1F3DE}\\x{1F304}\\x{1F3A5}\\x{FE0F}]+")

/** What messengers write instead of a picture (lower case, without emojis and punctuation). */
private val imagePlaceholders = setOf(
    "photo", "a photo", "sent a photo", "sent an image", "image", "picture", "sticker", "sent a sticker", "gif",
    "foto", "ein foto", "hat ein foto gesendet", "foto gesendet", "bild", "sticker gesendet", "hat einen sticker gesendet",
    "photo envoyee", "a envoye une photo", "autocollant",
    "imagen", "foto enviada", "envio una foto", "envio un sticker",
    "immagine", "ha inviato una foto", "ha inviato uno sticker",
    "imagem", "enviou uma foto", "figurinha", "enviou uma figurinha",
    "afbeelding", "heeft een foto gestuurd",
    "zdjecie", "naklejka",
    "фото", "фотография", "изображение", "стикер",
    "фотографія", "зображення", "наліпка",
    "стікер", "fotoğraf", "çıkartma", "사진", "이미지", "스티커", "ảnh", "hình ảnh", "nhãn dán"
).mapTo(HashSet(), ::bareText)

/** Lower case, accents, emojis and punctuation removed: "📷 Foto!" → "foto". */
internal fun bareText(text: String): String =
    java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
        .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

internal fun imageCaptionOf(text: String): String {
    val bare = bareText(text)
    if (bare.isEmpty() || bare in imagePlaceholders) return ""
    return text.replace(leadingMediaEmojis, "").trim()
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
    val pictureBytes: ByteArray? = null,
    /** Timers, stopwatches and alarms; NORMAL for everything else. */
    val clock: ClockInfo = ClockInfo(OverlayItemKind.NORMAL)) {

    val kind: OverlayItemKind get() = clock.kind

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
    /** Presses the button or sends the reply. False if it couldn't be handed on. */
    val onPerform: (replyText: String?) -> Boolean
)

/** Notification.Action.SEMANTIC_ACTION_MARK_AS_READ (API 28 constant, usable on all levels). */
const val SEMANTIC_ACTION_MARK_AS_READ = 2

val OverlayNotificationAction.isMarkAsRead: Boolean
    get() = semanticAction == SEMANTIC_ACTION_MARK_AS_READ
