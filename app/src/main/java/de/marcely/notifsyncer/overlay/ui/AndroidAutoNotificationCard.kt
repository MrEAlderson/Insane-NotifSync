package de.marcely.notifsyncer.overlay.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.overlay.OverlayConversationMessage
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private fun getGroupAndSender(item: OverlayNotificationItem, msg: OverlayConversationMessage): Pair<String, String> {
    val rawTitle = item.title

    // MessagingStyle tells us the conversation's name directly.
    val conversationTitle = item.conversationTitle?.takeIf { it.isNotBlank() }
    if (conversationTitle != null) {
        val sender = if (msg.isFromUser) "You" else (msg.sender?.takeIf { it.isNotBlank() } ?: rawTitle)
        return Pair(conversationTitle, sender)
    }

    fun splitBoth(text: String): Pair<String, String>? {
        val delimiters = listOf(" - ", ": ", " | ")
        for (delim in delimiters) {
            val idx = text.indexOf(delim)
            if (idx != -1) {
                val group = text.substring(0, idx).trim()
                val sender = text.substring(idx + delim.length).trim()
                if (group.isNotBlank() && sender.isNotBlank()) {
                    return Pair(group, sender)
                }
            }
        }
        return null
    }

    // Fallback for apps without MessagingStyle metadata: "Group: Sender" style titles.
    splitBoth(rawTitle)?.let { return it }
    msg.sender?.let { sender -> splitBoth(sender)?.let { return it } }

    if (item.isGroupConversation) {
        val groupName = item.subText?.takeIf { it.isNotBlank() && it != rawTitle } ?: rawTitle
        val senderName = msg.sender?.takeIf { it.isNotBlank() } ?: item.appName
        return Pair(groupName, senderName)
    }

    val grayText = if (item.isConversation && item.title.isNotBlank()) item.title else item.appName
    val senderText = if (msg.isFromUser) "You" else (msg.sender ?: item.title.ifBlank { item.appName })
    return Pair(grayText, senderText)
}

