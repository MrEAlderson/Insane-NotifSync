package de.marcely.notifsyncer.share.maps

/** Finding coordinates in links, however the service wraps them. */
object Coordinates {

    const val NUMBER = """(-?\d{1,3}(?:\.\d+)?)"""

    private const val DECIMAL = """(-?\d{1,3}\.\d+)"""
    private val ALONE = Regex("""^\s*$NUMBER\s*,[\s+]*$NUMBER\s*$""")
    private val IN_QUERY = Regex("""[?&](?:q|query|destination|ll)=$DECIMAL,$DECIMAL""")
    private val IN_VIEWPORT = Regex("""@$DECIMAL,$DECIMAL""")

    /** [text] if it is nothing but "lat,lng". */
    fun parse(text: String): GeoPoint? = ALONE.matchEntire(text)?.let(::of)

    /** A point given as a parameter (`?q=lat,lng`, `?ll=…`). */
    fun inQuery(link: Link): GeoPoint? = IN_QUERY.find(link.decoded)?.let(::of)

    /** The middle of the map shown (`@lat,lng`). */
    fun inViewport(link: Link): GeoPoint? = IN_VIEWPORT.find(link.decoded)?.let(::of)

    /** The first two groups of [match], as latitude and longitude. */
    fun of(match: MatchResult): GeoPoint = GeoPoint(match.groupValues[1], match.groupValues[2])
}
