package de.marcely.notifsyncer.share.maps

/** Google Maps: its long links in their various spellings, and its short links. */
object GoogleMapsFormat : MapLinkFormat {

    override val serviceName = "Google Maps"

    private const val OLD_SHORT_PREFIX = "goo.gl/app/maps/"
    private val SHORT_HOSTS = setOf("maps.app.goo.gl", "goo.gl", "g.co")

    private val PLACE_PIN = Regex("""!3d${Coordinates.NUMBER}!4d${Coordinates.NUMBER}""")
    private val ROUTE_STOP = Regex("""!2m2!1d${Coordinates.NUMBER}!2d${Coordinates.NUMBER}""")
    private val HOST = Regex("""(?:www\.|maps\.)?google(?:\.[a-z]{2,3}){1,2}""")

    override fun handles(link: Link): Boolean = when {
        !link.isWeb -> false
        link.host == "maps.app.goo.gl" -> true
        link.host == "goo.gl" -> link.segments.firstOrNull() == "maps" || link.segments.take(2) == listOf("app", "maps")
        link.host == "g.co" -> link.segments.firstOrNull() == "maps"
        HOST.matches(link.host) -> link.host.startsWith("maps.") || link.segments.firstOrNull() == "maps"
        else -> false
    }

    /**
     * `goo.gl/app/maps/…` is the old spelling of `maps.app.goo.gl/…`. Google only forwards it to
     * mobile browsers (others get an error), and the Maps app doesn't claim it.
     */
    override fun normalize(url: String): String {
        val rest = url.substringAfter("://", "")
        if (!rest.startsWith(OLD_SHORT_PREFIX, ignoreCase = true)) return url
        return "https://maps.app.goo.gl/" + rest.substring(OLD_SHORT_PREFIX.length)
    }

    override fun isShortLink(link: Link): Boolean = link.host in SHORT_HOSTS

    override fun read(link: Link): MapDestination? {
        if (isShortLink(link)) return null
        if ("dir" in link.segments || "daddr" in link.query) return readRoute(link)

        val point = PLACE_PIN.find(link.decoded)?.let(Coordinates::of) ?: Coordinates.inQuery(link)
        ?: Coordinates.inViewport(link)
        val name = placeName(link)
            ?: link.after("search").firstOrNull()?.takeUnless { it.isEmpty() || it.startsWith("@") }
            ?: link.query["query"] ?: link.query["q"]
        // A "name" that is just the coordinates says nothing more than the point does.
        val written = name?.let(Coordinates::parse)
        return destination(point ?: written, name.takeIf { written == null }, isRoute = false)
    }

    private fun readRoute(link: Link): MapDestination? {
        val target = (link.query["daddr"] ?: link.query["destination"] ?: stops(link).lastOrNull())
            // Further stops of the old spelling follow as "+to:".
            ?.substringAfterLast(" to:")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        Coordinates.parse(target)?.let { return MapDestination(it, isRoute = true) }
        // The `@…` of a route is the middle of the map shown, somewhere along the way: never taken.
        val points = ROUTE_STOP.findAll(link.decoded).toList()
        // Only when every stop has a point is it clear that the last one belongs to the target.
        val point = points.lastOrNull()?.takeIf { points.size == stops(link).size }?.let {
            val (lng, lat) = it.destructured
            GeoPoint(lat, lng)
        }
        return MapDestination(point, target, isRoute = true)
    }

    /** The stops written into a `/maps/dir/from/to/@…/data=…` path; an empty one is "here". */
    private fun stops(link: Link): List<String> =
        link.after("dir").takeWhile { !it.startsWith("@") && !it.startsWith("data=") }.dropLastWhile { it.isEmpty() }

    private fun placeName(link: Link): String? = link.after("place").firstOrNull()
        ?.takeUnless { it.isEmpty() || it.startsWith("@") || it.startsWith("data=") }

    private fun destination(point: GeoPoint?, name: String?, isRoute: Boolean): MapDestination? {
        val words = name?.trim()?.takeIf { it.isNotEmpty() }
        return if (point == null && words == null) null else MapDestination(point, words, isRoute)
    }
}
