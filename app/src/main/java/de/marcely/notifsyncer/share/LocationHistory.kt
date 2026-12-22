package de.marcely.notifsyncer.share

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import de.marcely.notifsyncer.share.maps.MapsLinks
import de.marcely.notifsyncer.utils.supervisedScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** A place a paired device sent, as the history shows it. */
data class LocationHistoryEntry(
    /** What to open: the map link as it was sent. */
    val url: String,
    /** Name of the device that sent it (the last time). */
    val deviceName: String,
    /** When it was last sent. */
    val lastSentAt: Long,
    /** How often it was sent. */
    val count: Int,
    /** Same place as another entry's, whatever its link looks like. */
    val key: String
)

/**
 * The places paired devices sent to this one, newest first. Sending the same place again doesn't
 * add a second entry: it moves the first to the top and counts up. Entries older than the kept
 * days are dropped. Stored in a small private file; only written while the feature is enabled.
 */
class LocationHistory(context: Context) {
    /** Replaced as a whole: the app being killed while writing leaves the old one. */
    private val file = AtomicFile(File(context.applicationContext.filesDir, "location_history.json"))
    /** Loading and every change, one after another in their order, off the main thread. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = supervisedScope("LocationHistory", Dispatchers.IO.limitedParallelism(1))
    private val _entries = MutableStateFlow<List<LocationHistoryEntry>>(emptyList())
    val entries: StateFlow<List<LocationHistoryEntry>> = _entries

    init {
        scope.launch { _entries.value = load() }
    }

    /** Adds a place that was just sent by [deviceName]. */
    fun record(urlOrText: String, deviceName: String, keepDays: Int, now: Long = System.currentTimeMillis()) {
        val url = MapsLinks.findIn(urlOrText).firstOrNull() ?: urlOrText.trim()
        if (url.isEmpty()) return
        scope.launch {
            val key = keyOf(url)
            val current = _entries.value
            val previous = current.firstOrNull { it.key == key }
            val entry = LocationHistoryEntry(url, deviceName, now, (previous?.count ?: 0) + 1, key)
            commit(listOf(entry) + current.filter { it.key != key }, keepDays, now)
        }
    }

    /** Drops what is older than [keepDays]. */
    fun prune(keepDays: Int, now: Long = System.currentTimeMillis()) {
        scope.launch { commit(_entries.value, keepDays, now) }
    }

    fun clear() {
        scope.launch { commit(emptyList(), Int.MAX_VALUE, 0L) }
    }

    private fun commit(list: List<LocationHistoryEntry>, keepDays: Int, now: Long) {
        val limit = if (keepDays == Int.MAX_VALUE) Long.MIN_VALUE else now - keepDays * DAY_MS
        val kept = list.filter { it.lastSentAt >= limit }.take(MAX_ENTRIES)
        if (kept == _entries.value) return
        _entries.value = kept
        save(kept)
    }

    private fun keyOf(url: String): String =
        runCatching { MapsLinks.destinationOf(url) }.getOrNull()?.lowercase() ?: url.lowercase()

    private fun load(): List<LocationHistoryEntry> = try {
        run {
            val array = JSONArray(file.readFully().decodeToString())
            (0 until array.length()).map {
                val o = array.getJSONObject(it)
                LocationHistoryEntry(
                    url = o.getString("url"),
                    deviceName = o.optString("device"),
                    lastSentAt = o.getLong("at"),
                    count = o.optInt("count", 1),
                    key = o.getString("key")
                )
            }.sortedByDescending { it.lastSentAt }
        }
    } catch (_: FileNotFoundException) {
        emptyList()
    } catch (e: Exception) {
        Log.w("LocationHistory", "Unreadable history, starting empty", e)
        emptyList()
    }

    private fun save(list: List<LocationHistoryEntry>) {
        try {
            val array = JSONArray()
            list.forEach {
                array.put(
                    JSONObject().put("url", it.url).put("device", it.deviceName)
                        .put("at", it.lastSentAt).put("count", it.count).put("key", it.key)
                )
            }
            val output = file.startWrite()
            try {
                output.write(array.toString().toByteArray())
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
        } catch (e: Exception) {
            Log.w("LocationHistory", "Couldn't save the history", e)
        }
    }

    companion object {
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val MAX_ENTRIES = 200
    }
}
