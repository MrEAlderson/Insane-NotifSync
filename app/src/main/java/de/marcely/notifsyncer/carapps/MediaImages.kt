package de.marcely.notifsyncer.carapps

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max

/**
 * Pictures for experimental car media: media apps' artwork and icons, from their URIs (content,
 * resources incl. vector drawables, http/https) or bitmaps, scaled down and encoded small.
 *
 * Downloads skip metered networks (the phone's mobile data, e.g. while it's the hotspot) unless
 * [allowMobileData] says otherwise. Everything here blocks: call it off the main thread, except
 * [encode] of small bitmaps.
 */
class MediaImages(
    private val context: Context,
    private val allowMobileData: () -> Boolean
) {

    companion object {
        private const val TAG = "MediaImages"
        private const val MAX_DOWNLOAD_BYTES = 3 * 1024 * 1024
        private const val TIMEOUT_MS = 4_000
    }

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /** The picture behind [uri], at most about [maxPx] on its longest side; null if unavailable. */
    fun fromUri(uri: Uri, maxPx: Int): Bitmap? = try {
        when (uri.scheme?.lowercase()) {
            // Usually vector drawables (tab icons), which can't be decoded as images.
            "android.resource" -> fromResourceUri(uri, maxPx)
                ?: context.contentResolver.openInputStream(uri)?.use { decodeScaled(readLimited(it), maxPx) }
            "content", "file" -> context.contentResolver.openInputStream(uri)?.use { decodeScaled(readLimited(it), maxPx) }
            "http", "https" -> if (canDownload()) download(uri, maxPx) else null
            else -> null
        }
    } catch (e: Exception) {
        Log.d(TAG, "No picture from $uri: ${e.message}")
        null
    }

    /** One of [pkg]'s drawables (e.g. a custom action's icon), drawn at [px] × [px]. */
    fun fromResource(pkg: String, resId: Int, px: Int): Bitmap? = try {
        val resources = context.packageManager.getResourcesForApplication(pkg)
        ResourcesCompat.getDrawable(resources, resId, null)?.let { drawable ->
            val bitmap = createBitmap(px, px)
            drawable.setBounds(0, 0, px, px)
            drawable.draw(Canvas(bitmap))
            bitmap
        }
    } catch (e: Exception) {
        Log.d(TAG, "No drawable $resId of $pkg: ${e.message}")
        null
    }

    /** JPEG, or PNG for pictures with transparency (they'd turn black as JPEG). */
    fun encode(bitmap: Bitmap, maxPx: Int, quality: Int = 80): ByteArray {
        val longest = max(bitmap.width, bitmap.height)
        val scaled = if (longest > maxPx) {
            val f = maxPx.toFloat() / longest
            bitmap.scale((bitmap.width * f).toInt().coerceAtLeast(1), (bitmap.height * f).toInt().coerceAtLeast(1))
        } else bitmap
        val out = ByteArrayOutputStream()
        if (scaled.hasAlpha()) scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
        else scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return out.toByteArray()
    }

    private fun canDownload(): Boolean {
        if (allowMobileData()) return true
        return try { connectivity?.isActiveNetworkMetered == false } catch (_: Exception) { false }
    }

    private fun download(uri: Uri, maxPx: Int): Bitmap? {
        val connection = URL(uri.toString()).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = true
            if (connection.responseCode !in 200..299) null
            else connection.inputStream.use { decodeScaled(readLimited(it), maxPx) }
        } finally {
            connection.disconnect()
        }
    }

    /** android.resource://package/123 or android.resource://package/type/name */
    @SuppressLint("DiscouragedApi")
    private fun fromResourceUri(uri: Uri, px: Int): Bitmap? {
        val pkg = uri.authority ?: return null
        val segments = uri.pathSegments
        val id = when (segments.size) {
            1 -> segments[0].toIntOrNull() ?: 0
            2 -> context.packageManager.getResourcesForApplication(pkg).getIdentifier(segments[1], segments[0], pkg)
            else -> 0
        }
        if (id == 0) return null
        return fromResource(pkg, id, px)
    }

    private fun readLimited(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_DOWNLOAD_BYTES) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun decodeScaled(bytes: ByteArray?, maxPx: Int): Bitmap? {
        if (bytes == null) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
