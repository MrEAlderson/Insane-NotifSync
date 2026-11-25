package de.marcely.notifsyncer.carapps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.session.MediaSession
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.util.Log
import androidx.core.graphics.scale
import de.marcely.notifsyncer.network.NetPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max

/**
 * Experimental car media browsing, on the device that has the apps: walks a media app's library
 * through its MediaBrowserService, the way Android Auto does, but without being an Android Auto host.
 *
 * - Connects with Android Auto's root hints. An app that refuses is asked again for its "recent"
 *   root (what Android's media resumption gets), which many apps allow anyone; then only recent
 *   items can be browsed.
 * - One connection per app, kept for a while so walking the tree stays quick, and so items can
 *   be played through the same session ([sessionToken]).
 * - Icons come from the item's bitmap or its URI (content or http/https), scaled down to JPEGs.
 *
 * Call from the main thread; results arrive on a background thread.
 */
class MediaBrowseBridge(
    private val context: Context,
    private val scope: CoroutineScope
) {

    companion object {
        private const val TAG = "MediaBrowseBridge"
        private const val CONNECT_TIMEOUT_MS = 8_000L
        private const val LOAD_TIMEOUT_MS = 12_000L
        private const val IDLE_DISCONNECT_MS = 90_000L
        private const val MAX_ITEMS = 100
        private const val MAX_ICONS = 60
        private const val ICON_PX = 160
        private const val MAX_ICON_BYTES = 3 * 1024 * 1024
        private const val ICON_TIMEOUT_MS = 4_000

        private const val SERVICE_INTERFACE = "android.media.browse.MediaBrowserService"
        /** MediaBrowserServiceCompat.BrowserRoot.EXTRA_RECENT */
        private const val EXTRA_RECENT = "android.service.media.extra.RECENT"
        private const val HINT_CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
        private const val EXTRA_SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"
        private const val CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        private const val CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
    }

    /** What a browse or search produced: [items], or why there are none ([error]). */
    class Result(
        val items: List<NetPacket.MediaBrowseItem> = emptyList(),
        val error: String? = null,
        val recentOnly: Boolean = false,
        val searchSupported: Boolean = false,
        val grid: Boolean = false
    )

    private class Connection(val browser: MediaBrowserCompat, val recentOnly: Boolean) {
        var lastUsed = SystemClock.elapsedRealtime()
    }

    private val main = Handler(Looper.getMainLooper())
    private val pm = context.packageManager
    private val connections = HashMap<String, Connection>()
    private val waiting = HashMap<String, MutableList<(Connection?, String?) -> Unit>>()
    private val idleChecks = HashMap<String, Runnable>()

    /** Icons load a few at a time: a page of 60 shouldn't open 60 downloads at once. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val iconDispatcher = Dispatchers.IO.limitedParallelism(6)

    /** The session of a live browse connection, so its items are played in the same session. */
    fun sessionToken(pkg: String): MediaSession.Token? {
        val connection = connections[pkg] ?: return null
        if (!connection.browser.isConnected) return null
        return try {
            connection.browser.sessionToken.token as? MediaSession.Token
        } catch (_: Exception) { null }
    }

    /** The children of [parentId] (null: root), or with [query] the app's search results. */
    fun browse(pkg: String, parentId: String?, query: String?, onResult: (Result) -> Unit) {
        connect(pkg) { connection, error ->
            if (connection == null) {
                onResult(Result(error = error ?: "${label(pkg)} can't be browsed"))
                return@connect
            }
            connection.lastUsed = SystemClock.elapsedRealtime()
            if (query != null) search(pkg, connection, query, onResult)
            else load(pkg, connection, parentId ?: connection.browser.root, onResult)
        }
    }

    fun release() {
        for ((pkg, connection) in connections) {
            idleChecks.remove(pkg)?.let { main.removeCallbacks(it) }
            try { connection.browser.disconnect() } catch (_: Exception) {}
        }
        connections.clear()
    }

    // ---- Connecting ------------------------------------------------------------------------------

    private fun connect(pkg: String, callback: (Connection?, String?) -> Unit) {
        connections[pkg]?.let { existing ->
            if (existing.browser.isConnected) {
                callback(existing, null)
                return
            }
            connections.remove(pkg)
        }
        waiting[pkg]?.let { it += callback; return }
        waiting[pkg] = mutableListOf(callback)

        val service = try {
            pm.queryIntentServices(Intent(SERVICE_INTERFACE).setPackage(pkg), 0).firstOrNull()?.serviceInfo
        } catch (_: Exception) { null }
        if (service == null) {
            finishConnect(pkg, null, "${label(pkg)} has no library to browse")
            return
        }
        tryConnect(pkg, ComponentName(service.packageName, service.name), recent = false)
    }

    private fun tryConnect(pkg: String, component: ComponentName, recent: Boolean) {
        val hints = Bundle().apply {
            putBoolean(HINT_CONTENT_STYLE_SUPPORTED, true)
            if (recent) putBoolean(EXTRA_RECENT, true)
        }
        var done = false
        var browser: MediaBrowserCompat? = null

        fun failed() {
            if (done) return
            done = true
            try { browser?.disconnect() } catch (_: Exception) {}
            if (!recent) {
                Log.d(TAG, "$pkg refused a full browse, trying its recent root")
                tryConnect(pkg, component, recent = true)
            } else {
                finishConnect(pkg, null, "${label(pkg)} doesn't let other apps browse it. Search and Play still work")
            }
        }
        val timeout = Runnable { failed() }

        browser = MediaBrowserCompat(context, component, object : MediaBrowserCompat.ConnectionCallback() {
            override fun onConnected() {
                if (done) return
                done = true
                main.removeCallbacks(timeout)
                val connected = browser ?: return
                val connection = Connection(connected, recentOnly = recent)
                connections[pkg] = connection
                scheduleIdleCheck(pkg)
                finishConnect(pkg, connection, null)
            }

            override fun onConnectionFailed() {
                main.removeCallbacks(timeout)
                failed()
            }

            override fun onConnectionSuspended() {
                connections.remove(pkg)
            }
        }, hints)

        main.postDelayed(timeout, CONNECT_TIMEOUT_MS)
        try {
            browser.connect()
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't connect to $pkg", e)
            main.removeCallbacks(timeout)
            failed()
        }
    }

    private fun finishConnect(pkg: String, connection: Connection?, error: String?) {
        val callbacks = waiting.remove(pkg) ?: return
        for (callback in callbacks) {
            try { callback(connection, error) } catch (e: Exception) { Log.w(TAG, "Browse callback failed", e) }
        }
    }

    private fun scheduleIdleCheck(pkg: String) {
        idleChecks.remove(pkg)?.let { main.removeCallbacks(it) }
        val check = object : Runnable {
            override fun run() {
                val connection = connections[pkg] ?: run { idleChecks.remove(pkg); return }
                val idle = SystemClock.elapsedRealtime() - connection.lastUsed
                if (idle >= IDLE_DISCONNECT_MS) {
                    idleChecks.remove(pkg)
                    connections.remove(pkg)
                    try { connection.browser.disconnect() } catch (_: Exception) {}
                } else {
                    main.postDelayed(this, IDLE_DISCONNECT_MS - idle)
                }
            }
        }
        idleChecks[pkg] = check
        main.postDelayed(check, IDLE_DISCONNECT_MS)
    }

    // ---- Loading ---------------------------------------------------------------------------------

    private fun load(pkg: String, connection: Connection, parentId: String, onResult: (Result) -> Unit) {
        val browser = connection.browser
        var done = false
        lateinit var callback: MediaBrowserCompat.SubscriptionCallback

        fun finish(children: List<MediaBrowserCompat.MediaItem>?, error: String?) {
            if (done) return
            done = true
            // Only this answer is wanted, not later updates of the same level.
            main.post { try { browser.unsubscribe(parentId, callback) } catch (_: Exception) {} }
            if (children == null) {
                onResult(Result(error = error, recentOnly = connection.recentOnly))
            } else {
                buildResult(connection, children, onResult)
            }
        }
        val timeout = Runnable { finish(null, "${label(pkg)} didn't answer") }

        callback = object : MediaBrowserCompat.SubscriptionCallback() {
            override fun onChildrenLoaded(parentId: String, children: List<MediaBrowserCompat.MediaItem>) {
                main.removeCallbacks(timeout)
                finish(children, null)
            }

            override fun onChildrenLoaded(parentId: String, children: List<MediaBrowserCompat.MediaItem>, options: Bundle) {
                main.removeCallbacks(timeout)
                finish(children, null)
            }

            override fun onError(parentId: String) {
                main.removeCallbacks(timeout)
                finish(null, "${label(pkg)} couldn't load this")
            }

            override fun onError(parentId: String, options: Bundle) {
                main.removeCallbacks(timeout)
                finish(null, "${label(pkg)} couldn't load this")
            }
        }

        main.postDelayed(timeout, LOAD_TIMEOUT_MS)
        try {
            browser.subscribe(parentId, callback)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't browse $pkg", e)
            main.removeCallbacks(timeout)
            finish(null, "${label(pkg)} couldn't load this")
        }
    }

    private fun search(pkg: String, connection: Connection, query: String, onResult: (Result) -> Unit) {
        var done = false
        fun finish(items: List<MediaBrowserCompat.MediaItem>?, error: String?) {
            if (done) return
            done = true
            if (items == null) onResult(Result(error = error, recentOnly = connection.recentOnly))
            else buildResult(connection, items, onResult)
        }
        val timeout = Runnable { finish(null, "${label(pkg)} didn't answer") }
        main.postDelayed(timeout, LOAD_TIMEOUT_MS)
        try {
            connection.browser.search(query, Bundle(), object : MediaBrowserCompat.SearchCallback() {
                override fun onSearchResult(query: String, extras: Bundle?, items: List<MediaBrowserCompat.MediaItem>) {
                    main.removeCallbacks(timeout)
                    finish(items, null)
                }

                override fun onError(query: String, extras: Bundle?) {
                    main.removeCallbacks(timeout)
                    finish(null, "${label(pkg)} doesn't support search from here")
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't search $pkg", e)
            main.removeCallbacks(timeout)
            finish(null, "${label(pkg)} doesn't support search from here")
        }
    }

    private fun buildResult(connection: Connection, children: List<MediaBrowserCompat.MediaItem>, onResult: (Result) -> Unit) {
        // Read on the main thread, where the browser lives.
        val rootExtras = try { connection.browser.extras } catch (_: Exception) { null }
        val searchSupported = rootExtras.safeBoolean(EXTRA_SEARCH_SUPPORTED)
        val browsableStyle = rootExtras.safeInt(CONTENT_STYLE_BROWSABLE_HINT)
        val playableStyle = rootExtras.safeInt(CONTENT_STYLE_PLAYABLE_HINT)
        val list = children.filter { it.mediaId != null }.take(MAX_ITEMS)

        scope.launch(Dispatchers.IO) {
            val items = coroutineScope {
                list.mapIndexed { index, item ->
                    async(iconDispatcher) {
                        val description = item.description
                        val extras = try { description.extras } catch (_: Exception) { null }
                        val childStyle = extras.safeInt(CONTENT_STYLE_PLAYABLE_HINT).takeIf { it > 0 }
                            ?: extras.safeInt(CONTENT_STYLE_BROWSABLE_HINT)
                        NetPacket.MediaBrowseItem(
                            mediaId = item.mediaId!!,
                            title = description.title?.toString(),
                            subtitle = description.subtitle?.toString(),
                            browsable = item.isBrowsable,
                            playable = item.isPlayable,
                            icon = if (index < MAX_ICONS) loadIcon(description) else null,
                            childrenStyle = when {
                                childStyle <= 0 -> 0
                                isGridContentStyle(childStyle) -> 2
                                else -> 1
                            }
                        )
                    }
                }.awaitAll()
            }
            val mostlyPlayable = items.count { it.playable } * 2 > items.size
            val grid = isGridContentStyle(if (mostlyPlayable) playableStyle else browsableStyle)
            onResult(Result(items, null, connection.recentOnly, searchSupported, grid))
        }
    }

    // ---- Icons -----------------------------------------------------------------------------------

    private fun loadIcon(description: MediaDescriptionCompat): ByteArray? = try {
        val bitmap = description.iconBitmap ?: description.iconUri?.let { loadUri(it) }
        bitmap?.let { encode(it) }
    } catch (e: Exception) {
        Log.d(TAG, "No icon for ${description.mediaId}: ${e.message}")
        null
    }

    private fun loadUri(uri: Uri): Bitmap? = when (uri.scheme?.lowercase()) {
        // Usually vector drawables (tab icons), which can't be decoded as images.
        "android.resource" -> loadResource(uri)
            ?: context.contentResolver.openInputStream(uri)?.use { decodeScaled(readLimited(it)) }
        "content", "file" -> context.contentResolver.openInputStream(uri)?.use { decodeScaled(readLimited(it)) }
        "http", "https" -> {
            val connection = URL(uri.toString()).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = ICON_TIMEOUT_MS
                connection.readTimeout = ICON_TIMEOUT_MS
                connection.instanceFollowRedirects = true
                if (connection.responseCode !in 200..299) null
                else connection.inputStream.use { decodeScaled(readLimited(it)) }
            } finally {
                connection.disconnect()
            }
        }
        else -> null
    }

    /** android.resource://package/123 or android.resource://package/type/name */
    private fun loadResource(uri: Uri): Bitmap? {
        val pkg = uri.authority ?: return null
        val resources = pm.getResourcesForApplication(pkg)
        val segments = uri.pathSegments
        @android.annotation.SuppressLint("DiscouragedApi")
        val id = when (segments.size) {
            1 -> segments[0].toIntOrNull() ?: 0
            2 -> resources.getIdentifier(segments[1], segments[0], pkg)
            else -> 0
        }
        if (id == 0) return null
        val drawable = androidx.core.content.res.ResourcesCompat.getDrawable(resources, id, null) ?: return null
        val size = ICON_PX
        val bitmap = androidx.core.graphics.createBitmap(size, size)
        val canvas = android.graphics.Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        return bitmap
    }

    private fun readLimited(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_ICON_BYTES) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun decodeScaled(bytes: ByteArray?): Bitmap? {
        if (bytes == null) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= ICON_PX) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun encode(bitmap: Bitmap): ByteArray {
        val longest = max(bitmap.width, bitmap.height)
        val scaled = if (longest > ICON_PX) {
            val f = ICON_PX.toFloat() / longest
            bitmap.scale((bitmap.width * f).toInt().coerceAtLeast(1), (bitmap.height * f).toInt().coerceAtLeast(1))
        } else bitmap
        val out = ByteArrayOutputStream()
        // Transparent icons (tab symbols) would turn black as JPEG.
        if (scaled.hasAlpha()) scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
        else scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
        return out.toByteArray()
    }

    private fun label(pkg: String): String =
        try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
}

/** Extras may hold the app's own Parcelables, which can't be read here: never let that crash. */
private fun Bundle?.safeInt(key: String): Int = try { this?.getInt(key, 0) ?: 0 } catch (_: Exception) { 0 }
private fun Bundle?.safeBoolean(key: String): Boolean = try { this?.getBoolean(key, false) ?: false } catch (_: Exception) { false }
