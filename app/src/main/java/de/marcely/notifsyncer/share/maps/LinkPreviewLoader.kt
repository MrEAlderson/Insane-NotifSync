package de.marcely.notifsyncer.share.maps

import android.content.Context
import android.location.Geocoder
import android.util.Log
import de.marcely.notifsyncer.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds out where links lead: follows short links, and asks the geocoder about links that only
 * give coordinates. Only done when the user is about to choose, never for messages as they arrive.
 */
object LinkPreviewLoader {

    private const val TAG = "LinkPreview"
    private val cache = ConcurrentHashMap<String, LinkPreview>()

    /** What is known about [url] without looking anything up. */
    fun cached(url: String): LinkPreview? = cache[url]

    suspend fun load(context: Context, url: String): LinkPreview = cache[url] ?: withContext(Dispatchers.IO) {
        val service = MapsLinks.formatOf(url)?.serviceName ?: "Map"
        val resolved = try {
            ShortLinks.follow(url)
        } catch (e: Exception) {
            Log.w(TAG, "Can't follow a short link", e)
            null
        }
        val destination = resolved?.let { MapsLinks.describe(it) }
        val point = destination?.point
        val address = if (point != null && destination.name == null) addressAt(context, point) else null
        // Stops of a route known only by their point are looked up as well.
        val stopAddresses = destination?.via.orEmpty().map { stop ->
            stop.point?.takeIf { stop.name == null }?.let { addressAt(context, it) }
        }
        val preview = LinkPreview.of(
            service, destination, address, stopAddresses,
            LinkWords(
                link = { context.getString(R.string.places_link, it) },
                leadsSomewhere = context.getString(R.string.places_link_text),
                pinned = context.getString(R.string.places_pinned),
                stop = context.getString(R.string.places_stop),
            )
        )
        val stopsKnown = destination?.via.orEmpty().indices.all { i ->
            destination!!.via[i].let { it.name != null || it.point == null } || stopAddresses[i] != null
        }
        // What couldn't be looked up is tried again next time.
        if (destination != null && (destination.name != null || address != null) && stopsKnown) cache[url] = preview
        preview
    }

    private fun addressAt(context: Context, point: GeoPoint): String? = try {
        if (!Geocoder.isPresent()) null else {
            // The blocking variant: this already runs off the main thread.
            @Suppress("DEPRECATION")
            Geocoder(context).getFromLocation(point.lat.toDouble(), point.lng.toDouble(), 1)
                ?.firstOrNull()?.getAddressLine(0)
        }
    } catch (e: Exception) {
        Log.w(TAG, "No address for a point", e)
        null
    }
}
