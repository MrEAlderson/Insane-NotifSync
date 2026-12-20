package de.marcely.notifsyncer.share

import android.content.Context
import android.util.Log
import de.marcely.notifsyncer.share.maps.MapsLinks
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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
    private val file = File(context.applicationContext.filesDir, "location_history.json")
    private val lock = Any()
    private val _entries = MutableStateFlow<List<LocationHistoryEntry>>(emptyList())
    val entries: StateFlow<List<LocationHistoryEntry>> = _entries

    init {
        _entries.value = load()
    }

    /** Adds a place that was just sent by [deviceName]. */
    fun record(urlOrText: String, deviceName: String, keepDays: Int, now: Long = System.currentTimeMillis()) {
        val url = MapsLinks.findIn(urlOrText).firstOrNull() ?: urlOrText.trim()
        if (url.isEmpty()) return
        val key = keyOf(url)
        synchronized(lock) {
            val current = _entries.value
            val previous = current.firstOrNull { it.key == key }
            val entry = LocationHistoryEntry(url, deviceName, now, (previous?.count ?: 0) + 1, key)
            commit(listOf(entry) + current.filter { it.key != key }, keepDays, now)
        }
    }

    /** Drops what is older than [keepDays]. */
    fun prune(keepDays: Int, now: Long = System.currentTimeMillis()) {
        synchronized(lock) { commit(_entries.value, keepDays, now) }
    }

    fun clear() {
        synchronized(lock) { commit(emptyList(), Int.MAX_VALUE, 0L) }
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
        if (!file.exists()) emptyList() else {
            val array = JSONArray(file.readText())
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
            file.writeText(array.toString())
        } catch (e: Exception) {
            Log.w("LocationHistory", "Couldn't save the history", e)
        }
    }

    companion object {
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val MAX_ENTRIES = 200
    }
}
