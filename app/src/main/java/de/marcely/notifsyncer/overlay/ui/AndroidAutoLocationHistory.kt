package de.marcely.notifsyncer.overlay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.share.LocationHistoryEntry
import de.marcely.notifsyncer.share.maps.LinkPreview
import de.marcely.notifsyncer.share.maps.LinkPreviewLoader
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The places paired devices sent, newest first and grouped by day. Covers the notification center
 * like the destination picker does (an overlay can't open a dialog): big rows, one tap to drive there.
 */
@Composable
internal fun AndroidAutoLocationHistory(
    entries: List<LocationHistoryEntry>,
    onPick: (LocationHistoryEntry) -> Unit,
    onClear: () -> Unit,
    onClose: () -> Unit,
    onCloseClick: () -> Unit,
    reversed: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = AutoColors
    val now = remember(entries) { System.currentTimeMillis() }
    // Clearing needs a second tap, but the first one expires: a bump in the car deletes nothing.
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(confirmClear) {
        if (confirmClear) {
            delay(4000)
            confirmClear = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.PanelBg)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .padding(horizontal = 10.dp, vertical = 10.dp)
    ) {
        // Laid out like the other pages' headers (back, title, close), mirrored with them.
        CompositionLocalProvider(LocalLayoutDirection provides if (reversed) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 0.dp, end = 0.dp, top = 2.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = colors.TextPrimary, modifier = Modifier.size(26.dp))
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    "Recent places",
                    color = colors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
                )
                if (entries.isNotEmpty()) {
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(
                        modifier = Modifier.clip(CircleShape).background(colors.ButtonBg).padding(horizontal = 9.dp, vertical = 2.dp)
                    ) {
                        Text("${entries.size}", color = colors.TextSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                if (entries.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (confirmClear) colors.Accent else colors.ButtonBg)
                            .clickable {
                                if (confirmClear) {
                                    confirmClear = false
                                    onClear()
                                } else confirmClear = true
                            }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (confirmClear) "Tap to confirm" else "Clear all",
                            color = if (confirmClear) colors.OnAccent else colors.TextPrimary,
                            fontSize = 15.sp, fontWeight = FontWeight.Medium
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                }
                IconButton(onClick = onCloseClick, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = colors.TextPrimary, modifier = Modifier.size(26.dp))
                }
            }
        }

        if (entries.isEmpty()) {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier.size(104.dp).clip(CircleShape).background(colors.AccentContainer),
                    contentAlignment = Alignment.Center
                ) {
                    // The header button's pin with a clock, the pin filled.
                    Box(modifier = Modifier.size(62.dp)) {
                        Icon(
                            Icons.Default.LocationOn, contentDescription = null, tint = colors.Accent,
                            modifier = Modifier.size(56.dp).align(Alignment.TopStart)
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(colors.AccentContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Outlined.Schedule, contentDescription = null, tint = colors.Accent,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
                Text(
                    "No places yet",
                    color = colors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    "Places you send from your other device will show up here.",
                    color = colors.TextSecondary, fontSize = 17.sp, lineHeight = 24.sp, textAlign = TextAlign.Center
                )
                // Roughly where the eye is: above the middle, not at the very bottom.
                Spacer(modifier = Modifier.height(64.dp))
            }
        } else {
            val groups = remember(entries) { entries.groupBy { dayStart(it.lastSentAt) }.toList() }
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                groups.forEach { (day, list) ->
                    item(key = "day-$day") {
                        Text(
                            dayLabel(day, now),
                            color = colors.TextSecondary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 8.dp, top = 6.dp)
                        )
                    }
                    items(list, key = { it.key }) { entry -> HistoryRow(entry, now) { onPick(entry) } }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(entry: LocationHistoryEntry, now: Long, onClick: () -> Unit) {
    val colors = AutoColors
    val context = LocalContext.current.applicationContext
    val preview by produceState(LinkPreviewLoader.cached(entry.url), entry.url) {
        value = LinkPreviewLoader.load(context, entry.url)
    }
    val shown: LinkPreview? = preview

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 108.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(colors.Card)
            .clickable(onClickLabel = "Navigate", onClick = onClick)
            .padding(start = 18.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = shown?.title ?: "Looking up…",
                color = colors.TextPrimary, fontSize = 19.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            if (!shown?.detail.isNullOrBlank()) {
                Text(
                    text = shown?.detail.orEmpty(),
                    color = colors.TextBody, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            if (shown != null && shown.stops.isNotEmpty()) {
                Text(
                    text = "via " + shown.stops.joinToString(" · "),
                    color = colors.TextSecondary, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    receivedLabel(entry.lastSentAt, now),
                    color = colors.TextSecondary, fontSize = 13.sp, maxLines = 1
                )
                // Sent again and again: a small counter with a repeat symbol instead of a sentence.
                if (entry.count > 1) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.ButtonBg)
                            .padding(start = 6.dp, end = 9.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Repeat, contentDescription = null, tint = colors.TextSecondary, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("${entry.count}×", color = colors.TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        // Big, so it is easy to hit while driving; the whole row works too.
        Box(
            modifier = Modifier.size(76.dp).clip(CircleShape).background(colors.Accent),
            contentAlignment = Alignment.Center
        ) {
            if (shown == null) {
                CircularProgressIndicator(color = colors.OnAccent, strokeWidth = 3.dp, modifier = Modifier.size(30.dp))
            } else {
                Icon(
                    if (shown.isRoute) Icons.Default.Directions else Icons.Default.LocationOn,
                    contentDescription = "Navigate", tint = colors.OnAccent, modifier = Modifier.size(42.dp)
                )
            }
        }
    }
}

/**
 * When a place arrived, worded so it can't be taken for a travel time: "Just now", "5 min ago",
 * "2 h ago", and for earlier ones "at 14:32" (the day is the heading above).
 */
private fun receivedLabel(timestamp: Long, now: Long): String {
    val minutes = (now - timestamp).coerceAtLeast(0L) / 60_000L
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 6 * 60 -> "${minutes / 60} h ago"
        else -> "at " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
    }
}

private fun dayStart(timestamp: Long): Long = Calendar.getInstance().apply {
    timeInMillis = timestamp
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

private fun dayLabel(day: Long, now: Long): String {
    val today = dayStart(now)
    return when {
        day == today -> "Today"
        day == dayStart(today - 1) -> "Yesterday"
        else -> SimpleDateFormat("EEEE, d MMM", Locale.getDefault()).format(Date(day))
    }
}
