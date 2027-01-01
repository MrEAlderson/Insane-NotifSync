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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.overlay.NavigationLink
import de.marcely.notifsyncer.share.maps.LinkPreview
import de.marcely.notifsyncer.share.maps.LinkPreviewLoader

/**
 * Which of several sent places to drive to: covers the notification center with a few large rows,
 * each saying where it leads, so one glance and one tap are enough.
 *
 * Part of the panel rather than a dialog window, which an overlay can't open.
 */
@Composable
internal fun AndroidAutoNavigationPicker(
    links: List<NavigationLink>,
    onPick: (NavigationLink) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = AutoColors
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.PanelBg)
            // Nothing is to be tapped through to the cards underneath.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .padding(horizontal = 10.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.places_where_to), color = colors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(pluralStringResource(R.plurals.places_count, links.size, links.size), color = colors.TextSecondary, fontSize = 14.sp, maxLines = 1)
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(56.dp).clip(CircleShape).background(colors.ButtonBg)
            ) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.close), tint = colors.TextPrimary, modifier = Modifier.size(28.dp))
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(links, key = { it.url }) { link -> DestinationRow(link, onClick = { onPick(link) }) }
        }
    }
}

@Composable
private fun DestinationRow(link: NavigationLink, onClick: () -> Unit) {
    val colors = AutoColors
    val context = LocalContext.current.applicationContext
    // Null while it is being looked up; the row can be tapped all along.
    val preview by produceState(LinkPreviewLoader.cached(link.url), link.url) {
        value = LinkPreviewLoader.load(context, link.url)
    }
    val shown: LinkPreview? = preview
    val now = remember { System.currentTimeMillis() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 96.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(colors.Card)
            .clickable(onClickLabel = stringResource(R.string.card_navigate), onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape).background(colors.AccentContainer),
            contentAlignment = Alignment.Center
        ) {
            if (shown == null) {
                CircularProgressIndicator(color = colors.Accent, strokeWidth = 3.dp, modifier = Modifier.size(24.dp))
            } else {
                Icon(
                    if (shown.isRoute) Icons.Default.Directions else Icons.Default.Place,
                    contentDescription = null, tint = colors.Accent, modifier = Modifier.size(28.dp)
                )
            }
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = shown?.title ?: stringResource(R.string.places_looking_up),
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
                    text = stringResource(R.string.places_via, shown.stops.joinToString(" · ")),
                    color = colors.TextSecondary, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "${link.sender} · ${formatRelativeTime(link.timestamp, now)}",
                color = colors.TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Box(
            modifier = Modifier.size(52.dp).clip(CircleShape).background(colors.Accent),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Navigation, contentDescription = null, tint = colors.OnAccent, modifier = Modifier.size(28.dp))
        }
    }
}
