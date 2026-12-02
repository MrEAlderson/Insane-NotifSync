package de.marcely.notifsyncer.overlay

import de.marcely.notifsyncer.share.maps.GeoUriFormat
import de.marcely.notifsyncer.share.maps.Link
import de.marcely.notifsyncer.share.maps.MapsLinks

/**
 * Addresses as they are read aloud: not spelled out, but named by what they are, a map link
 * also by the place it leads to if its text says so. Nothing is looked up for this.
 */
object SpokenLinks {

    private val ADDRESS = Regex("""(?:https?://|\bwww\.|\bgeo:(?=-?\d))[^\s<>"]+""", RegexOption.IGNORE_CASE)

    /** [text] with every address in it replaced by words in [language] ("en", "de", "fr", "es"). */
    fun shorten(text: String, language: String): String = ADDRESS.replace(text) { match ->
        val written = MapsLinks.trimmed(match.value)
        // The punctuation of the sentence around it stays.
        words(written, language) + match.value.substring(written.length)
    }

    /** [text] cut into its own words (false) and the names of its addresses in [language] (true). */
    fun split(text: String, language: String): List<Pair<String, Boolean>> {
        val pieces = mutableListOf<Pair<String, Boolean>>()
        var copied = 0
        for (match in ADDRESS.findAll(text)) {
            val written = MapsLinks.trimmed(match.value)
            pieces += text.substring(copied, match.range.first) to false
            pieces += words(written, language) to true
            copied = match.range.first + written.length
        }
        pieces += text.substring(copied) to false
        return pieces.filter { it.first.isNotBlank() }
    }

    private fun words(written: String, language: String): String {
        val address = if (written.startsWith("www.", ignoreCase = true)) "https://$written" else written
        val url = MapsLinks.normalize(address)
        val format = MapsLinks.formatOf(url)
        if (format == null) {
            val host = Link.parse(url)?.host.orEmpty().substringAfterLast('@').substringBefore(':').removePrefix("www.")
            if (host.isEmpty()) return phrase(language, "a link", "ein Link", "un lien", "un enlace")
            return phrase(language, "a link to $host", "ein Link zu $host", "un lien vers $host", "un enlace a $host")
        }
        // "Main Street 1, 12345 Town, Country": the first part is enough to listen to.
        val place = MapsLinks.describe(url)?.name?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() }
        if (format == GeoUriFormat) {
            val location = phrase(language, "a location", "ein Standort", "une position", "una ubicación")
            return if (place == null) location else "$location: $place"
        }
        val service = format.serviceName
        return if (place == null) {
            phrase(language, "a $service link", "ein $service Link", "un lien $service", "un enlace de $service")
        } else {
            phrase(
                language,
                "a $service link to $place", "ein $service Link zu $place",
                "un lien $service vers $place", "un enlace de $service a $place"
            )
        }
    }

    private fun phrase(language: String, english: String, german: String, french: String, spanish: String) =
        when (language) {
            "de" -> german
            "fr" -> french
            "es" -> spanish
            else -> english
        }
}
