package de.marcely.notifsyncer.overlay.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val timeFormatterThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat {
        return SimpleDateFormat("HH:mm", Locale.getDefault())
    }
}

private fun formatTime(timestamp: Long): String {
    return (timeFormatterThreadLocal.get() ?: SimpleDateFormat("HH:mm", Locale.getDefault())).format(Date(timestamp))
}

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
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    var isTtsInitialized by remember { mutableStateOf(false) }
    var pendingSpeech by remember { mutableStateOf<Triple<String, Int, Bundle?>?>(null) }
    var lastSpeechTime by remember { mutableStateOf(0L) }

    fun getOrCreateTts(): TextToSpeech {
        var engine = tts
        if (engine == null) {
            isTtsInitialized = false
            engine = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    isTtsInitialized = true
                    val primaryLang = speechLanguages.firstOrNull()?.takeIf { it.isNotBlank() }
                    engine?.language = if (primaryLang != null) {
                        Locale.forLanguageTag(primaryLang)
                    } else {
                        Locale.getDefault()
                    }
                    engine?.setSpeechRate(1.2f)
                    try {
                        engine?.setAudioAttributes(
                            android.media.AudioAttributes.Builder()
                                .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                    } catch (_: Exception) {}

                    pendingSpeech?.let { (text, queueMode, params) ->
                        try {
                            val finalParams = params ?: Bundle()
                            if (!finalParams.containsKey(TextToSpeech.Engine.KEY_PARAM_VOLUME)) {
                                finalParams.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, ttsVolume)
                            }
                            engine?.speak(text, queueMode, finalParams, finalParams.getString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID))
                        } catch (_: Exception) {}
                        pendingSpeech = null
                    }
                } else {
                    isTtsInitialized = false
                }
            }
            tts = engine
        }
        return engine
    }

    fun speakText(text: String, queueMode: Int = TextToSpeech.QUEUE_FLUSH, params: Bundle? = null) {
        val activeTts = getOrCreateTts()
        val finalParams = params ?: Bundle()
        if (!finalParams.containsKey(TextToSpeech.Engine.KEY_PARAM_VOLUME)) {
            finalParams.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, ttsVolume)
        }
        if (isTtsInitialized) {
            try {
                activeTts.speak(text, queueMode, finalParams, finalParams.getString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID))
            } catch (_: Exception) {}
        } else {
            pendingSpeech = Triple(text, queueMode, finalParams)
        }
    }

    // The TTS engine is created lazily by speakText() on first use. Creating it eagerly here meant
    // every visible card spun up its own engine (and service binding) even if it never spoke.

    DisposableEffect(context) {
        onDispose {
            try {
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
            tts?.stop()
            tts?.shutdown()
            tts = null
        }
    }

    val incomingMessages = remember(item.messages, item.text, item.postTime, item.title, item.appName) {
        if (item.messages.isNotEmpty()) {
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

    val displayMessages = remember(localMessages) {
        localMessages.sortedByDescending { it.timestamp }.take(4)
    }

    val latestMsg = remember(localMessages) { localMessages.maxByOrNull { it.timestamp } }
    val isLatestFromUser = latestMsg?.isFromUser == true
    val showListenButton = localMessages.isNotEmpty() && !isLatestFromUser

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
            .border(width = 1.dp, color = Color(0xFF2A2D3C), shape = RoundedCornerShape(16.dp))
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
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1C1E26)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    val avatarBitmap = remember(item.avatarBitmap) {
                        item.avatarBitmap?.asImageBitmap()
                    }
                    val appBitmap = remember(item.appIcon) {
                        try {
                            item.appIcon?.toBitmap(width = 48, height = 48)?.asImageBitmap()
                        } catch (_: Exception) {
                            null
                        }
                    }

                    if (avatarBitmap != null) {
                        Box(modifier = Modifier.size(32.dp)) {
                            Image(
                                bitmap = avatarBitmap,
                                contentDescription = item.title,
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .border(1.dp, Color(0xFF3D82F6), CircleShape)
                            )
                            if (appBitmap != null) {
                                Image(
                                    bitmap = appBitmap,
                                    contentDescription = item.appName,
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clip(CircleShape)
                                        .align(Alignment.BottomEnd)
                                        .border(1.dp, Color(0xFF1C1E26), CircleShape)
                                )
                            }
                        }
                    } else if (appBitmap != null) {
                        Image(
                            bitmap = appBitmap,
                            contentDescription = item.appName,
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF333748)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = item.appName.take(1).uppercase(),
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Column {
                        val firstMsg = displayMessages.firstOrNull() ?: OverlayConversationMessage(text = item.text, timestamp = item.postTime)
                        val (groupName, _) = remember(item, firstMsg) { getGroupAndSender(item, firstMsg) }
                        Text(
                            text = if (item.isConversation && item.title.isNotBlank()) groupName else item.appName,
                            color = Color(0xFF9095A6),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = formatTime(item.postTime),
                            color = Color(0xFF6B7082),
                            fontSize = 10.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (!simpleNotificationCenter) {
                    PillTag(item)
                }
            }

            if (item.title.isNotBlank() && !item.isConversation) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = item.title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (displayMessages.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF14161F))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    displayMessages.forEachIndexed { index, msg ->
                        val isTop = index == 0
                        val (_, senderName) = remember(item, msg) { getGroupAndSender(item, msg) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (msg.isFromUser) Color(0xFF1E2D3B) else Color(0xFF222533))
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = if (msg.isFromUser) "You" else senderName,
                                        color = if (msg.isFromUser) Color(0xFF64B5F6) else Color(0xFFFFB74D),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = formatTime(msg.timestamp),
                                        color = Color(0xFF6B7082),
                                        fontSize = 9.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = msg.text,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    maxLines = if (isTop) 3 else 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            } else {
                if (item.text.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = item.text,
                        color = Color(0xFFC5C9D6),
                        fontSize = 13.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (!item.subText.isNullOrEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = item.subText,
                    color = Color(0xFF888E9E),
                    fontSize = 11.sp
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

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

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (showListenButton && !(replaceTextWithVoice && isReplying)) {
                    Button(
                        onClick = {
                            if (isListeningConvo) {
                                try {
                                    tts?.stop()
                                } catch (_: Exception) {}
                                isListeningConvo = false
                            } else {
                                val messagesToSpeak = if (unreadReceivedMessages.isNotEmpty()) unreadReceivedMessages else localMessages.filter { !it.isFromUser }
                                if (messagesToSpeak.isNotEmpty()) {
                                    isListeningConvo = true
                                    val activeTts = getOrCreateTts()
                                    val firstMsg = messagesToSpeak.first()
                                    val mainSender = firstMsg.sender?.takeIf { it.isNotBlank() && it != "You" }
                                        ?: item.title.takeIf { it.isNotBlank() }
                                        ?: item.appName
                                    val header = if (mainSender.isNotBlank()) OverlayVoiceTranslations.getSays(mainSender, activeTts, speechLanguages) else ""
                                    val body = messagesToSpeak.joinToString(". ") { it.text }
                                    val textToSpeak = if (header.isNotBlank()) "$header: $body" else body

                                    activeTts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                        override fun onStart(utteranceId: String?) {}
                                        override fun onDone(utteranceId: String?) {
                                            isListeningConvo = false
                                        }
                                        @Deprecated("Deprecated in Java", ReplaceWith("onError(utteranceId, -1)"))
                                        @Suppress("OVERRIDE_DEPRECATION")
                                        override fun onError(utteranceId: String?) {
                                            isListeningConvo = false
                                        }
                                    })
                                    val params = Bundle().apply {
                                        putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "convo_${item.key}")
                                    }
                                    speakText(textToSpeak, TextToSpeech.QUEUE_FLUSH, params)
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isListeningConvo) Color(0xFFB71C1C) else Color(0xFF1E3A2B),
                            contentColor = if (isListeningConvo) Color.White else Color(0xFF81C784)
                        ),
                        shape = RoundedCornerShape(20.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(
                            imageVector = if (isListeningConvo) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = if (isListeningConvo) "Stop" else "Listen",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isListeningConvo) "Stop Listening" else "Listen",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                if (replyAction != null) {
                    Button(
                        onClick = {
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
                                        try {
                                            tts?.stop()
                                        } catch (_: Exception) {}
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
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isReplying) Color(0xFF2C3550) else Color(0xFF262936),
                            contentColor = Color(0xFF64B5F6)
                        ),
                        shape = RoundedCornerShape(20.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Reply,
                            contentDescription = "Reply",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = "Reply", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                if (!simpleNotificationCenter) {
                    item.actions.filter { !it.isReply }.forEach { action ->
                        Button(
                            onClick = { action.onPerform(null) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF262936),
                                contentColor = Color(0xFFE2E2E8)
                            ),
                            shape = RoundedCornerShape(20.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text(text = action.title, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }

                    TextButton(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(text = "Dismiss", color = Color(0xFF8E93A3), fontSize = 12.sp)
                    }
                }
            }

            if (isReplying) {
                Spacer(modifier = Modifier.height(10.dp))
                if (replaceTextWithVoice) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF141722))
                            .padding(12.dp)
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
                                    tint = if (voiceState == VoiceState.LISTENING) Color(0xFFEF5350) else Color(0xFF64B5F6),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = when (voiceState) {
                                        VoiceState.LISTENING -> "Listening..."
                                        VoiceState.CONFIRMING -> "Confirm Reply"
                                        else -> "Voice Reply"
                                    },
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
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
                                    Text("Try Again", color = Color(0xFF90A4AE), fontSize = 11.sp)
                                }
                            }
                        }

                        if (replyText.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "\"$replyText\"",
                                color = Color(0xFFE2E2E8),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3D82F6)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Send", fontSize = 12.sp)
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
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2C2F3E), contentColor = Color(0xFFB0B5C6)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Cancel", fontSize = 12.sp)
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
                            placeholder = { Text("Type reply...", color = Color(0xFF72788A), fontSize = 12.sp) },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = Color(0xFF14161F),
                                unfocusedContainerColor = Color(0xFF14161F),
                                focusedBorderColor = Color(0xFF3D82F6),
                                unfocusedBorderColor = Color(0xFF2A2D3C),
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White
                            ),
                            shape = RoundedCornerShape(20.dp),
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
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF3D82F6))
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send Reply",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
