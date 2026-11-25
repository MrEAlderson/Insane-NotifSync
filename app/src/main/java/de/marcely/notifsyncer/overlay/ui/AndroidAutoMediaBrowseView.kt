package de.marcely.notifsyncer.overlay.ui

import android.media.session.PlaybackState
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
import androidx.compose.foundation.lazy.grid.GridItemSpan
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
import androidx.compose.material.icons.filled.GraphicEq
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
import androidx.compose.runtime.Stable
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
import de.marcely.notifsyncer.carapps.MediaCommandRequest
import de.marcely.notifsyncer.carapps.MediaCommandType
import de.marcely.notifsyncer.carapps.MediaError
import de.marcely.notifsyncer.carapps.MediaUiState
import de.marcely.notifsyncer.carapps.mediaBrowseKey
import de.marcely.notifsyncer.carapps.mediaBrowseTabs

/** A level of the library the user went into: an item's children, or search results. */
data class BrowseNode(
    val parentId: String?,
    val title: String,
    val query: String? = null,
    /** The app's wish for this level's layout; null leaves it to the page. */
    val grid: Boolean? = null
)

enum class MediaPageMode { NOW_PLAYING, BROWSE, QUEUE }

/**
 * Where the user is on a media app's page (mode, library level, tab). Kept by the notification
 * center per app, so it survives closing the panel, and so the header's back arrow can go up a
 * library level first.
 */
@Stable
class MediaPageState(initialMode: MediaPageMode) {
    var mode by mutableStateOf(initialMode)
    var stack by mutableStateOf(emptyList<BrowseNode>())
    var selectedTab by mutableIntStateOf(0)

    /** Back within the page (up a library level, out of the queue). False: nothing left to go back to. */
    fun goBack(): Boolean = when {
        mode == MediaPageMode.BROWSE && stack.isNotEmpty() -> { stack = stack.dropLast(1); true }
        mode == MediaPageMode.QUEUE -> { mode = MediaPageMode.NOW_PLAYING; true }
        else -> false
    }
}

/**
 * Experimental car media: a media app's page. "Now playing" (controls, search), where the app can
 * be browsed "Browse" (its library, like Android Auto: tabs, lists or grids, search results), and
 * "Up next" when it shares its queue. Playing something from the library or the queue goes back to
 * Now playing.
 */
