package de.marcely.notifsyncer.carapps

import android.graphics.Bitmap
import android.media.session.PlaybackState

/** Commands the overlay can send to a media app. */
enum class MediaCommandType {
    /** Resume; starts the app's last item when nothing of it is playing. */
    PLAY,
    PAUSE,
    NEXT,
    PREVIOUS,
    /** Play what matches [de.marcely.notifsyncer.network.NetPacket.MediaCommand.query]. */
    SEARCH,
    /** Play a browse item ([de.marcely.notifsyncer.network.NetPacket.MediaCommand.mediaId]). Needs browsing. */
    PLAY_ITEM,
    /** Jump to [de.marcely.notifsyncer.network.NetPacket.MediaCommand.positionMs]. */
    SEEK_TO,
    /** One of the app's own buttons ([de.marcely.notifsyncer.network.NetPacket.MediaCommand.customAction]). */
    CUSTOM_ACTION,
    /** Play [de.marcely.notifsyncer.network.NetPacket.MediaCommand.queueItemId] from the queue. */
    SKIP_TO_QUEUE_ITEM;

    companion object {
        fun fromName(name: String): MediaCommandType? = entries.firstOrNull { it.name == name }
    }
}

/** A media app's playback as the overlay shows it. */
data class MediaUiState(
    val packageName: String,
    val appName: String,
    val title: String?,
    val subtitle: String?,
    val album: String?,
    val durationMs: Long,
    val state: Int,
    /** Position at [receivedAt]; -1 if unknown. */
    val positionMs: Long,
    val speed: Float,
    val actions: Long,
    val art: Bitmap?,
    /** SystemClock.elapsedRealtime() when this arrived. */
    val receivedAt: Long,
    /** Playing on this device rather than the connected one. */
    val isLocal: Boolean,
    /** The app's own buttons (like, shuffle, skip 30 s …). */
    val customActions: List<MediaCustomActionUi> = emptyList(),
    /** "Up next", as far as the app shares it. */
    val queue: List<MediaQueueItemUi> = emptyList(),
    val queueTitle: String? = null,
    val activeQueueItemId: Long = -1
) {
    val isPlaying: Boolean get() = isActivePlaybackState(state)

    fun supports(action: Long): Boolean = actions and action != 0L

    /** The position at [now] (elapsedRealtime), moved on while playing and capped at the duration. */
    fun positionAt(now: Long): Long {
        if (positionMs < 0) return -1
        val moved = if (state == PlaybackState.STATE_PLAYING) {
            positionMs + ((now - receivedAt).coerceAtLeast(0) * speed).toLong()
        } else positionMs
        return if (durationMs > 0) moved.coerceIn(0, durationMs) else moved.coerceAtLeast(0)
    }
}

/** A media command from the overlay, with what it needs. */
data class MediaCommandRequest(
    val type: MediaCommandType,
    val query: String? = null,
    val mediaId: String? = null,
    val customAction: String? = null,
    val positionMs: Long = -1,
    val queueItemId: Long = -1
)

/** One of a media app's own buttons. */
data class MediaCustomActionUi(val action: String, val name: String, val icon: Bitmap?)

data class MediaQueueItemUi(val id: Long, val title: String?, val subtitle: String?)

/** Playing or about to (buffering, connecting, skipping). */
fun isActivePlaybackState(state: Int): Boolean = when (state) {
    PlaybackState.STATE_PLAYING,
    PlaybackState.STATE_BUFFERING,
    PlaybackState.STATE_CONNECTING,
    PlaybackState.STATE_FAST_FORWARDING,
    PlaybackState.STATE_REWINDING,
    PlaybackState.STATE_SKIPPING_TO_NEXT,
    PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
    PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> true
    else -> false
}

/** Which of several sessions of one app to show: playing beats paused beats the rest. */
fun playbackRank(state: Int): Int = when {
    isActivePlaybackState(state) -> 2
    state == PlaybackState.STATE_PAUSED -> 1
    else -> 0
}

/**
 * The other device's and this device's media, one entry per app. An app on both: the device the
 * user picked for it ([preferLocal]: package → this device), else the one that's playing, else the
 * other device's (that's the one the overlay is mainly for).
 */
fun mergeMediaStates(
    remote: List<MediaUiState>,
    local: List<MediaUiState>,
    preferLocal: Map<String, Boolean> = emptyMap()
): Map<String, MediaUiState> {
    val merged = LinkedHashMap<String, MediaUiState>()
    for (state in remote + local) {
        val preferred = preferLocal[state.packageName]
        if (preferred != null && preferred != state.isLocal) continue
        val existing = merged[state.packageName]
        if (existing == null || playbackRank(state.state) > playbackRank(existing.state)) {
            merged[state.packageName] = state
        }
    }
    return merged
}

// ---- Browsing ------------------------------------------------------------------------------------

/** One entry of a media app's library. */
data class MediaBrowseItemUi(
    val mediaId: String,
    val title: String?,
    val subtitle: String?,
    val browsable: Boolean,
    val playable: Boolean,
    val icon: Bitmap?,
    /** How the app wants this item's children shown: null if it doesn't say. */
    val childrenGrid: Boolean?
)

/** One level of a media app's library (or its search results), as far as it has arrived. */
data class MediaBrowsePage(
    val packageName: String,
    val parentId: String?,
    val query: String?,
    val status: Status,
    val items: List<MediaBrowseItemUi> = emptyList(),
    val error: String? = null,
    val recentOnly: Boolean = false,
    val searchSupported: Boolean = false,
    val grid: Boolean = false,
    /** SystemClock.elapsedRealtime() of the request or the answer. */
    val updatedAt: Long,
    val isLocal: Boolean,
    /** The app has more items than arrived so far ("Load more"). */
    val hasMore: Boolean = false,
    /** "Load more" is underway. */
    val loadingMore: Boolean = false
) {
    enum class Status { LOADING, READY, ERROR }
}

/** [page] with the next items of the same level appended (a "Load more" answer at [offset]). */
fun appendBrowseItems(page: MediaBrowsePage, offset: Int, items: List<MediaBrowseItemUi>, hasMore: Boolean, at: Long): MediaBrowsePage {
    // Keep what was there up to the offset; a repeated answer replaces instead of duplicating.
    val kept = page.items.take(offset.coerceIn(0, page.items.size))
    return page.copy(items = kept + items, hasMore = hasMore, loadingMore = false, updatedAt = at)
}

/** The key of a page in the cache: an app plus a parent (null: root) or a search. */
fun mediaBrowseKey(packageName: String, parentId: String?, query: String?): String =
    packageName + '\u0000' + (parentId ?: "") + '\u0000' + (query ?: "")

/**
 * Android Auto shows an app's top level as tabs when it consists of up to four browsable
 * categories (Home, Library, Podcasts …). Returns them, or null for a plain list.
 */
fun mediaBrowseTabs(root: List<MediaBrowseItemUi>): List<MediaBrowseItemUi>? =
    root.takeIf { it.size in 1..4 && it.all { item -> item.browsable } }

/** Content style values of Android Auto's media hints: 2 grid, 4 category grid; 1 and 3 are lists. */
fun isGridContentStyle(style: Int): Boolean = style == 2 || style == 4

/** A failed media command, shown on that app's page for a few seconds. */
data class MediaError(
    val packageName: String,
    val reason: String,
    /** SystemClock.elapsedRealtime() when it happened. */
    val at: Long
)
