package de.marcely.notifsyncer.update

import de.marcely.notifsyncer.BuildConfig
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A published release that carries an APK for this device. */
data class AppRelease(
    /** Version without the leading "v", e.g. "1.2". */
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    /** Lowercase hex, if GitHub reports one. */
    val apkSha256: String? = null
)

/** Reads the latest release from GitHub. Drafts and pre-releases are never offered. */
object UpdateChecker {
    private const val LATEST_RELEASE_URL = "https://api.github.com/repos/MrEAlderson/Insane-NotifSync/releases/latest"
    private const val TIMEOUT_MS = 10_000

    /** Blocking. Null if there is no release with a fitting APK; throws if GitHub can't be asked. */
    fun fetchLatest(): AppRelease? {
        val connection = URL(LATEST_RELEASE_URL).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "InsaneNotifSync")
            return when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_OK ->
                    parse(connection.inputStream.bufferedReader().use { it.readText() }, BuildConfig.FLAVOR)
                // Nothing published yet.
                HttpURLConnection.HTTP_NOT_FOUND -> null
                else -> throw IOException("GitHub answered with HTTP $code")
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * A release has one APK per [variant] ("arm", "arm64", "x86"; the flavors in app/build.gradle.kts),
     * named "...-<variant>.apk" by the build workflow. Only the installed variant is offered: another
     * one may not run on this device.
     */
    internal fun parse(json: String, variant: String): AppRelease? {
        val release = JSONObject(json)
        val assets = release.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length())
            .map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith("-$variant.apk", ignoreCase = true) }
            ?: return null
        val url = apk.optString("browser_download_url")
        if (!url.startsWith("https://")) return null
        return AppRelease(
            version = release.getString("tag_name").removePrefix("v"),
            notes = tidyNotes(release.optString("body").takeUnless { release.isNull("body") }.orEmpty()),
            apkUrl = url,
            apkSize = apk.optLong("size"),
            apkSha256 = apk.optString("digest")
                .takeIf { it.startsWith("sha256:") }
                ?.removePrefix("sha256:")
                ?.lowercase()
        )
    }

    /** True if [candidate] is a higher version than [current] ("1.10" > "1.9", "1.0.0" == "1.0"). */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = numbers(candidate) ?: return false
        val b = numbers(current) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val difference = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (difference != 0) return difference > 0
        }
        return false
    }

    private fun numbers(version: String): List<Int>? {
        val core = version.trim().removePrefix("v").substringBefore('-')
        return core.split('.').map { it.toIntOrNull() ?: return null }
    }

    /**
     * The release notes are Markdown (see the build workflow); the dialog shows plain text. Without
     * the "Download" section: the app picks the right APK by itself.
     */
    internal fun tidyNotes(markdown: String): String {
        var isDownloadSection = false
        return markdown.lineSequence()
            .map { it.trim() }
            .filterNot { line ->
                if (line.startsWith("#")) isDownloadSection = line.trimStart('#').trim().equals("Download", ignoreCase = true)
                isDownloadSection || line.startsWith("**Full Changelog**")
            }
            .map { line ->
                line.replace(Regex("^#+\\s*"), "")
                    .replace(Regex("^[*-]\\s+"), "• ")
                    .replace(Regex("\\s*\\([0-9a-f]{7,40}\\)$"), "")
                    .replace("**", "")
            }
            .joinToString("\n")
            .trim()
    }
}