@Composable
fun AndroidAutoMediaPage(
    packageName: String,
    appName: String,
    pageState: MediaPageState,
    state: MediaUiState?,
    error: MediaError?,
    overlayTts: OverlayTts,
    speechLanguages: List<String>,
    canBrowse: Boolean,
    browsePages: Map<String, MediaBrowsePage>,
    onBrowse: (parentId: String?, query: String?, force: Boolean) -> Unit,
    onLoadMore: (parentId: String?, query: String?) -> Unit,
    onCommand: (MediaCommandRequest) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    /** The app is on both devices: which one is shown, and how to switch. */
    deviceChoice: DeviceChoice?,
    modifier: Modifier = Modifier,
    /** The Now playing tab's scrolling list, with the card as its first entry ([header]). */
    nowPlayingContent: @Composable (header: @Composable () -> Unit) -> Unit
) {
    val hasQueue = state?.queue?.isNotEmpty() == true
    val shownMode = when {
        pageState.mode == MediaPageMode.BROWSE && !canBrowse -> MediaPageMode.NOW_PLAYING
        pageState.mode == MediaPageMode.QUEUE && !hasQueue -> MediaPageMode.NOW_PLAYING
        else -> pageState.mode
    }

    // The root tells whether the app can search and whether it has tabs, so load it right away.
    LaunchedEffect(packageName, canBrowse, deviceChoice?.shownLocally) {
        if (canBrowse) onBrowse(null, null, false)
    }
    val rootPage = browsePages[mediaBrowseKey(packageName, null, null)]
    val showSearchResults: ((String) -> Unit)? = if (canBrowse && rootPage?.searchSupported == true) {
        { query ->
            pageState.stack = listOf(BrowseNode(parentId = null, title = "“$query”", query = query))
            pageState.mode = MediaPageMode.BROWSE
        }
    } else null

    Column(modifier = modifier) {
        if (deviceChoice != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ModeChip(deviceChoice.otherDeviceName, selected = !deviceChoice.shownLocally) { deviceChoice.onPick(false) }
                ModeChip("This device", selected = deviceChoice.shownLocally) { deviceChoice.onPick(true) }
            }
        }
        if (canBrowse || hasQueue) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ModeChip("Now playing", selected = shownMode == MediaPageMode.NOW_PLAYING) { pageState.mode = MediaPageMode.NOW_PLAYING }
                if (canBrowse) {
                    ModeChip("Browse", selected = shownMode == MediaPageMode.BROWSE) { pageState.mode = MediaPageMode.BROWSE }
                }
                if (hasQueue) {
                    ModeChip(state?.queueTitle?.takeIf { it.isNotBlank() } ?: "Up next", selected = shownMode == MediaPageMode.QUEUE) {
                        pageState.mode = MediaPageMode.QUEUE
                    }
                }
            }
        }

        when (shownMode) {
            MediaPageMode.NOW_PLAYING -> nowPlayingContent {
                AndroidAutoMediaPanel(
                    packageName = packageName,
                    appName = appName,
                    state = state,
                    error = error,
                    overlayTts = overlayTts,
                    speechLanguages = speechLanguages,
                    onCommand = onCommand,
                    onInputFocusChanged = onInputFocusChanged,
                    onTypedSearch = showSearchResults,
                    // It's the first entry of a list that has its own side padding.
                    sidePadding = 0.dp
                )
            }
            MediaPageMode.BROWSE -> {
                MediaBrowseView(
                    packageName = packageName,
                    appName = appName,
                    pages = browsePages,
                    pageState = pageState,
                    overlayTts = overlayTts,
                    speechLanguages = speechLanguages,
                    onBrowse = onBrowse,
                    onLoadMore = onLoadMore,
                    onPlay = { mediaId ->
                        onCommand(MediaCommandRequest(MediaCommandType.PLAY_ITEM, mediaId = mediaId))
                        pageState.mode = MediaPageMode.NOW_PLAYING
                    },
                    onSpokenSearch = { query ->
                        onCommand(MediaCommandRequest(MediaCommandType.SEARCH, query = query))
                        pageState.mode = MediaPageMode.NOW_PLAYING
                    },
                    onTypedSearch = { query ->
                        val showResults = showSearchResults
                        if (showResults != null) {
                            showResults(query)
                        } else {
                            onCommand(MediaCommandRequest(MediaCommandType.SEARCH, query = query))
                            pageState.mode = MediaPageMode.NOW_PLAYING
                        }
                    },
                    onInputFocusChanged = onInputFocusChanged,
                    modifier = Modifier.weight(1f)
                )
                if (state != null) {
                    MiniPlayer(
                        state = state,
                        onOpen = { pageState.mode = MediaPageMode.NOW_PLAYING },
                        onPlayPause = { onCommand(MediaCommandRequest(if (state.isPlaying) MediaCommandType.PAUSE else MediaCommandType.PLAY)) }
                    )
                }
            }
            MediaPageMode.QUEUE -> {
                MediaQueueView(
                    state = state,
                    onPlay = { id ->
                        onCommand(MediaCommandRequest(MediaCommandType.SKIP_TO_QUEUE_ITEM, queueItemId = id))
                        pageState.mode = MediaPageMode.NOW_PLAYING
                    },
                    modifier = Modifier.weight(1f)
                )
                if (state != null) {
                    MiniPlayer(
                        state = state,
                        onOpen = { pageState.mode = MediaPageMode.NOW_PLAYING },
                        onPlayPause = { onCommand(MediaCommandRequest(if (state.isPlaying) MediaCommandType.PAUSE else MediaCommandType.PLAY)) }
                    )
                }
            }
        }
    }
}

