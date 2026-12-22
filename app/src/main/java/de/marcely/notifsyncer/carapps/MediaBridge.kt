package de.marcely.notifsyncer.carapps

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.service.media.MediaBrowserService
import android.util.Log
import android.view.KeyEvent
import androidx.core.net.toUri
import android.util.LruCache
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.sync.MessengerSyncService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * Experimental car media, on the device that plays: reports the active media sessions and carries
 * out commands for them. Uses the notification listener's access to media sessions, so it works
 * for every app that plays, without an Android Auto host.
 *
 * Commands for an app that isn't playing go down a ladder until one works:
 * 1. its active session, if any;
 * 2. a [MediaBrowser] connection to its MediaBrowserService, for the session token (some apps
 *    refuse callers they don't know);
 * 3. search: the app's "play from search" activity (what voice assistants use); resume: a play
 *    media-button event sent straight to the app, like a Bluetooth headset's play button.
 * If the app then doesn't start playing, [onFailure] tells why.
 *
 * Everything runs on the main thread. Without notification access it reports nothing.
 */
class MediaBridge(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onStates: (List<NetPacket.MediaStateInfo>) -> Unit,
    private val onFailure: (packageName: String, reason: String) -> Unit,
    private val images: MediaImages,
    /** The session of a live [MediaBrowseBridge] connection to an app, if there is one. */
    private val browseSession: (packageName: String) -> MediaSession.Token? = { null }
) {

    companion object {
        private const val TAG = "MediaBridge"
        /** Session callbacks come in bursts (metadata, then state, then queue): send once after. */
        private const val PUBLISH_DELAY_MS = 250L
        private const val ART_SIZE_PX = 320
        private const val BROWSER_CONNECT_TIMEOUT_MS = 6_000L
        /** Some apps stop when the last client unbinds, so the connection is kept for a while. */
        private const val BROWSER_HOLD_MS = 30_000L
        /** How long an app gets to start playing before it counts as failed. */
        private const val START_CHECK_MS = 7_000L
        private const val MAX_CUSTOM_ACTIONS = 6
        private const val CUSTOM_ACTION_ICON_PX = 72
        private const val MAX_QUEUE_ITEMS = 100
    }

    private val main = Handler(Looper.getMainLooper())
    /** One at a time, in order: an older state must never overtake a newer one. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val encoder = Dispatchers.Default.limitedParallelism(1)
    private val pm = context.packageManager
    private val sessionManager = context.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(context, MessengerSyncService::class.java)

    private val callbacks = LinkedHashMap<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private val sentArtKeys = HashSet<String>()
    private val browsers = HashMap<String, MediaBrowser>()
    private val labels = HashMap<String, String>()
    private var running = false

    /** Artwork apps only give as a URI, loaded in the background (main thread state). */
    private val artFromUris = LruCache<String, Bitmap>(8)
    private val artUrisLoading = HashSet<String>()
    private val artUrisFailed = HashSet<String>()
    /** Custom action icons by "package:resource", null if there's none. */
    private val actionIcons = HashMap<String, ByteArray?>()
    /** The queue last sent per app; a queue is only sent again when it changed. */
    private val sentQueueKeys = HashMap<String, String>()

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        if (running) setControllers(list.orEmpty())
    }
    private val publishRunnable = Runnable { publish() }

    val isRunning: Boolean get() = running

    /** Starts reporting; each change is sent via [onStates]. Art is sent once per [start]. */
    fun start() {
        if (running) return
        running = true
        sentArtKeys.clear()
        sentQueueKeys.clear()
        artUrisFailed.clear()
        try {
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, main)
            setControllers(sessionManager.getActiveSessions(listenerComponent))
        } catch (e: SecurityException) {
            Log.w(TAG, "No access to media sessions (notification access missing?)", e)
            onStates(emptyList())
        }
    }

    fun stop() {
        if (!running) return
        running = false
        main.removeCallbacks(publishRunnable)
        try { sessionManager.removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Exception) {}
        for ((controller, callback) in callbacks.values) {
            try { controller.unregisterCallback(callback) } catch (_: Exception) {}
        }
        callbacks.clear()
    }

    /** Stops reporting and closes every browser connection. */
    fun release() {
        stop()
        for (browser in browsers.values) {
            try { browser.disconnect() } catch (_: Exception) {}
        }
        browsers.clear()
        main.removeCallbacksAndMessages(null)
    }

    private fun setControllers(list: List<MediaController>) {
        val tokens = list.map { it.sessionToken }.toSet()
        val gone = callbacks.keys - tokens
        for (token in gone) {
            callbacks.remove(token)?.let { (controller, callback) ->
                try { controller.unregisterCallback(callback) } catch (_: Exception) {}
            }
        }
        for (controller in list) {
            if (controller.sessionToken in callbacks) continue
            val callback = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = schedulePublish()
                override fun onMetadataChanged(metadata: MediaMetadata?) = schedulePublish()
                override fun onSessionDestroyed() = schedulePublish()
                override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) = schedulePublish()
                override fun onQueueTitleChanged(title: CharSequence?) = schedulePublish()
            }
            try {
                controller.registerCallback(callback, main)
                callbacks[controller.sessionToken] = controller to callback
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't watch ${controller.packageName}", e)
            }
        }
        schedulePublish()
    }

    private fun schedulePublish() {
        main.removeCallbacks(publishRunnable)
        main.postDelayed(publishRunnable, PUBLISH_DELAY_MS)
    }

    private class Snapshot(val info: NetPacket.MediaStateInfo, val art: Bitmap?)

    private fun publish() {
        if (!running) return
        val best = LinkedHashMap<String, MediaController>()
        for ((controller, _) in callbacks.values) {
            val pkg = controller.packageName ?: continue
            val current = best[pkg]
            if (current == null || playbackRank(controller.playbackState?.state ?: 0) > playbackRank(current.playbackState?.state ?: 0)) {
                best[pkg] = controller
            }
        }
        val snapshots = best.values.mapNotNull { controller ->
            try { snapshot(controller) } catch (e: Exception) {
                Log.w(TAG, "Couldn't read ${controller.packageName}", e)
                null
            }
        }
        // Encoding the artwork is the only slow part.
        scope.launch(encoder) {
            val states = snapshots.map { snap ->
                val art = snap.art
                if (art == null) snap.info else {
                    val bytes = try { encodeArt(art) } catch (_: Exception) { null }
                    snap.info.copy(art = bytes)
                }
            }
            onStates(states)
        }
    }

    private fun snapshot(controller: MediaController): Snapshot {
        val pkg = controller.packageName
        val metadata = controller.metadata
        val playback = controller.playbackState

        val title = metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val subtitle = metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM)
        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        var art = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        var artSource = art?.let { "${it.width}x${it.height}" }
        if (art == null) {
            // Many apps give only a URI for the artwork.
            val uri = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_ART_URI)
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
            if (!uri.isNullOrBlank()) {
                art = artFromUri(uri)
                artSource = uri
            }
        }

        val state = playback?.state ?: PlaybackState.STATE_NONE
        val position = when {
            playback == null || playback.position < 0 -> -1L
            state == PlaybackState.STATE_PLAYING && playback.lastPositionUpdateTime > 0 ->
                playback.position + ((SystemClock.elapsedRealtime() - playback.lastPositionUpdateTime) * playback.playbackSpeed).toLong()
            else -> playback.position
        }

        // The art is identified by what it shows; it's sent only the first time per subscription.
        val artKey = art?.let { "$pkg|$title|$subtitle|$album|$artSource".hashCode().toString(16) }
        val sendArt = artKey != null && sentArtKeys.add(artKey)

        val customActions = playback?.customActions.orEmpty().take(MAX_CUSTOM_ACTIONS).map { action ->
            NetPacket.MediaCustomAction(
                action = action.action,
                name = action.name?.toString() ?: action.action,
                icon = actionIcon(pkg, action.icon)
            )
        }

        val queue = try { controller.queue } catch (_: Exception) { null }.orEmpty().take(MAX_QUEUE_ITEMS).map {
            NetPacket.MediaQueueItem(it.queueId, it.description.title?.toString(), it.description.subtitle?.toString())
        }
        val queueKey = if (queue.isEmpty()) null else queue.joinToString("|") { "${it.id}:${it.title}" }.hashCode().toString(16)
        val sendQueue = sentQueueKeys[pkg] != (queueKey ?: "")
        if (sendQueue) sentQueueKeys[pkg] = queueKey ?: ""

        val info = NetPacket.MediaStateInfo(
            packageName = pkg,
            appName = label(pkg),
            title = title,
            subtitle = subtitle,
            album = album,
            durationMs = max(0L, duration),
            state = state,
            positionMs = if (duration > 0 && position > duration) duration else position,
            speed = playback?.playbackSpeed ?: 1f,
            actions = playback?.actions ?: 0L,
            artKey = artKey,
            customActions = customActions,
            queueKey = queueKey,
            queueIncluded = sendQueue,
            queue = if (sendQueue) queue else emptyList(),
            queueTitle = try { controller.queueTitle?.toString() } catch (_: Exception) { null },
            activeQueueItemId = playback?.activeQueueItemId ?: -1
        )
        return Snapshot(info, if (sendArt) art else null)
    }

    private fun encodeArt(art: Bitmap): ByteArray = images.encode(art, ART_SIZE_PX, quality = 82)

    /** Cached artwork for [uri], or null while it loads (a publish follows once it's there). */
    private fun artFromUri(uri: String): Bitmap? {
        artFromUris.get(uri)?.let { return it }
        if (uri in artUrisLoading || uri in artUrisFailed) return null
        artUrisLoading += uri
        scope.launch(Dispatchers.IO) {
            val bitmap = images.fromUri(uri.toUri(), ART_SIZE_PX)
            main.post {
                artUrisLoading -= uri
                if (bitmap != null) {
                    artFromUris.put(uri, bitmap)
                    schedulePublish()
                } else {
                    if (artUrisFailed.size > 50) artUrisFailed.clear()
                    artUrisFailed += uri
                }
            }
        }
        return null
    }

    private fun actionIcon(pkg: String, resId: Int): ByteArray? {
        if (resId == 0) return null
        val key = "$pkg:$resId"
        if (key in actionIcons) return actionIcons[key]
        val icon = images.fromResource(pkg, resId, CUSTOM_ACTION_ICON_PX)?.let {
            try { images.encode(it, CUSTOM_ACTION_ICON_PX) } catch (_: Exception) { null }
        }
        actionIcons[key] = icon
        return icon
    }

    private fun label(pkg: String): String = labels.getOrPut(pkg) {
        try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
    }

    // ---- Commands ----------------------------------------------------------------------------

    /** Carries out [command] for [pkg]. Works whether or not [start] was called. */
    fun execute(
        pkg: String,
        command: MediaCommandType,
        query: String? = null,
        mediaId: String? = null,
        customAction: String? = null,
        positionMs: Long = -1,
        queueItemId: Long = -1
    ) {
        try {
            executeUnchecked(pkg, command, query, mediaId, customAction, positionMs, queueItemId)
        } catch (e: Exception) {
            // What to play comes from the other device, and the app's session may be gone by now.
            Log.w(TAG, "$command for $pkg failed", e)
            onFailure(pkg, "${label(pkg)} couldn't do that")
        }
    }

    private fun executeUnchecked(
        pkg: String,
        command: MediaCommandType,
        query: String?,
        mediaId: String?,
        customAction: String?,
        positionMs: Long,
        queueItemId: Long
    ) {
        val controller = activeController(pkg)
        val name = label(pkg)
        when (command) {
            MediaCommandType.SEEK_TO -> if (positionMs >= 0) {
                controller?.transportControls?.seekTo(positionMs) ?: onFailure(pkg, "$name isn't playing")
            }
            MediaCommandType.CUSTOM_ACTION -> {
                val action = customAction ?: return
                controller?.transportControls?.sendCustomAction(action, Bundle()) ?: onFailure(pkg, "$name isn't playing")
            }
            MediaCommandType.SKIP_TO_QUEUE_ITEM -> if (queueItemId >= 0) {
                controller?.transportControls?.skipToQueueItem(queueItemId) ?: onFailure(pkg, "$name isn't playing")
            }
            MediaCommandType.PLAY_ITEM -> {
                val id = mediaId ?: return
                if (controller != null) {
                    controller.transportControls.playFromMediaId(id, Bundle())
                } else {
                    withBrowserController(pkg,
                        onController = { browserController ->
                            browserController.transportControls.playFromMediaId(id, Bundle())
                            expectPlayback(pkg, "$name didn't start playing")
                        },
                        fallback = { onFailure(pkg, "$name can't play this from here") }
                    )
                }
            }
            MediaCommandType.PAUSE -> controller?.transportControls?.pause() ?: onFailure(pkg, "$name isn't playing")
            MediaCommandType.NEXT -> controller?.transportControls?.skipToNext() ?: onFailure(pkg, "$name isn't playing")
            MediaCommandType.PREVIOUS -> controller?.transportControls?.skipToPrevious() ?: onFailure(pkg, "$name isn't playing")
            MediaCommandType.PLAY -> {
                if (controller != null) {
                    controller.transportControls.play()
                } else {
                    resume(pkg, name)
                }
            }
            MediaCommandType.SEARCH -> {
                val text = query?.trim().orEmpty()
                if (text.isEmpty()) return
                search(pkg, name, text, controller)
            }
        }
    }

    private fun activeController(pkg: String): MediaController? {
        val sessions = try {
            sessionManager.getActiveSessions(listenerComponent)
        } catch (e: SecurityException) {
            Log.w(TAG, "No access to media sessions", e)
            return null
        }
        return sessions.filter { it.packageName == pkg }.maxByOrNull { playbackRank(it.playbackState?.state ?: 0) }
    }

    private fun resume(pkg: String, name: String) {
        withBrowserController(pkg,
            onController = { controller ->
                controller.transportControls.play()
                expectPlayback(pkg, "$name didn't start playing")
            },
            fallback = {
                if (sendMediaButton(pkg)) {
                    expectPlayback(pkg, "$name didn't start playing")
                } else {
                    onFailure(pkg, "$name can't be started from here. Start it once on the phone")
                }
            }
        )
    }

    private fun search(pkg: String, name: String, query: String, controller: MediaController?) {
        if (controller != null) {
            if (controller.playbackState?.actions?.and(PlaybackState.ACTION_PLAY_FROM_SEARCH) != 0L) {
                controller.transportControls.playFromSearch(query, Bundle())
                return
            }
            if (!searchViaActivity(pkg, query)) onFailure(pkg, "$name doesn't support search from here")
            return
        }
        withBrowserController(pkg,
            onController = { browserController ->
                browserController.transportControls.playFromSearch(query, Bundle())
                expectPlayback(pkg, "$name found nothing to play")
            },
            fallback = {
                if (searchViaActivity(pkg, query)) {
                    expectPlayback(pkg, "$name didn't start playing")
                } else {
                    onFailure(pkg, "$name doesn't support search from here")
                }
            }
        )
    }

    /** Fails silently on some Android versions when the app is in the background; [expectPlayback] catches that. */
    private fun searchViaActivity(pkg: String, query: String): Boolean {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .setPackage(pkg)
            .putExtra(SearchManager.QUERY, query)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(pm) == null) return false
        return try {
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Play-from-search for $pkg failed", e)
            false
        }
    }

    private fun sendMediaButton(pkg: String): Boolean {
        val receiver = try {
            pm.queryBroadcastReceivers(Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(pkg), 0).firstOrNull()?.activityInfo
        } catch (_: Exception) { null } ?: return false
        val component = ComponentName(receiver.packageName, receiver.name)
        return try {
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                context.sendBroadcast(
                    Intent(Intent.ACTION_MEDIA_BUTTON)
                        .setComponent(component)
                        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PLAY))
                )
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Media button for $pkg failed", e)
            false
        }
    }

    /** Connects to the app's MediaBrowserService for its session; [fallback] if it has none or refuses. */
    private fun withBrowserController(pkg: String, onController: (MediaController) -> Unit, fallback: () -> Unit) {
        // Browsing already connected to the app: use that session (and the access it was granted).
        browseSession(pkg)?.let { token ->
            try {
                onController(MediaController(context, token))
                return
            } catch (e: Exception) {
                Log.d(TAG, "Browse session of $pkg unusable: ${e.message}")
            }
        }

        val service = try {
            pm.queryIntentServices(Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(pkg), 0).firstOrNull()?.serviceInfo
        } catch (_: Exception) { null }
        if (service == null) {
            fallback()
            return
        }

        browsers.remove(pkg)?.let { try { it.disconnect() } catch (_: Exception) {} }

        var done = false
        var browser: MediaBrowser? = null
        fun close() {
            val b = browser ?: return
            if (browsers[pkg] === b) browsers.remove(pkg)
            try { b.disconnect() } catch (_: Exception) {}
        }
        val timeout = Runnable {
            if (done) return@Runnable
            done = true
            Log.d(TAG, "Browser connection to $pkg timed out")
            close()
            fallback()
        }

        browser = MediaBrowser(context, ComponentName(service.packageName, service.name), object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() {
                if (done) return
                done = true
                main.removeCallbacks(timeout)
                val b = browser ?: return
                try {
                    onController(MediaController(context, b.sessionToken))
                } catch (e: Exception) {
                    Log.w(TAG, "Browser session of $pkg unusable", e)
                    close()
                    fallback()
                    return
                }
                main.postDelayed({ close() }, BROWSER_HOLD_MS)
            }

            override fun onConnectionFailed() {
                if (done) return
                done = true
                main.removeCallbacks(timeout)
                Log.d(TAG, "$pkg refused the browser connection")
                close()
                fallback()
            }

            override fun onConnectionSuspended() {
                close()
            }
        }, null)

        browsers[pkg] = browser
        main.postDelayed(timeout, BROWSER_CONNECT_TIMEOUT_MS)
        try {
            browser.connect()
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't connect to $pkg", e)
            main.removeCallbacks(timeout)
            timeout.run()
        }
    }

    /** Reports [reason] unless [pkg] plays within [START_CHECK_MS]. */
    private fun expectPlayback(pkg: String, reason: String) {
        main.postDelayed({
            val playing = activeController(pkg)?.playbackState?.state?.let(::isActivePlaybackState) == true
            if (!playing) onFailure(pkg, reason)
        }, START_CHECK_MS)
    }
}
