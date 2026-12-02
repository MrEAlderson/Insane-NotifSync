package de.marcely.notifsyncer.share.maps

/** `geo:` addresses, which every maps app understands. */
object GeoUriFormat : MapLinkFormat {

    override val serviceName = "Location"

    private val LABELLED = Regex("""^([^(]+)\((.*)\)\s*$""")

    override fun handles(link: Link): Boolean = !link.isWeb && read(link) != null

    override fun read(link: Link): MapDestination? {
        // 0,0 stands for "no point, see the query".
        val point = Coordinates.parse(link.segments.first())?.takeUnless { it.lat.toDouble() == 0.0 && it.lng.toDouble() == 0.0 }
        val query = link.query["q"]?.trim()?.takeIf { it.isNotEmpty() } ?: return point?.let { MapDestination(it) }
        val labelled = LABELLED.matchEntire(query)
        val queried = Coordinates.parse(labelled?.groupValues?.get(1) ?: query)
        return when {
            queried != null -> MapDestination(queried, labelled?.groupValues?.get(2))
            else -> MapDestination(point, query)
        }
    }
}
