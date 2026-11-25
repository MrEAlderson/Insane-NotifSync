package de.marcely.notifsyncer.overlay.ui

import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.carapps.MediaCommandType
import de.marcely.notifsyncer.carapps.MediaError
import de.marcely.notifsyncer.carapps.MediaUiState
import kotlinx.coroutines.delay

/** How long a failed command's reason stays on screen. */
private const val ERROR_SHOWN_MS = 8_000L
/** "Starting …" gives up after this long without news from the app. */
private const val PENDING_SHOWN_MS = 12_000L

/**
 * Experimental car media: Android Auto's Now Playing for one app. Art, title, progress, transport
 * buttons, and search by text or voice. Without a session it offers to resume the app.
 */
@Composable
fun AndroidAutoMediaPanel(
    packageName: String,
    appName: String,
    state: MediaUiState?,
    error: MediaError?,
    overlayTts: OverlayTts,
    speechLanguages: List<String>,
    onCommand: (MediaCommandType, String?) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    /** Typed searches go here (to show results) instead of playing the best match right away. */
    onTypedSearch: ((String) -> Unit)? = null
) {
    val colors = AutoColors
    val context = LocalContext.current

    // ---- Live position ----
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(state?.state, state?.receivedAt) {
        now = SystemClock.elapsedRealtime()
        while (state?.state == PlaybackState.STATE_PLAYING) {
            delay(500)
            now = SystemClock.elapsedRealtime()
        }
    }

    // ---- Feedback: "Starting …" until the app reacts, then its error if it failed ----
    var pending by remember(packageName) { mutableStateOf<String?>(null) }
    LaunchedEffect(state?.title, state?.state) { pending = null }
    LaunchedEffect(pending) {
        if (pending != null) {
            delay(PENDING_SHOWN_MS)
            pending = null
        }
    }
    var shownError by remember(packageName) { mutableStateOf<MediaError?>(null) }
    LaunchedEffect(error) {
        if (error == null || error.packageName != packageName) return@LaunchedEffect
        pending = null
        shownError = error
        delay(ERROR_SHOWN_MS)
        shownError = null
    }

    fun command(type: MediaCommandType, query: String? = null) {
        shownError = null
        if (type == MediaCommandType.SEARCH) pending = "Looking for “$query” in $appName…"
        else if (type == MediaCommandType.PLAY && state == null) pending = "Starting $appName…"
        onCommand(type, query)
    }

    // ---- Search: typed ----
    var isTyping by remember(packageName) { mutableStateOf(false) }
    var query by remember(packageName) { mutableStateOf("") }
    val searchFocus = remember { FocusRequester() }
    fun closeTyping() {
        isTyping = false
        query = ""
        onInputFocusChanged(false)
    }
    fun submitTyped() {
        val text = query.trim()
        if (text.isEmpty()) return
        closeTyping()
        val showResults = onTypedSearch
        if (showResults != null) showResults(text) else command(MediaCommandType.SEARCH, text)
    }
    LaunchedEffect(isTyping) {
        if (isTyping) {
            // Give the window a frame to become focusable before asking for the keyboard.
            delay(120)
            try { searchFocus.requestFocus() } catch (_: Exception) {}
        }
    }
    // The panel window is focusable only while typing: hand focus back if this page goes away.
    val currentIsTyping by rememberUpdatedState(isTyping)
    val currentOnInputFocusChanged by rememberUpdatedState(onInputFocusChanged)
    DisposableEffect(Unit) {
        onDispose { if (currentIsTyping) currentOnInputFocusChanged(false) }
    }

    // ---- Search: spoken ----
    val voice = remember(packageName, overlayTts) { VoiceReplyController(context, overlayTts, "media:$packageName") }
    voice.searchMode = true
    voice.recipient = appName
    voice.languages = speechLanguages
    voice.onSend = { spoken -> command(MediaCommandType.SEARCH, spoken) }
    DisposableEffect(voice) {
        onDispose { voice.dispose() }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(colors.Card)
            .padding(16.dp)
    ) {
        // ---- Art and titles ----
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.ButtonBg),
                contentAlignment = Alignment.Center
            ) {
                val art = remember(state?.art) { state?.art?.asImageBitmap() }
                if (art != null) {
                    Image(bitmap = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(88.dp))
                } else {
                    Icon(Icons.Default.MusicNote, contentDescription = null, tint = colors.TextSecondary, modifier = Modifier.size(40.dp))
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state?.title?.takeIf { it.isNotBlank() } ?: if (state == null) "Not playing" else appName,
                    color = colors.TextPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val secondLine = when {
                    state == null -> "Play resumes $appName"
                    else -> listOfNotNull(state.subtitle, state.album).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                }
                if (secondLine.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = secondLine,
                        color = colors.TextSecondary,
                        fontSize = 15.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // ---- Progress ----
        val position = state?.positionAt(now) ?: -1
        val duration = state?.durationMs ?: 0
        if (position >= 0 && duration > 0) {
            Spacer(modifier = Modifier.height(14.dp))
            val fraction = (position.toFloat() / duration).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.ButtonBg)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .fillMaxHeight()
                        .background(colors.Accent)
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatMediaTime(position), color = colors.TextSecondary, fontSize = 13.sp)
                Text(formatMediaTime(duration), color = colors.TextSecondary, fontSize = 13.sp)
            }
        }

        // ---- Transport ----
        Spacer(modifier = Modifier.height(12.dp))
        val isPlaying = state?.isPlaying == true
        // Apps that report no actions at all still usually handle the basic ones.
        fun allows(action: Long) = state != null && (state.actions == 0L || state.supports(action))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TransportButton(
                icon = Icons.Default.SkipPrevious,
                description = "Previous",
                enabled = allows(PlaybackState.ACTION_SKIP_TO_PREVIOUS),
                onClick = { command(MediaCommandType.PREVIOUS) }
            )
            TransportButton(
                icon = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                description = if (isPlaying) "Pause" else "Play",
                enabled = true,
                primary = true,
                size = 72.dp,
                onClick = { command(if (isPlaying) MediaCommandType.PAUSE else MediaCommandType.PLAY) }
            )
            TransportButton(
                icon = Icons.Default.SkipNext,
                description = "Next",
                enabled = allows(PlaybackState.ACTION_SKIP_TO_NEXT),
                onClick = { command(MediaCommandType.NEXT) }
            )
        }

        // ---- Search ----
        Spacer(modifier = Modifier.height(14.dp))
        when {
            voice.isActive -> Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(colors.ButtonBg)
                    .padding(start = 6.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ListeningMic(
                    active = voice.micActive,
                    level = voice.level,
                    icon = Icons.Default.Mic,
                    color = if (voice.micActive) colors.Accent else colors.ButtonBgActive,
                    onColor = if (voice.micActive) colors.OnAccent else colors.TextPrimary,
                    size = 44.dp,
                    modifier = Modifier.clickable { voice.finishDictation() }
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = when {
                        voice.transcript.isNotBlank() -> "“${voice.transcript}”"
                        voice.isTranscribing -> "Transcribing…"
                        voice.micActive -> "What should $appName play?"
                        else -> "Getting ready…"
                    },
                    color = colors.TextPrimary,
                    fontSize = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { voice.cancel(spoken = false) }, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Cancel", tint = colors.TextPrimary)
                }
            }
            isTyping -> Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search $appName…", color = colors.TextSecondary, fontSize = 15.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submitTyped() }),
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
                        .focusRequester(searchFocus)
                        // Back first closes the keyboard (the IME takes it); the next one closes the field.
                        .onPreviewKeyEvent { event ->
                            if (event.key != Key.Back) return@onPreviewKeyEvent false
                            if (event.type == KeyEventType.KeyUp) closeTyping()
                            true
                        }
                )
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(
                    onClick = { submitTyped() },
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(colors.Accent)
                ) {
                    Icon(Icons.Default.Search, contentDescription = "Search", tint = colors.OnAccent, modifier = Modifier.size(24.dp))
                }
            }
            else -> Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(colors.ButtonBg)
                        .clickable {
                            isTyping = true
                            onInputFocusChanged(true)
                        }
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Search, contentDescription = null, tint = colors.TextSecondary, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Search $appName",
                        color = colors.TextSecondary,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(
                    onClick = { voice.startDictation() },
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(colors.ButtonBgActive)
                ) {
                    Icon(Icons.Default.Mic, contentDescription = "Search by voice", tint = colors.TextPrimary, modifier = Modifier.size(24.dp))
                }
            }
        }

        // ---- Status ----
        val status = shownError?.reason ?: pending
        if (status != null) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = status,
                color = if (shownError != null) colors.Danger else colors.TextSecondary,
                fontSize = 14.sp
            )
        }
    }
}

@Composable
private fun TransportButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    primary: Boolean = false,
    size: Dp = 56.dp
) {
    val colors = AutoColors
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (primary) colors.Accent else colors.ButtonBg)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = when {
                primary -> colors.OnAccent
                enabled -> colors.TextPrimary
                else -> colors.TextSecondary.copy(alpha = 0.4f)
            },
            modifier = Modifier.size(if (primary) 38.dp else 30.dp)
        )
    }
}

/** 3:07, or 1:02:45 past an hour. */
fun formatMediaTime(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0) / 1000)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) String.format(java.util.Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(java.util.Locale.ROOT, "%d:%02d", minutes, seconds)
}
