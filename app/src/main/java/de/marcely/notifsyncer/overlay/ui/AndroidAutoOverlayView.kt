package de.marcely.notifsyncer.overlay.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import de.marcely.notifsyncer.overlay.OverlayConversationMessage
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Reply
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.alpha
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.hypot
import kotlin.math.abs
import de.marcely.notifsyncer.overlay.OverlayNotificationAction
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import de.marcely.notifsyncer.overlay.OverlayPanelPosition
import de.marcely.notifsyncer.overlay.OverlayPanelSize
import de.marcely.notifsyncer.SyncEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class SoundType { BLINK, INVERTED_BLINK }
private enum class VoiceState { IDLE, LISTENING, CONFIRMING }

private fun playSound(type: SoundType) {
    try {
        val sampleRate = 16000
        val numSamples = sampleRate / 5 // 200ms
        val generatedSnd = ByteArray(2 * numSamples)
        
        val freq1 = if (type == SoundType.BLINK) 880.0 else 1100.0
        val freq2 = if (type == SoundType.BLINK) 1760.0 else 550.0
        
        for (i in 0 until numSamples) {
            val t = i.toDouble() / sampleRate
            val freq = if (i < numSamples / 2) freq1 else freq2
            val envelope = kotlin.math.sin(Math.PI * i / numSamples)
            val valDouble = Math.sin(2 * Math.PI * freq * t) * envelope * 0.3
            val sample = (valDouble * 32767).toInt().toShort()
            generatedSnd[2 * i] = (sample.toInt() and 0x00ff).toByte()
            generatedSnd[2 * i + 1] = ((sample.toInt() and 0xff00) ushr 8).toByte()
        }
        
        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(generatedSnd.size)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()

        audioTrack.write(generatedSnd, 0, generatedSnd.size)
        audioTrack.play()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            try {
                audioTrack.stop()
                audioTrack.release()
            } catch (_: Exception) {}
        }, 350)
    } catch (_: Exception) {}
}

private fun replaceSpokenEmojis(text: String): String {
    var res = text
    val map = mapOf(
        "happy face" to "😊",
        "happy emoji" to "😊",
        "smiling face" to "😊",
        "smile" to "😊",
        "laughing" to "😂",
        "laugh" to "😂",
        "lol" to "😂",
        "rofl" to "😂",
        "heart" to "❤️",
        "love" to "❤️",
        "red heart" to "❤️",
        "thumbs up" to "👍",
        "thumbsup" to "👍",
        "good" to "👍",
        "thumbs down" to "👎",
        "sad face" to "😢",
        "sad emoji" to "😢",
        "sad" to "😢",
        "crying" to "😭",
        "fire" to "🔥",
        "lit" to "🔥",
        "wink" to "😉",
        "winking face" to "😉",
        "surprised" to "😮",
        "wow" to "😮",
        "thinking" to "🤔",
        "thinking face" to "🤔",
        "party" to "🎉",
        "celebration" to "🎉",
        "clap" to "👏",
        "applause" to "👏",
        "ok" to "👌",
        "okay" to "👌",
        "pray" to "🙏",
        "folded hands" to "🙏",
        "star" to "⭐",
        "cool" to "😎",
        "sunglasses" to "😎"
    )
    for ((phrase, emoji) in map) {
        val regex = Regex("\\b${Regex.escape(phrase)}\\b", RegexOption.IGNORE_CASE)
        res = res.replace(regex, emoji)
    }
    return res
}

private fun isPhoneNumber(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.length < 5) return false
    return Regex("^\\+?[0-9\\s\\-()]{5,25}$").matches(trimmed)
}

object OverlayVoiceTranslations {
    private fun getLang(tts: TextToSpeech?, speechLanguages: Set<String>): String {
        val primaryLang = speechLanguages.firstOrNull()?.takeIf { it.isNotBlank() }
        val ttsLocale = tts?.voice?.locale ?: tts?.language
        val langTag = primaryLang ?: ttsLocale?.toLanguageTag() ?: Locale.getDefault().toLanguageTag()
        return Locale.forLanguageTag(langTag).language.lowercase(Locale.ROOT)
    }

