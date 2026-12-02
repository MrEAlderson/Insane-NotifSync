package de.marcely.notifsyncer.share.maps

import java.net.URLDecoder
import java.net.URLEncoder

/** A web or `geo:` address taken apart, for the [MapLinkFormat]s to look at. */
class Link private constructor(
    val url: String,
    /** "https", "http" or "geo". */
    val scheme: String,
    /** In lower case; empty for `geo:`. */
    val host: String,
    /** The decoded parts of the path; for `geo:` the point before the query. */
    val segments: List<String>,
    /** The decoded query parameters. */
    val query: Map<String, String>,
) {
    val isWeb: Boolean get() = scheme != "geo"

    /** The whole address decoded, for what hides in a path's data. A "+" stays one. */
    val decoded: String get() = decode(url, plusIsSpace = false)

    /** The path segments following [segment]; none if it isn't there. */
    fun after(segment: String): List<String> {
        val at = segments.indexOf(segment)
        return if (at < 0) emptyList() else segments.drop(at + 1)
    }

    companion object {
        fun parse(url: String): Link? {
            if (url.startsWith("geo:", ignoreCase = true)) {
                val rest = url.substring(4)
                return Link(url, "geo", "", listOf(rest.substringBefore('?').substringBefore(';')), parameters(rest))
            }
            val scheme = url.substringBefore("://", "").lowercase()
            if (scheme != "http" && scheme != "https") return null
            val rest = url.substringAfter("://").substringBefore('#')
            val beforeQuery = rest.substringBefore('?')
            return Link(
                url, scheme,
                beforeQuery.substringBefore('/').lowercase(),
                beforeQuery.substringAfter('/', "").split('/').map { decode(it, plusIsSpace = true) },
                parameters(rest),
            )
        }

        private fun parameters(address: String): Map<String, String> =
            address.substringAfter('?', "").split('&').filter { '=' in it }
                .associate { it.substringBefore('=') to decode(it.substringAfter('='), plusIsSpace = true) }

        fun decode(text: String, plusIsSpace: Boolean): String = try {
            URLDecoder.decode(if (plusIsSpace) text else text.replace("+", "%2B"), "UTF-8")
        } catch (_: IllegalArgumentException) {
            text
        }

        fun encode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
    }
}
