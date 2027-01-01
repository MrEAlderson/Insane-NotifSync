package de.marcely.notifsyncer.share.maps

/** Our own words in a [LinkPreview], for what has no name; English unless told otherwise. */
class LinkWords(
    val link: (service: String) -> String = { "$it link" },
    val leadsSomewhere: String = "Opens to show where it leads",
    val pinned: String = "Pinned location",
    val stop: String = "Stop",
)

/** Where a link leads, in words, for choosing between links. */
data class LinkPreview(
    /** The place, or a stand-in if its name isn't known. */
    val title: String,
    /** The rest of its address, its coordinates, or why nothing more is known; may be empty. */
    val detail: String,
    val isRoute: Boolean = false,
    /** The places a route passes on its way, in their order (without the destination itself). */
    val stops: List<String> = emptyList(),
) {
    companion object {
        /**
         * The words for [destination]. [address] is what the device's geocoder says is at its
         * point, if it was asked and knows.
         */
        fun of(
            serviceName: String,
            destination: MapDestination?,
            address: String? = null,
            /** The geocoder's address for each of the destination's stops, null where unknown. */
            stopAddresses: List<String?> = emptyList(),
            words: LinkWords = LinkWords()
        ): LinkPreview {
            if (destination == null) return LinkPreview(words.link(serviceName), words.leadsSomewhere)
            val written = destination.name?.takeIf { it.isNotBlank() } ?: address?.takeIf { it.isNotBlank() }
            val point = destination.point?.let { "${short(it.lat)}, ${short(it.lng)}" }
            val stops = destination.via.mapIndexed { i, stop -> stopLabel(stop, stopAddresses.getOrNull(i), words) }
            if (written == null) return LinkPreview(words.pinned, point.orEmpty(), destination.isRoute, stops)
            // "Main Street 1, 12345 Town, Country": the first part is what one looks for.
            val title = written.substringBefore(',').trim()
            val rest = written.substringAfter(',', "").trim()
            return LinkPreview(title, rest.ifEmpty { address?.takeIf { it != written }.orEmpty() }, destination.isRoute, stops)
        }

        /** A stop as a short name: the place's name, else the first part of its address, else its point. */
        private fun stopLabel(stop: MapDestination, address: String?, words: LinkWords): String {
            val text = stop.name?.takeIf { it.isNotBlank() } ?: address?.takeIf { it.isNotBlank() }
            if (text != null) return text.substringBefore(',').trim()
            return stop.point?.let { "${short(it.lat)}, ${short(it.lng)}" } ?: words.stop
        }

        private fun short(coordinate: String) =
            coordinate.toDoubleOrNull()?.let { String.format(java.util.Locale.US, "%.5f", it) } ?: coordinate
    }
}
