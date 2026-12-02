package de.marcely.notifsyncer.share.maps

/** Where a link leads, in words, for choosing between links. */
data class LinkPreview(
    /** The place, or a stand-in if its name isn't known. */
    val title: String,
    /** The rest of its address, its coordinates, or why nothing more is known; may be empty. */
    val detail: String,
    val isRoute: Boolean = false,
) {
    companion object {
        /**
         * The words for [destination]. [address] is what the device's geocoder says is at its
         * point, if it was asked and knows.
         */
        fun of(serviceName: String, destination: MapDestination?, address: String? = null): LinkPreview {
            if (destination == null) return LinkPreview("$serviceName link", "Opens to show where it leads")
            val written = destination.name?.takeIf { it.isNotBlank() } ?: address?.takeIf { it.isNotBlank() }
            val point = destination.point?.let { "${short(it.lat)}, ${short(it.lng)}" }
            if (written == null) return LinkPreview("Pinned location", point.orEmpty(), destination.isRoute)
            // "Main Street 1, 12345 Town, Country": the first part is what one looks for.
            val title = written.substringBefore(',').trim()
            val rest = written.substringAfter(',', "").trim()
            return LinkPreview(title, rest.ifEmpty { address?.takeIf { it != written }.orEmpty() }, destination.isRoute)
        }

        private fun short(coordinate: String) =
            coordinate.toDoubleOrNull()?.let { String.format(java.util.Locale.US, "%.5f", it) } ?: coordinate
    }
}