    fun getSays(sender: String, tts: TextToSpeech?, speechLanguages: Set<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "$sender schrieb"
            "fr" -> "$sender a dit"
            "es" -> "$sender dice"
            else -> "$sender says"
        }
    }

    fun getConfirmPrompt(displayName: String, text: String, tts: TextToSpeech?, speechLanguages: Set<String>): String {
        val isPhone = isPhoneNumber(displayName)
        return when (getLang(tts, speechLanguages)) {
            "de" -> if (isPhone) "An die Person senden: $text?" else "An $displayName senden: $text?"
            "fr" -> if (isPhone) "Envoyer à la personne : $text ?" else "Envoyer à $displayName : $text ?"
            "es" -> if (isPhone) "¿Enviar a la persona: $text?" else "¿Enviar a $displayName: $text?"
            else -> if (isPhone) "Send to the person: $text?" else "Send to $displayName: $text?"
        }
    }

    fun getOkSentText(tts: TextToSpeech?, speechLanguages: Set<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Gesendet"
            "fr" -> "Envoyé"
            "es" -> "Enviado"
            else -> "Sent"
        }
    }

    fun getTryAgainText(tts: TextToSpeech?, speechLanguages: Set<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Nochmal"
            "fr" -> "Encore"
            "es" -> "Otra vez"
            else -> "Again"
        }
    }

    fun getNothingSentText(tts: TextToSpeech?, speechLanguages: Set<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Abgebrochen"
            "fr" -> "Annulé"
            "es" -> "Cancelado"
            else -> "Canceled"
        }
    }
}

