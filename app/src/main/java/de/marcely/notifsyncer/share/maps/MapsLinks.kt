package de.marcely.notifsyncer.share.maps

/** What can be read out of map links, whichever service they are from. */
object MapsLinks {

    /** The supported services. A new one is added here. */
    val formats: List<MapLinkFormat> = listOf(GeoUriFormat, GoogleMapsFormat)

    private val ADDRESS = Regex("""(?:https?://|\bgeo:(?=-?\d))[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private const val TRAILING = ".,;:!?)]}'\"…»”’"

    /** The map links written in [text], normalized, in their order and each once. */
    fun findIn(text: String): List<String> = ADDRESS.findAll(text)
        .map { normalize(trimmed(it.value)) }
        .filter { formatOf(it) != null }
        .distinct()
        .toList()

    /** Without the punctuation of the sentence around it; a closing bracket of its own stays. */
    internal fun trimmed(address: String): String {
        var end = address.length
        while (end > 0 && address[end - 1] in TRAILING) {
            val kept = address.substring(0, end)
            if (kept.endsWith(')') && kept.count { it == '(' } >= kept.count { it == ')' }) break
            end--
        }
        return address.substring(0, end)
    }

    /** The service [url] is a map link of; null if none. */
    fun formatOf(url: String): MapLinkFormat? {
        val link = Link.parse(url) ?: return null
        return formats.firstOrNull { it.handles(link) }
    }

    fun normalize(url: String): String = formats.fold(url) { current, format -> format.normalize(current) }

    /** Whether [url] has to be followed over the network to see where it leads. */
    fun isShortLink(url: String): Boolean {
        val link = Link.parse(url) ?: return false
        return formats.any { it.isShortLink(link) }
    }

    /** Where [url] leads, as far as its text says. */
    fun describe(url: String): MapDestination? {
        val link = Link.parse(url) ?: return null
        return formats.firstOrNull { it.handles(link) }?.read(link)
    }

    /**
     * [url] as a route from the current location, if it is a route that starts somewhere else;
     * null if it is none or already starts here.
     */
    fun routeFromHere(url: String): String? {
        val destination = describe(url)?.takeIf { it.isRoute && it.hasStart } ?: return null
        return destination.toRouteFromHere()
    }

    /**
     * The `geo:` address of the one point the web link [url] means; null if it names none or
     * leads there past other stops, in which case the link itself says more than we could.
     */
    fun pointOf(url: String): String? {
        val link = Link.parse(url)?.takeIf { it.isWeb } ?: return null
        val format = formats.firstOrNull { it.handles(link) }
        // Links of services we don't know often carry their point in the usual places.
        val destination = if (format != null) format.read(link) else
            (Coordinates.inQuery(link) ?: Coordinates.inViewport(link))?.let { MapDestination(it) }
        return destination?.takeIf { it.point != null && it.via.isEmpty() }?.toGeoUri()
    }

    /**
     * Where [url] leads, as a `geo:` address: a point if it has one, else the words it searches
     * for. A route with stops on the way is a `google.navigation:` address. Null if it is no
     * destination.
     */
    fun destinationOf(url: String): String? {
        if (url.startsWith("geo:", ignoreCase = true)) return url
        return pointOf(url) ?: describe(url)?.toAddress()
    }
}
