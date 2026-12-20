package de.marcely.notifsyncer.share.maps

/** Google Maps: its long links in their various spellings, and its short links. */
object GoogleMapsFormat : MapLinkFormat {

    override val serviceName = "Google Maps"

    private const val OLD_SHORT_PREFIX = "goo.gl/app/maps/"
    private val SHORT_HOSTS = setOf("maps.app.goo.gl", "goo.gl", "g.co")

    private val PLACE_PIN = Regex("""!3d${Coordinates.NUMBER}!4d${Coordinates.NUMBER}""")
    private val ROUTE_STOP = Regex("""!2m2!1d${Coordinates.NUMBER}!2d${Coordinates.NUMBER}""")
    /** In a link's data: the start of a stop, followed by that many entries of its own. */
    private val STOP_BLOCK = Regex("""1m(\d{1,3})""")
    /** The first stop's block of `/data=` that stands for "your location". */
    private val START_IS_HERE = Regex("""!4m\d+!4m\d+!1m1!4e1""")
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
        val written = link.query["daddr"] ?: link.query["destination"]
        var hasStart = false
        val targets: List<Pair<String, GeoPoint?>> = if (written != null) {
            hasStart = isNamedStart(link.query["saddr"] ?: link.query["origin"])
            val via = link.query["waypoints"]?.split('|').orEmpty()
            // Further stops of the old spelling follow as "+to:".
            (via + written.split(" to:")).map { it to null }
        } else {
            val path = stops(link)
            val points = stopPoints(link, path.size)
            // Maps writes a start of "my location" as coordinates, but marks it as such in the data.
            hasStart = isNamedStart(path.firstOrNull()) && !START_IS_HERE.containsMatchIn(link.decoded)
            // The first is the start: whoever drives there starts where they are.
            path.mapIndexed { i, text -> text to points?.get(i) }.drop(1)
        }
        val read = targets.mapNotNull { (text, pin) ->
            val words = text.trim().takeIf { it.isNotEmpty() }
            val point = words?.let(Coordinates::parse)
            when {
                point != null -> MapDestination(point, isRoute = true)
                words != null -> MapDestination(pin, words, isRoute = true)
                else -> null
            }
        }
        return read.lastOrNull()?.copy(via = read.dropLast(1), hasStart = hasStart, travelMode = travelModeOf(link))
    }

    /** The way of travel the link asks for, from its data (`!3e0`) or the old `dirflg` parameter. */
    private fun travelModeOf(link: Link): String? {
        val fromData = Regex("""!3e(\d)""").find(link.decoded)?.groupValues?.get(1)
        return when (fromData ?: link.query["dirflg"]?.lowercase()?.take(1)) {
            "0", "d" -> "driving"
            "1", "b" -> "bicycling"
            "2", "w" -> "walking"
            "3", "r" -> "transit"
            else -> null
        }
    }

    /** A start that is a place, not empty or "your location". */
    private fun isNamedStart(text: String?): Boolean {
        val t = text?.trim().orEmpty()
        return t.isNotEmpty() && !t.equals("Your location", true) && !t.equals("My location", true)
    }

    /** The stops written into a `/maps/dir/from/to/@…/data=…` path; an empty one is "here". */
    private fun stops(link: Link): List<String> =
        link.after("dir").takeWhile { !it.startsWith("@") && !it.startsWith("data=") }.dropLastWhile { it.isEmpty() }

    /**
     * The point of each stop as `/data=` has it, null for one without: a block per stop, which
     * says it as `!2m2!1d<lng>!2d<lat>` or as a place's pin, `!3d<lat>!4d<lng>`. Null as a whole
     * unless there are [count] blocks, as only then is it clear which point belongs to which stop.
     */
    private fun stopPoints(link: Link, count: Int): List<GeoPoint?>? {
        val entries = link.decoded.substringAfter("/data=", "").substringBefore('?').split('!')
        val blocks = ArrayList<String>()
        var at = 0
        while (at < entries.size) {
            val size = STOP_BLOCK.matchEntire(entries[at++])?.groupValues?.get(1)?.toInt() ?: continue
            blocks.add(entries.drop(at).take(size).joinToString("!", prefix = "!"))
            at += size
        }
        if (blocks.size != count) return null
        return blocks.map { block ->
            ROUTE_STOP.find(block)?.destructured?.let { (lng, lat) -> GeoPoint(lat, lng) }
                ?: PLACE_PIN.find(block)?.let(Coordinates::of)
        }
    }

    private fun placeName(link: Link): String? = link.after("place").firstOrNull()
        ?.takeUnless { it.isEmpty() || it.startsWith("@") || it.startsWith("data=") }

    private fun destination(point: GeoPoint?, name: String?, isRoute: Boolean): MapDestination? {
        val words = name?.trim()?.takeIf { it.isNotEmpty() }
        return if (point == null && words == null) null else MapDestination(point, words, isRoute)
    }
}
