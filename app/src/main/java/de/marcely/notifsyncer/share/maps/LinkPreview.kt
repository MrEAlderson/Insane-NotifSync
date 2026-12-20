package de.marcely.notifsyncer.share.maps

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
            stopAddresses: List<String?> = emptyList()
        ): LinkPreview {
            if (destination == null) return LinkPreview("$serviceName link", "Opens to show where it leads")
            val written = destination.name?.takeIf { it.isNotBlank() } ?: address?.takeIf { it.isNotBlank() }
            val point = destination.point?.let { "${short(it.lat)}, ${short(it.lng)}" }
            val stops = destination.via.mapIndexed { i, stop -> stopLabel(stop, stopAddresses.getOrNull(i)) }
            if (written == null) return LinkPreview("Pinned location", point.orEmpty(), destination.isRoute, stops)
            // "Main Street 1, 12345 Town, Country": the first part is what one looks for.
            val title = written.substringBefore(',').trim()
            val rest = written.substringAfter(',', "").trim()
            return LinkPreview(title, rest.ifEmpty { address?.takeIf { it != written }.orEmpty() }, destination.isRoute, stops)
        }

        /** A stop as a short name: the place's name, else the first part of its address, else its point. */
        private fun stopLabel(stop: MapDestination, address: String?): String {
            val text = stop.name?.takeIf { it.isNotBlank() } ?: address?.takeIf { it.isNotBlank() }
            if (text != null) return text.substringBefore(',').trim()
            return stop.point?.let { "${short(it.lat)}, ${short(it.lng)}" } ?: "Stop"
        }

        private fun short(coordinate: String) =
            coordinate.toDoubleOrNull()?.let { String.format(java.util.Locale.US, "%.5f", it) } ?: coordinate
    }
}