/** For an app on both devices: which one the page shows and controls. */
class DeviceChoice(
    val otherDeviceName: String,
    val shownLocally: Boolean,
    val onPick: (isLocal: Boolean) -> Unit
)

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
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun MediaQueueView(state: MediaUiState?, onPlay: (Long) -> Unit, modifier: Modifier = Modifier) {
    val colors = AutoColors
    val queue = state?.queue.orEmpty()
    val canJump = state != null && (state.actions == 0L || state.supports(PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM))
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items(queue) { item ->
            val current = item.id == state?.activeQueueItemId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (current) colors.ButtonBgActive else colors.PanelBg)
                    .clickable(enabled = canJump && !current) { onPlay(item.id) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title ?: "",
                        color = colors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!item.subtitle.isNullOrBlank()) {
                        Text(item.subtitle, color = colors.TextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (current) {
                    Icon(Icons.Default.GraphicEq, contentDescription = "Playing", tint = colors.Accent, modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}

@Composable
private fun MediaBrowseView(
    packageName: String,
    appName: String,
    pages: Map<String, MediaBrowsePage>,
    pageState: MediaPageState,
    overlayTts: OverlayTts,
    speechLanguages: List<String>,
    onBrowse: (parentId: String?, query: String?, force: Boolean) -> Unit,
    onLoadMore: (parentId: String?, query: String?) -> Unit,
    onPlay: (mediaId: String) -> Unit,
    onSpokenSearch: (String) -> Unit,
    onTypedSearch: (String) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = AutoColors
    val stack = pageState.stack
    val rootPage = pages[mediaBrowseKey(packageName, null, null)]
    val tabs = rootPage?.takeIf { it.status != MediaBrowsePage.Status.ERROR }?.let { mediaBrowseTabs(it.items) }
    val tabIndex = if (tabs != null) pageState.selectedTab.coerceIn(0, tabs.lastIndex) else 0

    val node = stack.lastOrNull()
        ?: tabs?.get(tabIndex)?.let { BrowseNode(it.mediaId, it.title.orEmpty(), grid = it.childrenGrid) }
        ?: BrowseNode(parentId = null, title = appName)

    LaunchedEffect(packageName, node.parentId, node.query) {
        onBrowse(node.parentId, node.query, false)
    }
    val page = pages[mediaBrowseKey(packageName, node.parentId, node.query)]

    fun open(item: MediaBrowseItemUi) {
        when {
            item.browsable -> pageState.stack = stack + BrowseNode(item.mediaId, item.title.orEmpty(), grid = item.childrenGrid)
            item.playable -> onPlay(item.mediaId)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        MediaSearchBar(
            packageName = packageName,
            appName = appName,
            overlayTts = overlayTts,
            speechLanguages = speechLanguages,
            onTyped = onTypedSearch,
            onSpoken = onSpokenSearch,
            onInputFocusChanged = onInputFocusChanged,
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp)
        )

        when {
            stack.isNotEmpty() -> Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable { pageState.stack = stack.dropLast(1) }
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
                            .clickable { pageState.selectedTab = index }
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
                if (page.hasMore) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        LoadMoreButton(page.loadingMore) { onLoadMore(node.parentId, node.query) }
                    }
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
                if (page.hasMore) {
                    item {
                        LoadMoreButton(page.loadingMore) { onLoadMore(node.parentId, node.query) }
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadMoreButton(loading: Boolean, onClick: () -> Unit) {
    val colors = AutoColors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        if (loading) {
            CircularProgressIndicator(color = colors.Accent, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
        } else {
            Box(
                modifier = Modifier
                    .height(44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(colors.ButtonBg)
                    .clickable(onClick = onClick)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("Load more", color = colors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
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
