package de.marcely.notifsyncer.overlay.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.runtime.produceState
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import de.marcely.notifsyncer.overlay.OverlayConversationMessage
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private fun getGroupAndSender(item: OverlayNotificationItem, msg: OverlayConversationMessage): Pair<String, String> {
    val rawTitle = item.title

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

    val splitFromTitle = splitBoth(rawTitle)
    if (splitFromTitle != null) {
        return splitFromTitle
    }

    if (msg.sender != null) {
        val splitFromSender = splitBoth(msg.sender)
        if (splitFromSender != null) {
            return splitFromSender
        }
    }

    val isGroup = item.isConversation && (
        rawTitle.contains(" - ") ||
        rawTitle.contains(": ") ||
        (!item.subText.isNullOrBlank() && item.subText != item.title)
    )

    if (isGroup) {
        val groupName = item.subText?.takeIf { it.isNotBlank() && it != rawTitle } ?: rawTitle
        val senderName = msg.sender?.takeIf { it.isNotBlank() } ?: item.appName
        return Pair(groupName, senderName)
    }

    val grayText = if (item.isConversation && item.title.isNotBlank()) item.title else item.appName
    val orangeText = if (msg.isFromUser) "You" else (msg.sender ?: item.title.ifBlank { item.appName })
    return Pair(grayText, orangeText)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AndroidAutoNotificationCard(
    item: OverlayNotificationItem,
    simpleNotificationCenter: Boolean,
    replaceTextWithVoice: Boolean,
    speechLanguages: Set<String>,
    ttsVolume: Float = 1.5f,
    onDismiss: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    var isReplying by remember { mutableStateOf(false) }
    var replyText by remember { mutableStateOf("") }
    var replySentFeedback by remember { mutableStateOf(false) }
    var voiceState by remember { mutableStateOf(VoiceState.IDLE) }
    var speechRecognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var lastSpeechTime by remember { mutableStateOf(0L) }

    // One TTS engine for the whole overlay (provided by AndroidAutoOverlayView). Outside the
    // overlay there is no provider, so the card falls back to its own instance and owns it.
    val sharedTts = LocalOverlayTts.current
    val ownTts = remember(sharedTts) { if (sharedTts == null) OverlayTts(context) else null }
    val overlayTts = sharedTts ?: ownTts!!
    overlayTts.languages = speechLanguages
    overlayTts.volume = ttsVolume

    fun getOrCreateTts(): TextToSpeech = overlayTts.getOrCreate()

    fun speakText(
        text: String,
        queueMode: Int = TextToSpeech.QUEUE_FLUSH,
        params: Bundle? = null,
        onFinished: (() -> Unit)? = null
    ) {
        overlayTts.speak(item.key, text, queueMode, params, onFinished)
    }

    DisposableEffect(context, overlayTts) {
        onDispose {
            try {
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
            // Only silence speech this card started; never shut down the shared engine here.
            overlayTts.stopIfOwner(item.key)
            ownTts?.shutdown()
        }
    }

    var isExpanded by remember(item.key) { mutableStateOf(false) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000L)
            value = System.currentTimeMillis()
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

    var userReplies by remember(item.key) { mutableStateOf<List<OverlayConversationMessage>>(emptyList()) }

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
    val displayMessages = remember(localMessages, isExpanded) {
        localMessages.takeLast(if (isExpanded) 4 else 1)
    }

    val latestMsg = remember(localMessages) { localMessages.maxByOrNull { it.timestamp } }
    val isLatestFromUser = latestMsg?.isFromUser == true
    val showListenButton = if (item.isConversation) {
        localMessages.isNotEmpty() && !isLatestFromUser
    } else {
        item.title.isNotBlank() || item.text.isNotBlank()
    }

    var isListeningConvo by remember { mutableStateOf(false) }

    val lastUserMsgTime = remember(localMessages) {
        localMessages.filter { it.isFromUser }.maxOfOrNull { it.timestamp } ?: 0L
    }
    val unreadReceivedMessages = remember(localMessages, lastUserMsgTime) {
        localMessages
            .filter { !it.isFromUser && it.timestamp > lastUserMsgTime }
            .sortedBy { it.timestamp }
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
        colors = CardDefaults.cardColors(containerColor = AutoColors.Card),
        shape = RoundedCornerShape(24.dp)
    ) {
        Column(
            modifier = Modifier
                .clickable { isExpanded = !isExpanded }
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            val latestForHeader = displayMessages.lastOrNull() ?: OverlayConversationMessage(text = item.text, timestamp = item.postTime)
            val (conversationName, _) = remember(item, latestForHeader) { getGroupAndSender(item, latestForHeader) }
            val headline = when {
                item.isConversation && conversationName.isNotBlank() -> conversationName
                item.title.isNotBlank() -> item.title
                else -> item.appName
            }
            val isGroupConversation = item.isConversation && localMessages
                .filter { !it.isFromUser }
                .mapNotNull { it.sender?.takeIf { s -> s.isNotBlank() } }
                .let { senders -> senders.distinct().size > 1 || senders.any { it != headline } }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val avatarBitmap = remember(item.avatarBitmap) {
                    item.avatarBitmap?.asImageBitmap()
                }
                val appBitmap = remember(item.appIcon) {
                    try {
                        item.appIcon?.toBitmap(width = 64, height = 64)?.asImageBitmap()
                    } catch (_: Exception) {
                        null
                    }
                }

                Box(modifier = Modifier.size(48.dp)) {
                    when {
                        avatarBitmap != null -> Image(
                            bitmap = avatarBitmap,
                            contentDescription = headline,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                        )
                        appBitmap != null -> Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(AutoColors.ButtonBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = appBitmap,
                                contentDescription = item.appName,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        else -> Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(AutoColors.ButtonBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = headline.take(1).uppercase(),
                                color = AutoColors.TextPrimary,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    if (avatarBitmap != null && appBitmap != null) {
                        Image(
                            bitmap = appBitmap,
                            contentDescription = item.appName,
                            modifier = Modifier
                                .size(20.dp)
                                .align(Alignment.BottomEnd)
                                .clip(CircleShape)
                                .background(AutoColors.Card)
                                .border(2.dp, AutoColors.Card, CircleShape)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = headline,
                        color = AutoColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (headline == item.appName) formatRelativeTime(item.postTime, now)
                                   else "${item.appName} · ${formatRelativeTime(item.postTime, now)}",
                            color = AutoColors.TextSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (!simpleNotificationCenter) {
                            Spacer(modifier = Modifier.width(6.dp))
                            PillTag(item)
                        }
                    }
                }

                if (!simpleNotificationCenter) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss",
                            tint = AutoColors.TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (item.isConversation && displayMessages.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    displayMessages.forEach { msg ->
                        val (_, senderName) = remember(item, msg) { getGroupAndSender(item, msg) }
                        val showSender = msg.isFromUser || isGroupConversation
                        Text(
                            text = buildAnnotatedString {
                                if (showSender) {
                                    withStyle(SpanStyle(
                                        color = if (msg.isFromUser) AutoColors.Accent else AutoColors.TextPrimary,
                                        fontWeight = FontWeight.SemiBold
                                    )) {
                                        append(if (msg.isFromUser) "You" else senderName)
                                        append(": ")
                                    }
                                }
                                append(msg.text)
                            },
                            color = if (msg.isFromUser) AutoColors.TextSecondary else AutoColors.TextBody,
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                            maxLines = if (isExpanded) 6 else 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                val hiddenUnread = unreadReceivedMessages.size - displayMessages.count { !it.isFromUser && it.timestamp > lastUserMsgTime }
                if (!isExpanded && localMessages.size > 1) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (hiddenUnread > 0) "+$hiddenUnread more ${if (hiddenUnread == 1) "message" else "messages"}"
                               else "Show conversation",
                        color = AutoColors.Accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            } else {
                // Regular notification: plain title/text, no chat styling.
                if (item.title.isNotBlank() && headline != item.title) {
                    Text(
                        text = item.title,
                        color = AutoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                }
                if (item.text.isNotBlank()) {
                    Text(
                        text = item.text,
                        color = AutoColors.TextBody,
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        maxLines = if (isExpanded) 10 else 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!item.subText.isNullOrBlank() && item.subText != item.appName) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = item.subText,
                        color = AutoColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            val replyAction = if (item.isConversation) {
                item.actions.find { it.isReply }
            } else null

            val onPerformReply: (String) -> Unit = { text ->
                if (text.isNotBlank()) {
                    val newMsg = OverlayConversationMessage(
                        sender = "You",
                        text = text,
                        timestamp = System.currentTimeMillis(),
                        isFromUser = true
                    )
                    userReplies = userReplies + newMsg
                    replySentFeedback = false
                    replyAction?.onPerform(text)
                }
            }

            val onReplyClick: () -> Unit = {
                if (isReplying) {
                    try {
                        speechRecognizer?.destroy()
                    } catch (_: Exception) {}
                    speechRecognizer = null
                    playSound(SoundType.INVERTED_BLINK)
                    voiceState = VoiceState.IDLE
                    replyText = ""
                    isReplying = false
                    onInputFocusChanged(false)
                } else {
                    isReplying = true
                    replyText = ""
                    onInputFocusChanged(true)

                    if (replaceTextWithVoice) {
                        if (isListeningConvo) {
                            overlayTts.stop()
                            isListeningConvo = false
                        }

                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            Toast.makeText(context, "Please grant Microphone permission for voice replies", Toast.LENGTH_LONG).show()
                            voiceState = VoiceState.IDLE
                        } else if (SpeechRecognizer.isRecognitionAvailable(context)) {
                            playSound(SoundType.BLINK)
                            voiceState = VoiceState.LISTENING
                            lastSpeechTime = System.currentTimeMillis()

                            try {
                                val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                                recognizer.setRecognitionListener(object : RecognitionListener {
                                    override fun onReadyForSpeech(params: Bundle?) {}
                                    override fun onBeginningOfSpeech() {}
                                    override fun onRmsChanged(rmsdB: Float) {}
                                    override fun onBufferReceived(buffer: ByteArray?) {}
                                    override fun onEndOfSpeech() {
                                        // Audio input ended; speech recognition results arrive in onResults / onError
                                    }
                                    override fun onError(error: Int) {
                                        if (voiceState == VoiceState.CONFIRMING) return
                                        playSound(SoundType.INVERTED_BLINK)
                                        try {
                                            recognizer.destroy()
                                        } catch (_: Exception) {}
                                        speechRecognizer = null

                                        if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                                            Toast.makeText(context, "Language pack not installed. Please download it in Google App -> Voice -> Languages.", Toast.LENGTH_LONG).show()
                                        } else if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                                            Toast.makeText(context, "Voice recognition error ($error).", Toast.LENGTH_SHORT).show()
                                        }

                                        if (replyText.isBlank()) {
                                            val activeTts = getOrCreateTts()
                                            speakText(OverlayVoiceTranslations.getNothingSentText(activeTts, speechLanguages), TextToSpeech.QUEUE_FLUSH, null)
                                            voiceState = VoiceState.IDLE
                                            isReplying = false
                                            onInputFocusChanged(false)
                                        }
                                    }
                                    override fun onResults(results: Bundle?) {
                                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                        val textResult = matches?.firstOrNull()?.let { replaceSpokenEmojis(it) }
                                        if (!textResult.isNullOrBlank()) {
                                            replyText = textResult
                                            lastSpeechTime = System.currentTimeMillis()
                                            playSound(SoundType.INVERTED_BLINK)
                                            try { recognizer.destroy() } catch (_: Exception) {}
                                            speechRecognizer = null

                                            val activeTts = getOrCreateTts()
                                            voiceState = VoiceState.CONFIRMING
                                            val prompt = OverlayVoiceTranslations.getYourMessageText(replyText, activeTts, speechLanguages)
                                            speakText(prompt, TextToSpeech.QUEUE_FLUSH, null)
                                        } else if (replyText.isBlank()) {
                                            playSound(SoundType.INVERTED_BLINK)
                                            try { recognizer.destroy() } catch (_: Exception) {}
                                            speechRecognizer = null

                                            val activeTts = getOrCreateTts()
                                            speakText(OverlayVoiceTranslations.getNothingSentText(activeTts, speechLanguages), TextToSpeech.QUEUE_FLUSH, null)
                                            voiceState = VoiceState.IDLE
                                            replyText = ""
                                            isReplying = false
                                            onInputFocusChanged(false)
                                        }
                                    }
                                    override fun onPartialResults(results: Bundle?) {
                                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                        if (!matches.isNullOrEmpty()) {
                                            replyText = replaceSpokenEmojis(matches[0])
                                            lastSpeechTime = System.currentTimeMillis()
                                        }
                                    }
                                    override fun onEvent(eventType: Int, params: Bundle?) {}
                                })
                                val primaryLang = speechLanguages.firstOrNull()?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag()
                                val langCode = primaryLang.replace('_', '-')
                                val altLangCode = primaryLang.replace('-', '_')
                                val baseLang = if (primaryLang.contains("-")) primaryLang.substringBefore("-") else if (primaryLang.contains("_")) primaryLang.substringBefore("_") else primaryLang
                                val allLangs = (speechLanguages + listOf(langCode, altLangCode, baseLang)).filter { it.isNotBlank() }.distinct().joinToString(",")
                                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, langCode)
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, allLangs)
                                    putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
                                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
                                }
                                recognizer.startListening(intent)
                                speechRecognizer = recognizer
                            } catch (e: Exception) {
                                e.printStackTrace()
                                voiceState = VoiceState.IDLE
                            }
                        } else {
                            Toast.makeText(context, "Speech recognition not available on this device", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }

            val onListenClick: () -> Unit = {
                if (isListeningConvo) {
                    overlayTts.stop()
                    isListeningConvo = false
                } else {
                    val activeTts = getOrCreateTts()
                    val textToSpeak = if (item.isConversation) {
                        val messagesToSpeak = if (unreadReceivedMessages.isNotEmpty()) unreadReceivedMessages else localMessages.filter { !it.isFromUser }
                        if (messagesToSpeak.isEmpty()) {
                            ""
                        } else {
                            val firstMsg = messagesToSpeak.first()
                            val mainSender = firstMsg.sender?.takeIf { it.isNotBlank() && it != "You" }
                                ?: item.title.takeIf { it.isNotBlank() }
                                ?: item.appName
                            val header = if (mainSender.isNotBlank()) OverlayVoiceTranslations.getSays(mainSender, activeTts, speechLanguages) else ""
                            val body = messagesToSpeak.joinToString(". ") { it.text }
                            if (header.isNotBlank()) "$header: $body" else body
                        }
                    } else {
                        listOf(item.appName, item.title, item.text)
                            .map { it.trim() }
                            .filter { it.isNotBlank() }
                            .distinct()
                            .joinToString(". ")
                    }

                    if (textToSpeak.isNotBlank()) {
                        isListeningConvo = true
                        val params = Bundle().apply {
                            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "convo_${item.key}")
                        }
                        // Also fires when the speech is interrupted, so the button can't stay stuck.
                        speakText(textToSpeak, TextToSpeech.QUEUE_FLUSH, params) { isListeningConvo = false }
                    }
                }
            }

            val showListen = showListenButton && !(replaceTextWithVoice && isReplying)
            val extraActions = if (simpleNotificationCenter) emptyList() else item.actions.filter { !it.isReply }

            if (showListen || replyAction != null) {
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (showListen) {
                        AutoActionButton(
                            text = if (isListeningConvo) "Stop" else "Play",
                            icon = if (isListeningConvo) Icons.Default.Stop else Icons.Default.PlayArrow,
                            containerColor = if (isListeningConvo) AutoColors.Danger else AutoColors.AccentContainer,
                            contentColor = if (isListeningConvo) Color.White else AutoColors.Accent,
                            onClick = onListenClick,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (replyAction != null) {
                        AutoActionButton(
                            text = if (isReplying) "Cancel" else "Reply",
                            icon = when {
                                isReplying -> Icons.Default.Close
                                replaceTextWithVoice -> Icons.Default.Mic
                                else -> Icons.AutoMirrored.Filled.Reply
                            },
                            containerColor = if (isReplying) AutoColors.ButtonBgActive else AutoColors.ButtonBg,
                            contentColor = AutoColors.TextPrimary,
                            onClick = onReplyClick,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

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
                                containerColor = AutoColors.ButtonBg,
                                contentColor = AutoColors.TextBody
                            ),
                            shape = RoundedCornerShape(20.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            modifier = Modifier.height(40.dp)
                        ) {
                            Text(text = action.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
            }

            if (isReplying) {
                Spacer(modifier = Modifier.height(12.dp))
                if (replaceTextWithVoice) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(AutoColors.ButtonBg)
                            .padding(16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = null,
                                    tint = if (voiceState == VoiceState.LISTENING) Color(0xFFEF5350) else AutoColors.Accent,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = when (voiceState) {
                                        VoiceState.LISTENING -> "Listening..."
                                        VoiceState.CONFIRMING -> "Confirm Reply"
                                        else -> "Voice Reply"
                                    },
                                    color = AutoColors.TextPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            if (voiceState == VoiceState.CONFIRMING) {
                                TextButton(
                                    onClick = {
                                        val activeTts = getOrCreateTts()
                                        speakText(OverlayVoiceTranslations.getTryAgainText(activeTts, speechLanguages), TextToSpeech.QUEUE_FLUSH, null)
                                        replyText = ""
                                        voiceState = VoiceState.LISTENING
                                    }
                                ) {
                                    Text("Try Again", color = AutoColors.Accent, fontSize = 14.sp)
                                }
                            }
                        }

                        if (replyText.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "\"$replyText\"",
                                color = AutoColors.TextBody,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(
                                onClick = {
                                    if (replyText.isNotBlank()) {
                                        val activeTts = getOrCreateTts()
                                        speakText(OverlayVoiceTranslations.getOkSentText(activeTts, speechLanguages), TextToSpeech.QUEUE_FLUSH, null)
                                        try { speechRecognizer?.destroy() } catch (_: Exception) {}
                                        speechRecognizer = null
                                        onPerformReply(replyText)
                                        replyText = ""
                                        isReplying = false
                                        onInputFocusChanged(false)
                                    }
                                },
                                enabled = replyText.isNotBlank(),
                                colors = ButtonDefaults.buttonColors(containerColor = AutoColors.Accent, contentColor = AutoColors.PanelBg),
                                shape = RoundedCornerShape(24.dp),
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) {
                                Text("Send", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            }

                            Button(
                                onClick = {
                                    try { speechRecognizer?.destroy() } catch (_: Exception) {}
                                    speechRecognizer = null
                                    val activeTts = getOrCreateTts()
                                    speakText(OverlayVoiceTranslations.getNothingSentText(activeTts, speechLanguages), TextToSpeech.QUEUE_FLUSH, null)
                                    replyText = ""
                                    isReplying = false
                                    onInputFocusChanged(false)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AutoColors.ButtonBgActive, contentColor = AutoColors.TextPrimary),
                                shape = RoundedCornerShape(24.dp),
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) {
                                Text("Cancel", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = replyText,
                            onValueChange = { replyText = it },
                            placeholder = { Text("Type a reply…", color = AutoColors.TextSecondary, fontSize = 15.sp) },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = AutoColors.ButtonBg,
                                unfocusedContainerColor = AutoColors.ButtonBg,
                                focusedBorderColor = AutoColors.Accent,
                                unfocusedBorderColor = Color.Transparent,
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White
                            ),
                            shape = RoundedCornerShape(26.dp),
                            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 16.sp),
                            modifier = Modifier.weight(1f)
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        IconButton(
                            onClick = {
                                if (replyText.isNotBlank()) {
                                    try { speechRecognizer?.destroy() } catch (_: Exception) {}
                                    speechRecognizer = null
                                    onPerformReply(replyText)
                                    replyText = ""
                                    isReplying = false
                                    onInputFocusChanged(false)
                                }
                            },
                            modifier = Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(AutoColors.Accent)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send Reply",
                                tint = AutoColors.PanelBg,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