@Composable
fun AndroidAutoOverlayView(
    isVisible: Boolean,
    panelSize: OverlayPanelSize,
    panelPosition: OverlayPanelPosition = OverlayPanelPosition.BOTTOM_RIGHT,
    notifications: List<OverlayNotificationItem>,
    isConnected: Boolean = true,
    includeLocalDevice: Boolean = false,
    swipeToCloseEnabled: Boolean = true,
    simpleNotificationCenter: Boolean = false,
    replaceTextWithVoice: Boolean = false,
    speechLanguages: Set<String> = emptySet(),
    isNotificationAccessGranted: Boolean = true,
    onCloseClick: () -> Unit,
    onClearAllClick: () -> Unit,
    onDismissItem: (OverlayNotificationItem) -> Unit,
    onOpenNotificationSettings: () -> Unit = {},
    onInputFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val (widthDp, heightDp) = when (panelSize) {
        OverlayPanelSize.SMALL -> Pair(320.dp, 420.dp)
        OverlayPanelSize.MEDIUM -> Pair(380.dp, 520.dp)
        OverlayPanelSize.LARGE -> Pair(440.dp, 620.dp)
        OverlayPanelSize.EXTRA_LARGE -> Pair(500.dp, 700.dp)
    }

    val transformOrigin = when (panelPosition) {
        OverlayPanelPosition.BOTTOM_RIGHT -> TransformOrigin(1f, 1f)
        OverlayPanelPosition.BOTTOM_LEFT -> TransformOrigin(0f, 1f)
        OverlayPanelPosition.TOP_RIGHT -> TransformOrigin(1f, 0f)
        OverlayPanelPosition.TOP_LEFT -> TransformOrigin(0f, 0f)
    }

    val animOffsetX = remember { Animatable(0f) }
    val animOffsetY = remember { Animatable(0f) }
    var dragAccumX by remember { mutableStateOf(0f) }
    var dragAccumY by remember { mutableStateOf(0f) }
    val coroutineScope = rememberCoroutineScope()
    var isDismissing by remember { mutableStateOf(false) }

    LaunchedEffect(isVisible) {
        if (isVisible) {
            animOffsetX.snapTo(0f)
            animOffsetY.snapTo(0f)
            dragAccumX = 0f
            dragAccumY = 0f
            isDismissing = false
        }
    }

    val density = LocalDensity.current
    val swipeThreshold = remember(density) { with(density) { 70.dp.toPx() } }

    val curX = animOffsetX.value
    val curY = animOffsetY.value
    val dragDist = hypot(curX, curY)
    val dragAlpha = (1f - (dragDist / 1200f)).coerceIn(0.1f, 1.0f)

    AnimatedVisibility(
        visible = isVisible,
        enter = scaleIn(initialScale = 0.2f, transformOrigin = transformOrigin, animationSpec = spring(dampingRatio = 0.85f, stiffness = 950f)) + fadeIn(animationSpec = tween(50)),
        exit = scaleOut(targetScale = 0.2f, transformOrigin = transformOrigin, animationSpec = spring(dampingRatio = 0.9f, stiffness = 1000f)) + fadeOut(animationSpec = tween(50)),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(curX.roundToInt(), curY.roundToInt()) }
                .alpha(dragAlpha)
                .size(width = widthDp, height = heightDp)
                .shadow(elevation = 16.dp, shape = RoundedCornerShape(20.dp))
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF121318))
                .border(width = 1.5.dp, color = Color(0xFF2B2E3D), shape = RoundedCornerShape(20.dp))
                .let {
                    if (swipeToCloseEnabled && !isDismissing) {
                        it.pointerInput(panelPosition) {
                            detectDragGestures(
                                onDragEnd = {
                                    val dist = hypot(dragAccumX, dragAccumY)
                                    val shouldClose = dist > swipeThreshold || abs(dragAccumX) > swipeThreshold || abs(dragAccumY) > swipeThreshold

                                    if (shouldClose) {
                                        isDismissing = true
                                        coroutineScope.launch {
                                            val dirX = if (dist > 0f) dragAccumX / dist else 1f
                                            val dirY = if (dist > 0f) dragAccumY / dist else 0f
                                            val targetX = dirX * 1200f
                                            val targetY = dirY * 1200f

                                            launch {
                                                animOffsetX.animateTo(
                                                    targetValue = targetX,
                                                    animationSpec = tween(durationMillis = 130, easing = FastOutLinearInEasing)
                                                )
                                            }
                                            launch {
                                                animOffsetY.animateTo(
                                                    targetValue = targetY,
                                                    animationSpec = tween(durationMillis = 130, easing = FastOutLinearInEasing)
                                                )
                                            }
                                            delay(130)
                                            onCloseClick()
                                        }
                                    }
                                    dragAccumX = 0f
                                    dragAccumY = 0f
                                },
                                onDragCancel = {
                                    dragAccumX = 0f
                                    dragAccumY = 0f
                                },
                                onDrag = { _, dragAmount ->
                                    if (!isDismissing) {
                                        dragAccumX += dragAmount.x
                                        dragAccumY += dragAmount.y
                                    }
                                }
                            )
                        }
                    } else it
                }
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header Bar
                AndroidAutoHeader(
                    notificationCount = notifications.size,
                    simpleNotificationCenter = simpleNotificationCenter,
                    onClearAllClick = onClearAllClick,
                    onCloseClick = onCloseClick
                )

                // Notification Cards List
                if (notifications.isEmpty()) {
                    AndroidAutoEmptyState(
                        isConnected = isConnected,
                        includeLocalDevice = includeLocalDevice,
                        isNotificationAccessGranted = isNotificationAccessGranted,
                        onOpenNotificationSettings = onOpenNotificationSettings
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(notifications, key = { it.key }) { item ->
                            AndroidAutoNotificationCard(
                                item = item,
                                simpleNotificationCenter = simpleNotificationCenter,
                                replaceTextWithVoice = replaceTextWithVoice,
                                speechLanguages = speechLanguages,
                                onDismiss = { onDismissItem(item) },
                                onInputFocusChanged = onInputFocusChanged
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AndroidAutoHeader(
    notificationCount: Int,
    simpleNotificationCenter: Boolean,
    onClearAllClick: () -> Unit,
    onCloseClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF181A22))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!simpleNotificationCenter) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF252938)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Notifications,
                        contentDescription = null,
                        tint = Color(0xFF3D82F6),
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Notifications",
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                if (notificationCount > 0) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF282C3D))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = "$notificationCount",
                            color = Color(0xFF90A4AE),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (notificationCount > 0) {
                IconButton(onClick = onClearAllClick, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Clear All",
                        tint = Color(0xFFA0A8B8),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            IconButton(onClick = onCloseClick, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close",
                    tint = Color(0xFFE2E2E8),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AndroidAutoNotificationCard(
    item: OverlayNotificationItem,
    simpleNotificationCenter: Boolean,
    replaceTextWithVoice: Boolean,
    speechLanguages: Set<String>,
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
    var lastSpeechTime by remember { mutableStateOf(0L) }

    var localMessages by remember(item.key, item.postTime, item.text, item.messages) {
        val initial = if (item.messages.isNotEmpty()) {
            item.messages.toMutableList()
        } else if (item.text.isNotBlank()) {
            mutableListOf(
                OverlayConversationMessage(
                    sender = if (item.title.isNotBlank()) item.title else item.appName,
                    text = item.text,
                    timestamp = item.postTime,
                    isFromUser = false
                )
            )
        } else {
            mutableListOf()
        }
        mutableStateOf(initial.toList())
    }

    LaunchedEffect(item.postTime, item.text, item.messages) {
        replySentFeedback = false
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

    fun getOrCreateTts(): TextToSpeech {
        var engine = tts
        if (engine == null) {
            engine = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val primaryLang = speechLanguages.firstOrNull()?.takeIf { it.isNotBlank() }
                    tts?.language = if (primaryLang != null) {
                        Locale.forLanguageTag(primaryLang)
                    } else {
                        Locale.getDefault()
                    }
                    tts?.setSpeechRate(1.2f)
                }
            }
            tts = engine
        }
        return engine
    }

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
            // Header Row: Avatar / Icon + App Name + Time + Tag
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
                        Text(
                            text = if (item.isConversation && item.title.isNotBlank()) item.title else item.appName,
                            color = Color(0xFF9095A6),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = formatTime(item.postTime),
                            color = Color(0xFF6B7082),
                            fontSize = 10.sp
                        )
                    }
                }

                // Tag Pill (Hidden if simpleNotificationCenter is true)
                if (!simpleNotificationCenter) {
                    PillTag(item)
                }
            }

            // Notification Title (Hidden if it's a conversation message)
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

            // Conversation Section (Latest Message on top, then next 3)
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
                                        text = if (msg.isFromUser) "You" else (msg.sender ?: item.title.ifBlank { item.appName }),
                                        color = if (msg.isFromUser) Color(0xFF64B5F6) else Color(0xFFFFB74D),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = formatTime(msg.timestamp),
                                        color = Color(0xFF6B7082),
                                        fontSize = 9.sp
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
                // Notification Content Body (if not a conversation)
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

            // Action Buttons (Reply action only if it's an actual conversation with a reply action)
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
                    localMessages = (localMessages + newMsg).toMutableList()
                    replySentFeedback = false
                    replyAction?.onPerform(text)
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                // Listen to Conversation Button (Hidden if latest message is from "You")
                if (showListenButton) {
                    Button(
                        onClick = {
                            if (isListeningConvo) {
                                try {
                                    tts?.stop()
                                } catch (_: Exception) {}
                                isListeningConvo = false
                                playSound(SoundType.INVERTED_BLINK)
                            } else {
                                if (unreadReceivedMessages.isNotEmpty()) {
                                    isListeningConvo = true
                                    playSound(SoundType.BLINK)
                                    val activeTts = getOrCreateTts()
                                    val textToSpeak = unreadReceivedMessages.joinToString(". ") { msg ->
                                        val sender = if (!msg.sender.isNullOrBlank() && msg.sender != "You") OverlayVoiceTranslations.getSays(msg.sender, activeTts, speechLanguages) else ""
                                        if (sender.isNotBlank()) "$sender: ${msg.text}" else msg.text
                                    }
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
                                    activeTts.speak(textToSpeak, TextToSpeech.QUEUE_FLUSH, params, "convo_${item.key}")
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
                                                    val silenceDuration = System.currentTimeMillis() - lastSpeechTime
                                                    if (silenceDuration < 3000L && speechRecognizer != null) {
                                                        try {
                                                            val primaryLang = speechLanguages.firstOrNull()?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag()
                                                            val allLangs = speechLanguages.filter { it.isNotBlank() }.joinToString(",")
                                                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, primaryLang)
                                                                if (allLangs.isNotBlank()) {
                                                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, allLangs)
                                                                }
                                                                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                                                                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                                                                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
                                                                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
                                                            }
                                                            speechRecognizer?.startListening(intent)
                                                            return
                                                        } catch (_: Exception) {}
                                                    }

                                                    playSound(SoundType.INVERTED_BLINK)
                                                    try {
                                                        recognizer.destroy()
                                                    } catch (_: Exception) {}
                                                    speechRecognizer = null
                                                    
                                                    if (replyText.isNotBlank()) {
                                                        voiceState = VoiceState.CONFIRMING
                                                        val displayName = item.title.takeIf { it.isNotBlank() && it != item.appName } ?: item.appName
                                                        val prompt = OverlayVoiceTranslations.getConfirmPrompt(displayName, replyText, tts, speechLanguages)
                                                        tts?.speak(prompt, TextToSpeech.QUEUE_FLUSH, null, null)
                                                    } else {
                                                        tts?.speak(OverlayVoiceTranslations.getNothingSentText(tts, speechLanguages), TextToSpeech.QUEUE_FLUSH, null, null)
                                                        voiceState = VoiceState.IDLE
                                                        replyText = ""
                                                        isReplying = false
                                                        onInputFocusChanged(false)
                                                    }
                                                }
                                                override fun onError(error: Int) {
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
                                                    
                                                    voiceState = VoiceState.IDLE
                                                }
                                                override fun onResults(results: Bundle?) {
                                                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                                    if (!matches.isNullOrEmpty()) {
                                                        replyText = replaceSpokenEmojis(matches[0])
                                                        lastSpeechTime = System.currentTimeMillis()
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
                                            val allLangs = (speechLanguages.filter { it.isNotBlank() } + listOf(langCode, altLangCode, baseLang)).distinct().joinToString(",")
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
                            imageVector = Icons.Default.Reply,
                            contentDescription = "Reply",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = "Reply", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                // Non-reply actions (Hidden if simpleNotificationCenter is true)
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

                    // Dismiss Button
                    TextButton(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(text = "Dismiss", color = Color(0xFF8E93A3), fontSize = 12.sp)
                    }
                }
            }

            // Inline Quick Reply / Voice Assistant Section (Suggestions always shown)
            if (isReplying && replyAction != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF14161F))
                        .padding(10.dp)
                ) {
                    // Quick Reply Response Chips (Suggestions)
                    val presets = listOf("OK", "On my way!", "Can't talk now", "Call you later")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        presets.forEach { preset ->
                            SuggestionChip(
                                onClick = {
                                    try {
                                        speechRecognizer?.destroy()
                                    } catch (_: Exception) {}
                                    speechRecognizer = null
                                    if (replaceTextWithVoice) {
                                        playSound(SoundType.INVERTED_BLINK)
                                    }
                                    onPerformReply(preset)
                                    replyText = preset
                                    isReplying = false
                                    onInputFocusChanged(false)
                                },
                                label = { Text(preset, fontSize = 11.sp, color = Color(0xFFD0D4E0)) },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = Color(0xFF222533)
                                ),
                                border = SuggestionChipDefaults.suggestionChipBorder(
                                    enabled = true,
                                    borderColor = Color(0xFF33374A)
                                ),
                                shape = RoundedCornerShape(16.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    if (replaceTextWithVoice && voiceState == VoiceState.CONFIRMING) {
                        // Voice Confirmation UI: Yes / Again (Subtle/Neutral color)
                        val displayName = item.title.takeIf { it.isNotBlank() && it != item.appName } ?: item.appName
                        val displayRecipient = if (isPhoneNumber(displayName)) "the person" else displayName
                        Text(
                            text = "Send to $displayRecipient: \"$replyText\"?",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    playSound(SoundType.INVERTED_BLINK)
                                    tts?.speak(OverlayVoiceTranslations.getOkSentText(tts, speechLanguages), TextToSpeech.QUEUE_FLUSH, null, null)
                                    onPerformReply(replyText)
                                    voiceState = VoiceState.IDLE
                                    isReplying = false
                                    onInputFocusChanged(false)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                                modifier = Modifier.weight(1f).height(36.dp)
                            ) {
                                Text("Yes", fontSize = 12.sp)
                            }
                            Button(
                                onClick = {
                                    playSound(SoundType.BLINK)
                                    tts?.speak(OverlayVoiceTranslations.getTryAgainText(tts, speechLanguages), TextToSpeech.QUEUE_FLUSH, null, null)
                                    replyText = ""
                                    voiceState = VoiceState.LISTENING
                                    lastSpeechTime = System.currentTimeMillis()
                                    if (SpeechRecognizer.isRecognitionAvailable(context)) {
                                        try {
                                            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                                            recognizer.setRecognitionListener(object : RecognitionListener {
                                                override fun onReadyForSpeech(params: Bundle?) {}
                                                override fun onBeginningOfSpeech() {}
                                                override fun onRmsChanged(rmsdB: Float) {}
                                                override fun onBufferReceived(buffer: ByteArray?) {}
                                                override fun onEndOfSpeech() {
                                                    val silenceDuration = System.currentTimeMillis() - lastSpeechTime
                                                    if (silenceDuration < 3000L && speechRecognizer != null) {
                                                        try {
                                                            val primaryLang = speechLanguages.firstOrNull()?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag()
                                                            val allLangs = speechLanguages.filter { it.isNotBlank() }.joinToString(",")
                                                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, primaryLang)
                                                                if (allLangs.isNotBlank()) {
                                                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, allLangs)
                                                                }
                                                                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                                                                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                                                                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
                                                                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
                                                            }
                                                            speechRecognizer?.startListening(intent)
                                                            return
                                                        } catch (_: Exception) {}
                                                    }

                                                    playSound(SoundType.INVERTED_BLINK)
                                                    try {
                                                        recognizer.destroy()
                                                    } catch (_: Exception) {}
                                                    speechRecognizer = null
                                                    if (replyText.isNotBlank()) {
                                                        voiceState = VoiceState.CONFIRMING
                                                        val dName = item.title.takeIf { it.isNotBlank() && it != item.appName } ?: item.appName
                                                        val prompt = OverlayVoiceTranslations.getConfirmPrompt(dName, replyText, tts, speechLanguages)
                                                        tts?.speak(prompt, TextToSpeech.QUEUE_FLUSH, null, null)
                                                    } else {
                                                        tts?.speak(OverlayVoiceTranslations.getNothingSentText(tts, speechLanguages), TextToSpeech.QUEUE_FLUSH, null, null)
                                                        voiceState = VoiceState.IDLE
                                                        replyText = ""
                                                        isReplying = false
                                                        onInputFocusChanged(false)
                                                    }
                                                }
                                                override fun onError(error: Int) {
                                                    playSound(SoundType.INVERTED_BLINK)
                                                    try {
                                                        recognizer.destroy()
                                                    } catch (_: Exception) {}
                                                    speechRecognizer = null
                                                    if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                                                        Toast.makeText(context, "Language pack not installed. Please download it in Google App -> Voice -> Languages. Falling back to device default.", Toast.LENGTH_LONG).show()
                                                    }
                                                    voiceState = VoiceState.IDLE
                                                }
                                                override fun onResults(results: Bundle?) {
                                                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                                    if (!matches.isNullOrEmpty()) {
                                                        replyText = replaceSpokenEmojis(matches[0])
                                                        lastSpeechTime = System.currentTimeMillis()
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
                                            val intentTag = if (speechLanguages.firstOrNull()?.isNotBlank() == true) speechLanguages.first() else Locale.getDefault().toLanguageTag()
                                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, intentTag)
                                                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                                                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
                                                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
                                            }
                                            recognizer.startListening(intent)
                                            speechRecognizer = recognizer
                                        } catch (_: Exception) {
                                            voiceState = VoiceState.IDLE
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E3244), contentColor = Color(0xFFB0BEC5)),
                                modifier = Modifier.weight(1f).height(36.dp)
                            ) {
                                Text("Again", fontSize = 12.sp)
                            }
                        }
                    } else if (replaceTextWithVoice && voiceState == VoiceState.LISTENING) {
                        // Listening Status UI with Obvious Cancel Button
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (replyText.isBlank()) "Listening..." else "\"$replyText\"",
                                color = Color(0xFF64B5F6),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Button(
                                onClick = {
                                    try {
                                        speechRecognizer?.destroy()
                                    } catch (_: Exception) {}
                                    speechRecognizer = null
                                    playSound(SoundType.INVERTED_BLINK)
                                    tts?.speak(OverlayVoiceTranslations.getNothingSentText(tts, speechLanguages), TextToSpeech.QUEUE_FLUSH, null, null)
                                    voiceState = VoiceState.IDLE
                                    replyText = ""
                                    isReplying = false
                                    onInputFocusChanged(false)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB71C1C)),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text("Cancel", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    } else {
                        // Text Input Field & Send Button
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = replyText,
                                onValueChange = { replyText = it },
                                placeholder = { Text("Type reply...", fontSize = 12.sp, color = Color(0xFF6B7082)) },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Color(0xFF3D82F6),
                                    unfocusedBorderColor = Color(0xFF2C2F3E),
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    focusedContainerColor = Color(0xFF1A1C28),
                                    unfocusedContainerColor = Color(0xFF1A1C28)
                                ),
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            )

                            Spacer(modifier = Modifier.width(6.dp))

                            IconButton(
                                onClick = {
                                    if (replyText.isNotBlank()) {
                                        try {
                                            speechRecognizer?.destroy()
                                        } catch (_: Exception) {}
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
                                    imageVector = Icons.Default.Send,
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
}

@Composable
private fun PillTag(item: OverlayNotificationItem) {
    val (label, bg, textClr) = when {
        item.isSocialMedia -> Triple("Social", Color(0xFF7B1FA2), Color.White)
        item.isRemote -> Triple("Remote", Color(0xFF00796B), Color.White)
        else -> Triple("Local", Color(0xFF455A64), Color.White)
    }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            color = textClr,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

private val timeFormatterThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat {
        return SimpleDateFormat("HH:mm", Locale.getDefault())
    }
}

private fun formatTime(timestamp: Long): String {
    return (timeFormatterThreadLocal.get() ?: SimpleDateFormat("HH:mm", Locale.getDefault())).format(Date(timestamp))
}

@Composable
private fun AndroidAutoEmptyState(
    isConnected: Boolean,
    includeLocalDevice: Boolean,
    isNotificationAccessGranted: Boolean,
    onOpenNotificationSettings: () -> Unit
) {
    val showPermissionWarning = includeLocalDevice && !isNotificationAccessGranted
    val showNoDevice = !isConnected && !includeLocalDevice

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1B1E2B)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        showPermissionWarning -> Icons.Default.Notifications
                        showNoDevice -> Icons.Default.CloudOff
                        else -> Icons.Default.CheckCircle
                    },
                    contentDescription = null,
                    tint = when {
                        showPermissionWarning -> Color(0xFFFF9800)
                        showNoDevice -> Color(0xFF757575)
                        else -> Color(0xFF4CAF50)
                    },
                    modifier = Modifier.size(32.dp)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = when {
                    showPermissionWarning -> "Notification Access Required"
                    showNoDevice -> "No Device Connected"
                    else -> "No new notifications"
                },
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = when {
                    showPermissionWarning -> "Please grant Notification Access permission to see local notifications."
                    showNoDevice -> "Connect a device in the Devices tab to sync notifications."
                    else -> "You're all caught up!"
                },
                color = Color(0xFF8A90A2),
                fontSize = 13.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            if (showPermissionWarning) {
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onOpenNotificationSettings,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6200EE))
                ) {
                    Text("Open Settings")
                }
            }
        }
    }
}
