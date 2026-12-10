package de.marcely.notifsyncer.share.maps

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Follows short map links to the link they stand for. */
object ShortLinks {

    private const val MAX_HOPS = 6
    private const val TIMEOUT_MS = 5000
    // Short links (Firebase Dynamic Links) forward a desktop browser straight to the long link.
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64)"

    /** Where [url] ends up; [url] itself if it is no short link. Blocks, and throws if it can't be followed. */
    fun follow(url: String): String {
        var current = url
        var hops = 0
        while (hops++ < MAX_HOPS && MapsLinks.isShortLink(current)) {
            val connection = URL(current).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.setRequestProperty("User-Agent", USER_AGENT)
                val code = connection.responseCode
                val location = connection.getHeaderField("Location")
                if (code !in 300..399 || location == null) throw IOException("Short link not forwarded: HTTP $code")
                current = URL(URL(current), location).toString()
            } finally {
                connection.disconnect()
            }
        }
        return current
    }
}
