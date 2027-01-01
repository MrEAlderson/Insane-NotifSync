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

    /** [text] with every address in it replaced by words in [language], one that [SpeechPlan] has phrases for. */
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
        val phrases = PHRASES[language] ?: PHRASES.getValue("en")
        if (format == null) {
            val host = Link.parse(url)?.host.orEmpty().substringAfterLast('@').substringBefore(':').removePrefix("www.")
            return if (host.isEmpty()) phrases.link else phrases.linkTo.format(host)
        }
        // "Main Street 1, 12345 Town, Country": the first part is enough to listen to.
        val place = MapsLinks.describe(url)?.name?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() }
        if (format == GeoUriFormat) return if (place == null) phrases.location else "${phrases.location}: $place"
        return if (place == null) phrases.serviceLink.format(format.serviceName)
        else phrases.serviceLinkTo.format(format.serviceName, place)
    }

    private class Phrases(
        val link: String,
        /** %s: the site. */
        val linkTo: String,
        val location: String,
        /** %s: the service, "Google Maps". */
        val serviceLink: String,
        /** %1$s: the service, %2$s: the place. */
        val serviceLinkTo: String,
    )

    private val PHRASES = mapOf(
        "en" to Phrases("a link", "a link to %s", "a location", "a %s link", "a %1\$s link to %2\$s"),
        "de" to Phrases("ein Link", "ein Link zu %s", "ein Standort", "ein %s Link", "ein %1\$s Link zu %2\$s"),
        "fr" to Phrases("un lien", "un lien vers %s", "une position", "un lien %s", "un lien %1\$s vers %2\$s"),
        "es" to Phrases("un enlace", "un enlace a %s", "una ubicación", "un enlace de %s", "un enlace de %1\$s a %2\$s"),
        "it" to Phrases("un link", "un link a %s", "una posizione", "un link di %s", "un link di %1\$s a %2\$s"),
        "ru" to Phrases("ссылка", "ссылка на %s", "местоположение", "ссылка %s", "ссылка %1\$s на %2\$s"),
        "uk" to Phrases("посилання", "посилання на %s", "місцезнаходження", "посилання %s", "посилання %1\$s на %2\$s"),
        "pl" to Phrases("link", "link do %s", "lokalizacja", "link %s", "link %1\$s do %2\$s"),
        "tr" to Phrases("bir bağlantı", "%s bağlantısı", "bir konum", "bir %s bağlantısı", "%2\$s için bir %1\$s bağlantısı"),
        "ko" to Phrases("링크", "%s 링크", "위치", "%s 링크", "%2\$s %1\$s 링크"),
        "vi" to Phrases("một liên kết", "một liên kết đến %s", "một vị trí", "một liên kết %s", "một liên kết %1\$s đến %2\$s"),
    )
}