/**
 * One notification / conversation, styled after Android Auto.
 *
 * Tap plays it (reads it aloud), long-press expands it (or, in [compact] heads-up mode, opens the
 * notification center via [onOpen]). Play and replies mark the conversation as read.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun AndroidAutoNotificationCard(
    item: OverlayNotificationItem,
    simpleNotificationCenter: Boolean,
    replaceTextWithVoice: Boolean,
    speechLanguages: List<String>,
    ttsVolume: Float = 1.5f,
    isUnread: Boolean = true,
    /** Shows the "not seen" dot next to the name while [isUnread]. */
    showUnreadDot: Boolean = true,
    compact: Boolean = false,
    /** Messages of a conversation shown while expanded. */
    maxMessages: Int = 4,
    /** Messages of a conversation shown while collapsed (Android Auto shows only the latest). */
    collapsedMessages: Int = 1,
    /** Tapping the card expands it instead of playing it (and long-press does nothing). */
    tapToExpand: Boolean = false,
    autoStartReply: Boolean = false,
    onReplyStarted: () -> Unit = {},
    /** Expand this card once (e.g. when the notification center was opened from its heads-up). */
    autoExpand: Boolean = false,
    onExpandHandled: () -> Unit = {},
    onDismiss: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    /** Set where typing is impossible (heads-up window): a typed reply is handed to the panel. */
    onTypedReplyElsewhere: (() -> Unit)? = null,
    onOpen: (() -> Unit)? = null,
    onBusyChanged: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val colors = AutoColors
    val manager = remember(context) { (context.applicationContext as MessengerApp).overlayManager }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    // One TTS engine for the whole overlay (provided by AndroidAutoOverlayView). Outside the
    // overlay there is no provider, so the card falls back to its own instance and owns it.
    val sharedTts = LocalOverlayTts.current
    val displayOptions = LocalOverlayDisplayOptions.current
    val ownTts = remember(sharedTts) { if (sharedTts == null) OverlayTts(context) else null }
    val overlayTts = sharedTts ?: ownTts!!
    overlayTts.languages = speechLanguages
    overlayTts.volume = ttsVolume

    var isExpanded by remember(item.key) { mutableStateOf(false) }
    var isTypingReply by remember { mutableStateOf(false) }
    var replyText by remember { mutableStateOf("") }
    var isPlaying by remember { mutableStateOf(false) }
    /** The current voice flow was started by Play (so it ends by marking the message read). */
    var voiceFromPlay by remember { mutableStateOf(false) }
    val voice = remember(item.key, overlayTts) { VoiceReplyController(context, overlayTts, item.key) }

    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000L)
            value = System.currentTimeMillis()
        }
    }

    DisposableEffect(voice, overlayTts) {
        onDispose {
            voice.dispose()
            // Only silence speech this card started; never shut down the shared engine here.
            overlayTts.stopIfOwner(item.key)
            ownTts?.shutdown()
        }
    }

    // Regular notifications are never turned into chat messages; only real conversations are.
    val incomingMessages = remember(item.isConversation, item.messages, item.text, item.postTime, item.title, item.appName) {
        if (!item.isConversation) {
            emptyList()
        } else if (item.messages.isNotEmpty()) {
            item.messages
        } else if (item.text.isNotBlank()) {
            listOf(
                OverlayConversationMessage(
                    sender = if (item.title.isNotBlank()) item.title else item.appName,
                    text = item.text,
                    timestamp = item.postTime,
                    isFromUser = false
                )
            )
        } else {
            emptyList()
        }
    }

    // Replies sent from the overlay live in the manager, so they survive the panel closing.
    val sentReplies by manager.sentReplies.collectAsState()
    val userReplies = sentReplies[item.getConversationKey()].orEmpty()

    val localMessages = remember(incomingMessages, userReplies) {
        val pendingReplies = mutableListOf<OverlayConversationMessage>()
        val incomingCounts = incomingMessages.groupingBy { it.text.trim().lowercase() }.eachCount().toMutableMap()

        for (reply in userReplies) {
            val key = reply.text.trim().lowercase()
            val count = incomingCounts.getOrDefault(key, 0)
            if (count > 0) {
                incomingCounts[key] = count - 1
            } else {
                pendingReplies.add(reply)
            }
        }

        (incomingMessages + pendingReplies)
            .distinctBy { "${if (it.isFromUser) "user" else (it.sender ?: "")}_${it.text.trim()}_${it.timestamp}" }
            .sortedBy { it.timestamp }
    }

    // Like Android Auto: only the latest message by default, the recent history when expanded.
    val collapsedCount = collapsedMessages.coerceAtLeast(1)
    val expandedCount = maxMessages.coerceAtLeast(collapsedCount)
    val displayMessages = remember(localMessages, isExpanded, compact, collapsedCount, expandedCount) {
        localMessages.takeLast(
            when {
                compact -> 1
                isExpanded -> expandedCount
                else -> collapsedCount
            }
        )
    }

    val lastUserMsgTime = remember(localMessages) {
        localMessages.filter { it.isFromUser }.maxOfOrNull { it.timestamp } ?: 0L
    }
    val unreadReceivedMessages = remember(localMessages, lastUserMsgTime) {
        localMessages
            .filter { !it.isFromUser && it.timestamp > lastUserMsgTime }
            .sortedBy { it.timestamp }
    }

    val latestMsg = localMessages.lastOrNull()
    val canPlay = if (item.isConversation) {
        localMessages.any { !it.isFromUser } && latestMsg?.isFromUser != true
    } else {
        item.title.isNotBlank() || item.text.isNotBlank()
    }

    val latestForHeader = displayMessages.lastOrNull() ?: OverlayConversationMessage(text = item.text, timestamp = item.postTime)
    val (conversationName, _) = remember(item, latestForHeader) { getGroupAndSender(item, latestForHeader) }
    val headline = when {
        item.isConversation && conversationName.isNotBlank() -> conversationName
        item.title.isNotBlank() -> item.title
        else -> item.appName
    }
    val isGroup = item.isConversation && (item.isGroupConversation || localMessages
        .filter { !it.isFromUser }
        .mapNotNull { it.senderKey ?: it.sender?.takeIf { s -> s.isNotBlank() } }
        .distinct().size > 1)

    val replyAction = if (item.isConversation) item.actions.find { it.isReply } else null

    fun markRead() = manager.markAsRead(item)

    voice.languages = speechLanguages
    voice.recipient = headline
    voice.onSend = { text ->
        // Shown in the history right away; marks it read here without clearing the app's notification.
        manager.recordSentReply(item, text)
        replyAction?.onPerform(text)
    }
    voice.onFinished = { sent ->
        // After Play without a reply: mark read like Android Auto (a reply already did it).
        if (!sent && voiceFromPlay) markRead()
        voiceFromPlay = false
    }

    val busy = isPlaying || voice.isActive || isTypingReply
    LaunchedEffect(busy) { onBusyChanged(busy) }

    /** A message as read aloud: an image-only message says what it is. */
    fun spokenText(msg: OverlayConversationMessage, tts: TextToSpeech): String =
        msg.text.ifBlank { if (msg.hasImage) OverlayVoiceTranslations.getImageMessageText(msg.isSticker, tts, speechLanguages) else "" }

    fun buildSpeech(tts: TextToSpeech): String {
        return if (item.isConversation) {
            val messagesToSpeak = unreadReceivedMessages.ifEmpty { localMessages.filter { !it.isFromUser } }
            if (messagesToSpeak.isEmpty()) return ""
            if (isGroup) {
                // Group chats: name each sender, like Android Auto ("Anna says ... Ben says ...").
                headline + ". " + messagesToSpeak.joinToString(". ") { msg ->
                    val (_, sender) = getGroupAndSender(item, msg)
                    OverlayVoiceTranslations.getSays(sender, tts, speechLanguages) + ": " + spokenText(msg, tts)
                }
            } else {
                val sender = messagesToSpeak.first().sender?.takeIf { it.isNotBlank() && it != "You" } ?: headline
                OverlayVoiceTranslations.getSays(sender, tts, speechLanguages) + ": " +
                        messagesToSpeak.joinToString(". ") { spokenText(it, tts) }
            }
        } else {
            listOf(item.appName, item.title, item.text)
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(". ")
        }
    }

    fun togglePlay() {
        if (isPlaying) {
            overlayTts.stop()
            isPlaying = false
            return
        }
        voice.cancel(spoken = false)
        val textToSpeak = buildSpeech(overlayTts.getOrCreate())
        if (textToSpeak.isBlank()) return
        isPlaying = true
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "convo_${item.key}_${System.nanoTime()}")
        }
        // Also fires when the speech is interrupted, so the button can't stay stuck.
        overlayTts.speak(item.key, textToSpeak, TextToSpeech.QUEUE_FLUSH, params) { completed ->
            mainHandler.post {
                isPlaying = false
                if (!completed) return@post
                if (replyAction != null && replaceTextWithVoice) {
                    // Android Auto: after reading a message, offer to reply by voice.
                    voiceFromPlay = true
                    voice.offerReply()
                } else {
                    markRead()
                }
            }
        }
    }

    fun startReply() {
        if (replyAction == null) return
        if (replaceTextWithVoice) {
            if (voice.isActive) {
                voice.cancel()
            } else {
                overlayTts.stop()
                isPlaying = false
                voiceFromPlay = false
                voice.startDictation()
            }
            return
        }
        val elsewhere = onTypedReplyElsewhere
        if (elsewhere != null) {
            elsewhere()
            return
        }
        isTypingReply = !isTypingReply
        replyText = ""
        onInputFocusChanged(isTypingReply)
    }

    fun sendTypedReply() {
        val text = replyText
        if (text.isBlank()) return
        voice.onSend(text)
        replyText = ""
        isTypingReply = false
        onInputFocusChanged(false)
    }

    fun cancelTypedReply() {
        isTypingReply = false
        replyText = ""
        onInputFocusChanged(false)
    }

    // The panel window is focusable only while a reply is typed, and a focusable overlay takes the
    // back key (and keyboard) from the app underneath. If this card leaves the list mid-reply
    // (notification removed, panel closed), hand focus back so the window doesn't stay focusable.
    val currentIsTypingReply by rememberUpdatedState(isTypingReply)
    val currentOnInputFocusChanged by rememberUpdatedState(onInputFocusChanged)
    DisposableEffect(Unit) {
        onDispose { if (currentIsTypingReply) currentOnInputFocusChanged(false) }
    }

    val replyFocus = remember { FocusRequester() }
    LaunchedEffect(isTypingReply) {
        if (isTypingReply) {
            // Give the window a frame to become focusable before asking for the keyboard.
            delay(120)
            try { replyFocus.requestFocus() } catch (_: Exception) {}
        }
    }

    // A reply requested from outside (heads-up "Reply") starts as soon as the card is shown.
    LaunchedEffect(autoExpand) {
        if (autoExpand) {
            isExpanded = true
            onExpandHandled()
        }
    }

    LaunchedEffect(autoStartReply) {
        if (autoStartReply) {
            onReplyStarted()
            if (!isTypingReply && !voice.isActive) startReply()
        }
    }

    val cardOffsetX = remember { Animatable(0f) }
    val coroutineScope = rememberCoroutineScope()
    var isDismissingCard by remember { mutableStateOf(false) }

    val density = LocalDensity.current
    val cardSwipeThreshold = remember(density) { with(density) { 90.dp.toPx() } }

    val currentOffsetX = cardOffsetX.value
    val cardAlpha = (1f - (abs(currentOffsetX) / (cardSwipeThreshold * 3f))).coerceIn(0f, 1f)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .offset { IntOffset(currentOffsetX.roundToInt(), 0) }
            .alpha(cardAlpha)
            .let {
                if (!isDismissingCard) {
                    it.pointerInput(item.key) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                val endX = cardOffsetX.value
                                if (abs(endX) > cardSwipeThreshold) {
                                    isDismissingCard = true
                                    coroutineScope.launch {
                                        val targetX = if (endX > 0) 1000f else -1000f
                                        cardOffsetX.animateTo(
                                            targetValue = targetX,
                                            animationSpec = tween(durationMillis = 120, easing = FastOutLinearInEasing)
                                        )
                                        onDismiss()
                                    }
                                } else {
                                    coroutineScope.launch {
                                        cardOffsetX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                                    }
                                }
                            },
                            onDragCancel = {
                                coroutineScope.launch {
                                    cardOffsetX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                                }
                            },
                            onHorizontalDrag = { _, dragAmount ->
                                if (!isDismissingCard) {
                                    coroutineScope.launch {
                                        cardOffsetX.snapTo(cardOffsetX.value + dragAmount)
                                    }
                                }
                            }
                        )
                    }
                } else it
            },
        colors = CardDefaults.cardColors(containerColor = colors.Card),
        shape = RoundedCornerShape(24.dp)
    ) {
        Column(
            modifier = Modifier
                .combinedClickable(
                    onClick = {
                        when {
                            // In the banner there is nothing to expand: open the notification center.
                            tapToExpand && compact -> onOpen?.invoke()
                            tapToExpand -> isExpanded = !isExpanded
                            canPlay -> togglePlay()
                            else -> isExpanded = !isExpanded
                        }
                    },
                    onLongClick = if (tapToExpand) null else {
                        { if (compact) onOpen?.invoke() else isExpanded = !isExpanded }
                    }
                )
                // The heads-up window is sized to its content: animating the size there makes the
                // window resize every frame, which the system applies a frame late (jumping).
                .let { if (compact) it else it.animateContentSize() }
                .padding(horizontal = 16.dp, vertical = if (compact) 12.dp else 14.dp)
        ) {
            // ---- Header: avatar, name, app · time · device, dismiss ----
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val avatarSize = if (compact) 44.dp else 48.dp
                val avatarBitmap = remember(item.avatarBitmap) { item.avatarBitmap?.asImageBitmap() }
                val appBitmap = remember(item.appIcon) {
                    try {
                        item.appIcon?.toBitmap(width = 64, height = 64)?.asImageBitmap()
                    } catch (_: Exception) {
                        null
                    }
                }

                Box(modifier = Modifier.size(avatarSize)) {
                    if (avatarBitmap != null || item.isConversation || appBitmap == null) {
                        // Contacts without a photo get a colored letter avatar.
                        AutoAvatar(bitmap = avatarBitmap, name = headline, size = avatarSize)
                    } else {
                        Box(
                            modifier = Modifier
                                .size(avatarSize)
                                .clip(CircleShape)
                                .background(colors.ButtonBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(bitmap = appBitmap, contentDescription = item.appName, modifier = Modifier.size(avatarSize * 0.62f))
                        }
                    }
                    if (appBitmap != null && (avatarBitmap != null || item.isConversation)) {
                        Image(
                            bitmap = appBitmap,
                            contentDescription = item.appName,
                            modifier = Modifier
                                .size(20.dp)
                                .align(Alignment.BottomEnd)
                                .clip(CircleShape)
                                .background(colors.Card)
                                .border(2.dp, colors.Card, CircleShape)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = headline,
                            color = colors.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isUnread && showUnreadDot) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(colors.Accent)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    val subtitle = buildList {
                        if (headline != item.appName) add(item.appName)
                        add(formatRelativeTime(item.postTime, now))
                        if (item.isRemote && displayOptions.showRemoteDeviceName) item.remoteDeviceName?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }.joinToString(" · ")
                    Text(
                        text = subtitle,
                        color = colors.TextSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (compact || !simpleNotificationCenter) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss",
                            tint = colors.TextSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // ---- Body ----
            val bodyColor = if (isUnread) colors.TextBody else colors.TextSecondary
            if (item.isConversation && displayMessages.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    displayMessages.forEach { msg ->
                        val (_, senderName) = remember(item, msg) { getGroupAndSender(item, msg) }
                        val showSender = msg.isFromUser || isGroup
                        Row(verticalAlignment = Alignment.Top) {
                            if (msg.isFromUser) {
                                // Your own message (e.g. a reply sent from here).
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Sent by you",
                                    tint = colors.Accent,
                                    modifier = Modifier
                                        .padding(top = 3.dp)
                                        .size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            } else if (isGroup) {
                                // Group chats show who wrote each message.
                                val senderBitmap = remember(msg.senderAvatar) { msg.senderAvatar?.asImageBitmap() }
                                AutoAvatar(
                                    bitmap = senderBitmap,
                                    name = senderName,
                                    size = 22.dp,
                                    modifier = Modifier.padding(top = 1.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            // The image itself only where there's room for it (not in the heads-up).
                            val showImage = msg.hasImage && displayOptions.showImages && !compact
                            Column {
                                // Image-only: a label instead, unless the image itself is shown.
                                val shownText = msg.text.ifBlank {
                                    if (msg.hasImage && !showImage) OverlayVoiceTranslations.getImageLabel(msg.isSticker, null, speechLanguages) else ""
                                }
                                if (showSender || shownText.isNotBlank()) {
                                    Text(
                                        text = buildAnnotatedString {
                                            if (showSender) {
                                                withStyle(SpanStyle(
                                                    color = if (msg.isFromUser) colors.Accent else colors.TextPrimary,
                                                    fontWeight = FontWeight.SemiBold
                                                )) {
                                                    append(if (msg.isFromUser) "You" else senderName)
                                                    if (shownText.isNotBlank()) append(": ")
                                                }
                                            }
                                            append(shownText)
                                        },
                                        color = if (msg.isFromUser) colors.TextSecondary else bodyColor,
                                        fontSize = 15.sp,
                                        lineHeight = 20.sp,
                                        maxLines = when {
                                            compact -> 1
                                            isExpanded -> 6
                                            else -> 2
                                        },
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (showImage) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    NotificationImage(
                                        bytes = msg.imageBytes,
                                        uri = msg.imageUri,
                                        isSticker = msg.isSticker,
                                        maxHeight = if (msg.isSticker) 120.dp else if (isExpanded) 320.dp else 180.dp,
                                        onClick = { isExpanded = !isExpanded }
                                    )
                                }
                            }
                        }
                    }
                }

                val hiddenCount = localMessages.size - displayMessages.size
                // Whether expanding would show more than is visible now.
                if (!compact && hiddenCount > 0) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "+$hiddenCount earlier ${if (hiddenCount == 1) "message" else "messages"}",
                        color = colors.Accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            } else {
                // Regular notification: plain title/text, no chat styling.
                if (item.title.isNotBlank() && headline != item.title) {
                    Text(
                        text = item.title,
                        color = colors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                }
                if (item.text.isNotBlank()) {
                    Text(
                        text = item.text,
                        color = bodyColor,
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        maxLines = when {
                            compact -> 1
                            isExpanded -> 10
                            else -> 2
                        },
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!compact && displayOptions.showImages && (item.pictureBitmap != null || item.pictureBytes != null)) {
                    Spacer(modifier = Modifier.height(8.dp))
                    NotificationImage(
                        bitmap = item.pictureBitmap,
                        bytes = item.pictureBytes,
                        isSticker = false,
                        maxHeight = if (isExpanded) 320.dp else 160.dp,
                        fillWidth = true,
                        onClick = { isExpanded = !isExpanded }
                    )
                }
                if (!compact && !item.subText.isNullOrBlank() && item.subText != item.appName) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = item.subText,
                        color = colors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // ---- Play / Reply ----
            val showPlay = canPlay && !voice.isActive
            // While the voice sheet is open it has all the controls (incl. Cancel), so the Play /
            // Reply row is hidden instead of turning Reply into a second Cancel button.
            if (!voice.isActive && (showPlay || replyAction != null)) {
                Spacer(modifier = Modifier.height(if (compact) 10.dp else 14.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (showPlay) {
                        AutoActionButton(
                            text = if (isPlaying) "Stop" else "Play",
                            icon = if (isPlaying) null else Icons.Default.PlayArrow,
                            leading = if (isPlaying) { { SpeakingWaveform(color = colors.OnAccent) } } else null,
                            containerColor = if (isPlaying) colors.Accent else colors.AccentContainer,
                            contentColor = if (isPlaying) colors.OnAccent else colors.Accent,
                            onClick = { togglePlay() },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (replyAction != null) {
                        val replying = isTypingReply || voice.isActive
                        AutoActionButton(
                            text = if (replying) "Cancel" else "Reply",
                            icon = when {
                                replying -> Icons.Default.Close
                                replaceTextWithVoice -> Icons.Default.Mic
                                else -> Icons.AutoMirrored.Filled.Reply
                            },
                            containerColor = if (replying) colors.ButtonBgActive else colors.ButtonBg,
                            contentColor = colors.TextPrimary,
                            onClick = { startReply() },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // ---- Other app actions ----
            val extraActions = if (simpleNotificationCenter || compact) emptyList() else item.actions.filter { !it.isReply }
            if (extraActions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    extraActions.forEach { action ->
                        Button(
                            onClick = { action.onPerform(null) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.ButtonBg,
                                contentColor = colors.TextBody
                            ),
                            shape = RoundedCornerShape(24.dp),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text(text = action.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
            }

            // ---- Voice reply sheet ----
            if (voice.isActive) {
                Spacer(modifier = Modifier.height(12.dp))
                VoiceSheet(voice = voice, recipient = headline)
            }

            // ---- Typed reply ----
            if (isTypingReply) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = replyText,
                        onValueChange = { replyText = it },
                        placeholder = { Text("Type a reply…", color = colors.TextSecondary, fontSize = 15.sp) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.ButtonBg,
                            unfocusedContainerColor = colors.ButtonBg,
                            focusedBorderColor = colors.Accent,
                            unfocusedBorderColor = Color.Transparent,
                            focusedTextColor = colors.TextPrimary,
                            unfocusedTextColor = colors.TextPrimary
                        ),
                        shape = RoundedCornerShape(26.dp),
                        textStyle = TextStyle(fontSize = 16.sp),
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(replyFocus)
                            // Back first closes the keyboard (the IME takes it); the next back
                            // cancels the reply, like the Cancel button, instead of being swallowed.
                            .onPreviewKeyEvent { event ->
                                if (event.key != Key.Back) return@onPreviewKeyEvent false
                                if (event.type == KeyEventType.KeyUp) cancelTypedReply()
                                true
                            }
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    IconButton(
                        onClick = { sendTypedReply() },
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(colors.Accent)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send Reply",
                            tint = colors.OnAccent,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}

/** Full-width listening sheet with a large animated mic, like Android Auto's voice UI. */
@Composable
private fun VoiceSheet(voice: VoiceReplyController, recipient: String) {
    val colors = AutoColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(colors.ButtonBg)
            .padding(16.dp)
    ) {
        // Mic on the left, status and dictated text next to it: the row is as tall as the mic, so
        // the sheet keeps its height while dictating without reserving empty space.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ListeningMic(
                active = voice.micActive,
                level = voice.level,
                icon = Icons.Default.Mic,
                color = if (voice.micActive) colors.Accent else colors.ButtonBgActive,
                onColor = if (voice.micActive) colors.OnAccent else colors.TextPrimary,
                size = 56.dp
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when (voice.phase) {
                        VoiceReplyController.Phase.ASKING_REPLY -> "Reply to $recipient?"
                        VoiceReplyController.Phase.DICTATING -> when {
                            voice.isTranscribing -> "Transcribing…"
                            voice.micActive -> "Listening…"
                            else -> "Speak your message"
                        }
                        VoiceReplyController.Phase.CONFIRMING -> "Send to $recipient?"
                        VoiceReplyController.Phase.IDLE -> ""
                    },
                    color = colors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (voice.transcript.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "“${voice.transcript}”",
                        color = colors.TextBody,
                        fontSize = 16.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            when (voice.phase) {
                VoiceReplyController.Phase.ASKING_REPLY -> {
                    AutoActionButton("Reply", Icons.Default.Mic, colors.Accent, colors.OnAccent, { voice.startDictation(withPrompt = true) }, Modifier.weight(1f))
                    AutoActionButton("No", Icons.Default.Close, colors.ButtonBgActive, colors.TextPrimary, { voice.cancel(spoken = false) }, Modifier.weight(1f))
                }
                VoiceReplyController.Phase.DICTATING -> {
                    if (voice.transcript.isNotBlank()) {
                        AutoActionButton("Done", null, colors.Accent, colors.OnAccent, { voice.finishDictation() }, Modifier.weight(1f))
                    }
                    AutoActionButton("Cancel", Icons.Default.Close, colors.ButtonBgActive, colors.TextPrimary, { voice.cancel() }, Modifier.weight(1f))
                }
                VoiceReplyController.Phase.CONFIRMING -> {
                    AutoActionButton("Send", Icons.AutoMirrored.Filled.Send, colors.Accent, colors.OnAccent, { voice.send() }, Modifier.weight(1.3f))
                    AutoActionButton("Change", null, colors.ButtonBgActive, colors.TextPrimary, { voice.retry() }, Modifier.weight(1f))
                    AutoActionButton("Cancel", null, colors.ButtonBgActive, colors.TextPrimary, { voice.cancel() }, Modifier.weight(1f))
                }
                VoiceReplyController.Phase.IDLE -> {}
            }
        }
    }
}


/**
 * A picture or sticker of a notification, decoded off the main thread and downsampled to its
 * displayed size. Photos are rounded and cropped to [maxHeight]; stickers are shown whole, without
 * a frame. Nothing is shown while loading or if it can't be read.
 */
@Composable
private fun NotificationImage(
    bitmap: android.graphics.Bitmap? = null,
    bytes: ByteArray? = null,
    uri: android.net.Uri? = null,
    isSticker: Boolean,
    maxHeight: androidx.compose.ui.unit.Dp,
    fillWidth: Boolean = false,
    /** Tapping the picture: expands or collapses the card (and with it the picture). */
    onClick: (() -> Unit)? = null
) {
    val context = LocalContext.current
    // Keyed by content: every update of a chat notification brings new (equal) byte arrays.
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(bitmap?.asImageBitmap(), bitmap, bytes?.contentHashCode(), uri) {
        if (bitmap != null) return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val data = bytes ?: uri?.let {
                de.marcely.notifsyncer.network.notification.NotificationImages.loadImage(context.applicationContext, it)
            }
            data?.let { decodeSampled(it, 720) }?.asImageBitmap()
        }
    }
    val shown = image ?: return
    val aspect = (shown.width.toFloat() / shown.height.coerceAtLeast(1)).coerceIn(0.4f, 3f)
    var modifier: Modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier.widthIn(max = if (isSticker) 120.dp else if (maxHeight > 180.dp) 320.dp else 240.dp)
    modifier = modifier.heightIn(max = maxHeight)
    if (!isSticker) modifier = modifier.clip(RoundedCornerShape(12.dp))
    if (onClick != null) modifier = modifier.clickable(onClick = onClick)
    Image(
        bitmap = shown,
        contentDescription = if (isSticker) "Sticker" else "Picture",
        contentScale = if (isSticker) androidx.compose.ui.layout.ContentScale.Fit else androidx.compose.ui.layout.ContentScale.Crop,
        modifier = modifier.aspectRatio(aspect, matchHeightConstraintsFirst = !fillWidth)
    )
}

/** Decodes [bytes] at no more than about [maxSide] pixels on the longer side. */
private fun decodeSampled(bytes: ByteArray, maxSide: Int): android.graphics.Bitmap? = try {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
} catch (_: Exception) {
    null
}
