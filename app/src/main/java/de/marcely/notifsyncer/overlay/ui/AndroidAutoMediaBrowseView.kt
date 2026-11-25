package de.marcely.notifsyncer.overlay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.carapps.MediaBrowseItemUi
import de.marcely.notifsyncer.carapps.MediaBrowsePage
import de.marcely.notifsyncer.carapps.MediaCommandType
import de.marcely.notifsyncer.carapps.MediaError
import de.marcely.notifsyncer.carapps.MediaUiState
import de.marcely.notifsyncer.carapps.mediaBrowseKey
import de.marcely.notifsyncer.carapps.mediaBrowseTabs

/** A level of the library the user went into: an item's children, or search results. */
private data class BrowseNode(
    val parentId: String?,
    val title: String,
    val query: String? = null,
    /** The app's wish for this level's layout; null leaves it to the page. */
    val grid: Boolean? = null
)

private enum class MediaPageMode { NOW_PLAYING, BROWSE }

/**
 * Experimental car media: a media app's page. "Now playing" (controls, search) and, where the
 * app can be browsed, "Browse" (its library, like Android Auto: tabs, lists or grids, search
 * results). Playing something from the library goes back to Now playing.
 */
@Composable
fun AndroidAutoMediaPage(
    packageName: String,
    appName: String,
    state: MediaUiState?,
    error: MediaError?,
    overlayTts: OverlayTts,
    speechLanguages: List<String>,
    canBrowse: Boolean,
    browsePages: Map<String, MediaBrowsePage>,
    onBrowse: (parentId: String?, query: String?, force: Boolean) -> Unit,
    onCommand: (MediaCommandType, query: String?, mediaId: String?) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    /** Shown under Now playing (the app's conversations). */
    belowNowPlaying: @Composable () -> Unit = {}
) {
    var mode by remember(packageName) {
        mutableStateOf(if (canBrowse && state?.isPlaying != true) MediaPageMode.BROWSE else MediaPageMode.NOW_PLAYING)
    }
    val shownMode = if (canBrowse) mode else MediaPageMode.NOW_PLAYING
    var stack by remember(packageName) { mutableStateOf(emptyList<BrowseNode>()) }
    var selectedTab by remember(packageName) { mutableIntStateOf(0) }

    // The root tells whether the app can search and whether it has tabs, so load it right away.
    LaunchedEffect(packageName, canBrowse) {
        if (canBrowse) onBrowse(null, null, false)
    }
    val rootPage = browsePages[mediaBrowseKey(packageName, null, null)]
    val showSearchResults: ((String) -> Unit)? = if (canBrowse && rootPage?.searchSupported == true) {
        { query ->
            stack = listOf(BrowseNode(parentId = null, title = "“$query”", query = query))
            mode = MediaPageMode.BROWSE
        }
    } else null

    Column(modifier = modifier) {
        if (canBrowse) {
            Row(
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ModeChip("Now playing", selected = shownMode == MediaPageMode.NOW_PLAYING) { mode = MediaPageMode.NOW_PLAYING }
                ModeChip("Browse", selected = shownMode == MediaPageMode.BROWSE) { mode = MediaPageMode.BROWSE }
            }
        }

        when (shownMode) {
            MediaPageMode.NOW_PLAYING -> {
                AndroidAutoMediaPanel(
                    packageName = packageName,
                    appName = appName,
                    state = state,
                    error = error,
                    overlayTts = overlayTts,
                    speechLanguages = speechLanguages,
                    onCommand = { type, query -> onCommand(type, query, null) },
                    onInputFocusChanged = onInputFocusChanged,
                    onTypedSearch = showSearchResults
                )
                belowNowPlaying()
            }
            MediaPageMode.BROWSE -> {
                MediaBrowseView(
                    packageName = packageName,
                    appName = appName,
                    pages = browsePages,
                    stack = stack,
                    onStackChange = { stack = it },
                    selectedTab = selectedTab,
                    onTabSelected = { selectedTab = it },
                    onBrowse = onBrowse,
                    onPlay = { mediaId ->
                        onCommand(MediaCommandType.PLAY_ITEM, null, mediaId)
                        mode = MediaPageMode.NOW_PLAYING
                    },
                    modifier = Modifier.weight(1f)
                )
                if (state != null) {
                    MiniPlayer(
                        state = state,
                        onOpen = { mode = MediaPageMode.NOW_PLAYING },
                        onPlayPause = { onCommand(if (state.isPlaying) MediaCommandType.PAUSE else MediaCommandType.PLAY, null, null) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = AutoColors
    Box(
        modifier = Modifier
            .height(40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) colors.Accent else colors.ButtonBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) colors.OnAccent else colors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun MediaBrowseView(
    packageName: String,
    appName: String,
    pages: Map<String, MediaBrowsePage>,
    stack: List<BrowseNode>,
    onStackChange: (List<BrowseNode>) -> Unit,
    selectedTab: Int,
    onTabSelected: (Int) -> Unit,
    onBrowse: (parentId: String?, query: String?, force: Boolean) -> Unit,
    onPlay: (mediaId: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = AutoColors
    val rootPage = pages[mediaBrowseKey(packageName, null, null)]
    val tabs = rootPage?.takeIf { it.status != MediaBrowsePage.Status.ERROR }?.let { mediaBrowseTabs(it.items) }
    val tabIndex = if (tabs != null) selectedTab.coerceIn(0, tabs.lastIndex) else 0

    val node = stack.lastOrNull()
        ?: tabs?.get(tabIndex)?.let { BrowseNode(it.mediaId, it.title.orEmpty(), grid = it.childrenGrid) }
        ?: BrowseNode(parentId = null, title = appName)

    LaunchedEffect(packageName, node.parentId, node.query) {
        onBrowse(node.parentId, node.query, false)
    }
    val page = pages[mediaBrowseKey(packageName, node.parentId, node.query)]

    fun open(item: MediaBrowseItemUi) {
        when {
            item.browsable -> onStackChange(stack + BrowseNode(item.mediaId, item.title.orEmpty(), grid = item.childrenGrid))
            item.playable -> onPlay(item.mediaId)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        when {
            stack.isNotEmpty() -> Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable { onStackChange(stack.dropLast(1)) }
                    .padding(vertical = 6.dp, horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = colors.TextPrimary, modifier = Modifier.size(24.dp))
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = node.title.ifBlank { appName },
                    color = colors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            tabs != null && tabs.size > 1 -> Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                tabs.forEachIndexed { index, tab ->
                    val selected = index == tabIndex
                    Text(
                        text = tab.title.orEmpty(),
                        color = if (selected) colors.TextPrimary else colors.TextSecondary,
                        fontSize = 16.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (selected) colors.ButtonBgActive else colors.ButtonBg)
                            .clickable { onTabSelected(index) }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }
        }

        if (page?.recentOnly == true) {
            Text(
                text = "$appName only shares its recent items with other apps",
                color = colors.TextSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))

        when {
            page == null || (page.status == MediaBrowsePage.Status.LOADING && page.items.isEmpty()) -> CenterBox {
                CircularProgressIndicator(color = colors.Accent, strokeWidth = 3.dp, modifier = Modifier.size(36.dp))
            }
            page.status == MediaBrowsePage.Status.ERROR && page.items.isEmpty() -> CenterBox {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = page.error ?: "Couldn't load this",
                        color = colors.TextSecondary,
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(colors.ButtonBg)
                            .clickable { onBrowse(node.parentId, node.query, true) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = colors.TextPrimary, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Try again", color = colors.TextPrimary, fontSize = 15.sp)
                    }
                }
            }
            page.items.isEmpty() -> CenterBox {
                Text(
                    text = if (node.query != null) "Nothing found for “${node.query}”" else "Nothing here",
                    color = colors.TextSecondary,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center
                )
            }
            node.grid ?: page.grid -> LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 124.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(page.items) { item ->
                    BrowseGridTile(item = item, onClick = { open(item) })
                }
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(page.items) { item ->
                    BrowseRow(item = item, onClick = { open(item) }, onPlay = { onPlay(item.mediaId) })
                }
            }
        }
    }
}

@Composable
private fun CenterBox(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) { content() }
}

@Composable
private fun BrowseIcon(item: MediaBrowseItemUi, modifier: Modifier) {
    val colors = AutoColors
    val icon = remember(item.icon) { item.icon?.asImageBitmap() }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(colors.ButtonBg),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) {
            Image(bitmap = icon, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(
                imageVector = if (item.browsable) Icons.Default.Folder else Icons.Default.MusicNote,
                contentDescription = null,
                tint = colors.TextSecondary,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Composable
private fun BrowseRow(item: MediaBrowseItemUi, onClick: () -> Unit, onPlay: () -> Unit) {
    val colors = AutoColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BrowseIcon(item, Modifier.size(56.dp))
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title ?: "",
                color = colors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!item.subtitle.isNullOrBlank()) {
                Text(
                    text = item.subtitle,
                    color = colors.TextSecondary,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        when {
            // A playable folder (album, playlist): open it by tapping the row, play it from here.
            item.browsable && item.playable -> IconButton(
                onClick = onPlay,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(colors.ButtonBg)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = colors.TextPrimary)
            }
            item.browsable -> Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.TextSecondary,
                modifier = Modifier.size(28.dp)
            )
            item.playable -> Icon(
                Icons.Default.PlayArrow,
                contentDescription = null,
                tint = colors.TextSecondary,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Composable
private fun BrowseGridTile(item: MediaBrowseItemUi, onClick: () -> Unit) {
    val colors = AutoColors
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(4.dp)
    ) {
        BrowseIcon(item, Modifier.fillMaxWidth().aspectRatio(1f))
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = item.title ?: "",
            color = colors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (!item.subtitle.isNullOrBlank()) {
            Text(
                text = item.subtitle,
                color = colors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Android Auto's bar at the bottom of the library: what's playing, play/pause, tap for more. */
@Composable
private fun MiniPlayer(state: MediaUiState, onOpen: () -> Unit, onPlayPause: () -> Unit) {
    val colors = AutoColors
    val art = remember(state.art) { state.art?.asImageBitmap() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 10.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(colors.Card)
            .clickable(onClick = onOpen)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.ButtonBg),
            contentAlignment = Alignment.Center
        ) {
            if (art != null) {
                Image(bitmap = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Default.MusicNote, contentDescription = null, tint = colors.TextSecondary)
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = state.title ?: state.appName,
                color = colors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!state.subtitle.isNullOrBlank()) {
                Text(
                    text = state.subtitle,
                    color = colors.TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(
            onClick = onPlayPause,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(colors.Accent)
        ) {
            Icon(
                imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (state.isPlaying) "Pause" else "Play",
                tint = colors.OnAccent
            )
        }
    }
}
