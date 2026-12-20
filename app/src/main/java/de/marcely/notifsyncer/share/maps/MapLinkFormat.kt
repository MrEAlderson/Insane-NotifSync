package de.marcely.notifsyncer.share.maps

/**
 * The links of one maps app or service. To support another one, implement this and add it to
 * [MapsLinks.formats]; sharing destinations and the notification overlay's "Navigate" button
 * then know its links.
 *
 * Free of Android classes, so that plain unit tests cover the formats.
 */
interface MapLinkFormat {

    /** The service, as shown to the user ("Google Maps"). */
    val serviceName: String

    /** Whether [link] is a map link of this service. */
    fun handles(link: Link): Boolean

    /** Another spelling of [url] that apps and servers understand better, else [url] itself. */
    fun normalize(url: String): String = url

    /** Whether [link] only forwards to the real one, which has to be asked for over the network. */
    fun isShortLink(link: Link): Boolean = false

    /** Where [link] leads, as far as its text says; null if it doesn't. */
    fun read(link: Link): MapDestination?
}

/** A coordinate, written as the link had it. */
data class GeoPoint(val lat: String, val lng: String)

/** Where a link leads: a [point], a [name] (or words to search for), or both. */
data class MapDestination(
    val point: GeoPoint? = null,
    val name: String? = null,
    /** The link asks for the way there, not just for the place. */
    val isRoute: Boolean = false,
    /** The stops of a route to pass before this one, in their order. */
    val via: List<MapDestination> = emptyList(),
    /** The link names a start other than "here" for the route. */
    val hasStart: Boolean = false,
    /** "driving", "walking", "bicycling" or "transit" as the link asks for; null if it doesn't say. */
    val travelMode: String? = null,
) {
    /**
     * The route as a Google Maps link without a start, which Maps takes as the current location
     * (Maps only offers to begin guidance from there). Null if a stop can't be written down.
     */
    fun toRouteFromHere(): String? {
        val target = asNamedStop() ?: return null
        val stops = via.map { it.asNamedStop() ?: return null }
        return "https://www.google.com/maps/dir/?api=1&travelmode=${travelMode ?: "driving"}&destination=$target" +
            if (stops.isEmpty()) "" else "&waypoints=" + stops.joinToString("%7C")
    }

    /**
     * The address to hand to a navigation app: `geo:`, or with stops on the way, which that
     * can't hold, `google.navigation:`. Null if there is nothing to put into one.
     */
    fun toAddress(): String? {
        if (via.isEmpty()) return toGeoUri()
        val target = asStop() ?: return null
        val stops = via.mapNotNull { it.asStop() }
        return "google.navigation:q=$target&waypoints=" + stops.joinToString("%7C")
    }

    /**
     * A stop as the link wrote it: by its name if it has one ("Bremen" stays a city, where its
     * coordinates would be shown as some random spot there), else by its point.
     */
    private fun asNamedStop(): String? =
        name?.trim()?.takeIf { it.isNotEmpty() }?.let(Link::encode) ?: asStop()

    private fun asStop(): String? = point?.let { "${it.lat},${it.lng}" }
        ?: name?.trim()?.takeIf { it.isNotEmpty() }?.let(Link::encode)

    /** As a `geo:` address of this stop alone; null if there is nothing to put into one. */
    fun toGeoUri(): String? {
        val words = name?.trim()?.takeIf { it.isNotEmpty() }
        if (point == null) return words?.let { "geo:0,0?q=" + Link.encode(it) }
        val at = "${point.lat},${point.lng}"
        val label = words?.let { "(" + Link.encode(it) + ")" }.orEmpty()
        return "geo:$at?q=$at$label"
    }
}
