package de.marcely.notifsyncer.network.notification

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.util.Log
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.scale
import de.marcely.notifsyncer.sync.MemoryImageProvider
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Pictures in notifications: the big picture of BigPictureStyle and the images / stickers attached
 * to chat messages (MessagingStyle). They are shrunk and sent along as WebP bytes, since the other
 * device can't read the source app's content URIs, and restored there for the mirrored
 * notification and the overlay.
 */
object NotificationImages {
    private const val TAG = "NotificationImages"

    /** Extras key of a chat message bundle that carries the message's image as WebP bytes. */
    const val MESSAGE_IMAGE_KEY = "de.marcely.notifsyncer.MSG_IMAGE"

    /** BigPictureStyle's picture: a Bitmap, and since Android 12 alternatively an Icon. */
    const val EXTRA_PICTURE_ICON = "android.pictureIcon"
    val PICTURE_KEYS = setOf(Notification.EXTRA_PICTURE, EXTRA_PICTURE_ICON)

    /** MessagingStyle message bundle keys (see Notification.MessagingStyle.Message). */
    private const val KEY_DATA_URI = "uri"
    private const val KEY_DATA_MIME_TYPE = "type"

    /** Longest side of a sent picture. Enough for a card or an expanded notification. */
    private const val MAX_SIDE_PX = 720
    /** A picture larger than this after encoding isn't sent. */
    private const val MAX_BYTES = 300 * 1024
    /**
     * Images per message list. Messaging notifications repeat their recent history on every
     * update, so only the latest images are sent each time.
     */
    private const val MAX_MESSAGE_IMAGES = 3

    /** Encoded images by source URI, so a repeated message history isn't decoded again. */
    private val encodedByUri = object : LruCache<String, ByteArray>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }

    fun isImageMime(mime: String?): Boolean = mime?.startsWith("image/") == true

    /** Stickers come as (often animated) WebP; photos as JPEG or PNG. */
    fun isStickerMime(mime: String?): Boolean = mime == "image/webp"

    // ---- Sending ---------------------------------------------------------------------------------

    /** The big picture as WebP bytes, or null if it can't be read or is too large. */
    fun encodePicture(context: Context, value: Any?): ByteArray? = try {
        val bitmap = when (value) {
            is Bitmap -> value
            is Icon -> value.loadDrawable(context)?.let { d ->
                val w = d.intrinsicWidth.takeIf { it > 0 } ?: MAX_SIDE_PX
                val h = d.intrinsicHeight.takeIf { it > 0 } ?: MAX_SIDE_PX
                val scale = minOf(1f, MAX_SIDE_PX.toFloat() / max(w, h))
                d.toBitmap((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            }
            else -> null
        }
        bitmap?.let { encode(it) }
    } catch (e: Exception) {
        Log.w(TAG, "Failed to encode picture", e)
        null
    }

    /**
     * [messages] (EXTRA_MESSAGES) with the image bytes added to the latest image messages. The
     * originals are left untouched; changed messages are copies.
     */
    fun withMessageImages(context: Context, messages: Array<*>): Array<Any?> {
        val imageMessages = messages.filterIsInstance<Bundle>().filter { isImageMessage(it) }.takeLast(MAX_MESSAGE_IMAGES)
        if (imageMessages.isEmpty()) return arrayOf(*messages)
        return Array(messages.size) { i ->
            val msg = messages[i]
            // Identity: the same bundle object, not an equal one.
            if (msg is Bundle && imageMessages.any { it === msg }) {
                val bytes = loadMessageImage(context, msg)
                if (bytes != null) Bundle(msg).apply { putByteArray(MESSAGE_IMAGE_KEY, bytes) } else msg
            } else msg
        }
    }

    private fun isImageMessage(bundle: Bundle): Boolean =
        isImageMime(bundle.getString(KEY_DATA_MIME_TYPE)) && dataUri(bundle) != null

    @Suppress("DEPRECATION")
    private fun dataUri(bundle: Bundle): Uri? = try {
        bundle.getParcelable(KEY_DATA_URI) as? Uri
    } catch (_: Exception) {
        null
    }

    /** The message's image, read through the source app's content URI (null if not readable). */
    fun loadMessageImage(context: Context, message: Bundle): ByteArray? =
        dataUri(message)?.let { loadImage(context, it) }

    /**
     * The image behind [uri] decoded for display, at no more than about [maxSide] pixels on the
     * longer side. Straight from the source (no WebP round trip), so it shows quickly.
     */
    fun decodeForDisplay(context: Context, uri: Uri, maxSide: Int): Bitmap? = try {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            null
        } else {
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
            resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        }
    } catch (e: Exception) {
        Log.d(TAG, "Couldn't show message image $uri: ${e.message}")
        null
    }

    /** The image behind [uri] as shrunk WebP bytes (cached), or null if it can't be read. */
    fun loadImage(context: Context, uri: Uri): ByteArray? {
        val cacheKey = uri.toString()
        encodedByUri.get(cacheKey)?.let { return it }
        return try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE_PX) sample *= 2
            val bitmap = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
            encode(bitmap)?.also { encodedByUri.put(cacheKey, it) }
        } catch (e: SecurityException) {
            Log.d(TAG, "No access to message image $uri")
            null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read message image $uri", e)
            null
        }
    }

    private fun encode(source: Bitmap): ByteArray? {
        val scale = minOf(1f, MAX_SIDE_PX.toFloat() / max(source.width, source.height))
        val bitmap = if (scale < 1f) source.scale((source.width * scale).toInt().coerceAtLeast(1), (source.height * scale).toInt().coerceAtLeast(1)) else source
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY
        else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        val bytes = ByteArrayOutputStream().use { out ->
            bitmap.compress(format, 80, out)
            out.toByteArray()
        }
        if (bitmap !== source) bitmap.recycle()
        return bytes.takeIf { it.size <= MAX_BYTES }
    }

    // ---- Receiving -------------------------------------------------------------------------------

    /** The big picture of received [extras] (bytes from a peer, or a local Bitmap / Icon). */
    @Suppress("DEPRECATION")
    fun pictureBytes(context: Context, extras: Bundle): ByteArray? {
        for (key in PICTURE_KEYS) {
            when (val value = extras.get(key)) {
                is ByteArray -> return value
                is Bitmap, is Icon -> return encodePicture(context, value)
            }
        }
        return null
    }

    /**
     * Turns received [extras] back into what Android expects for the mirrored notification: the
     * big picture as a Bitmap, the messages as a Parcelable array, and message images served by
     * [MemoryImageProvider] (readable by the system UI).
     */
    @Suppress("DEPRECATION")
    fun restoreForMirror(context: Context, extras: Bundle) {
        (extras.get(Notification.EXTRA_PICTURE) as? ByteArray)?.let { bytes ->
            decode(bytes)?.let { extras.putParcelable(Notification.EXTRA_PICTURE, it) } ?: extras.remove(Notification.EXTRA_PICTURE)
        }
        (extras.get(EXTRA_PICTURE_ICON) as? ByteArray)?.let { bytes ->
            val bitmap = decode(bytes)
            if (bitmap != null) {
                extras.putParcelable(EXTRA_PICTURE_ICON, Icon.createWithBitmap(bitmap))
                if (!extras.containsKey(Notification.EXTRA_PICTURE)) extras.putParcelable(Notification.EXTRA_PICTURE, bitmap)
            } else {
                extras.remove(EXTRA_PICTURE_ICON)
            }
        }

        for (key in listOf(Notification.EXTRA_MESSAGES, Notification.EXTRA_HISTORIC_MESSAGES)) {
            val messages: List<Bundle> = when (val value = extras.get(key)) {
                is Array<*> -> value.filterIsInstance<Bundle>()
                is List<*> -> value.filterIsInstance<Bundle>()
                else -> continue
            }
            val restored = messages.map { msg ->
                val copy = Bundle(msg)
                // The source app's URI (sent as text) means nothing here.
                if (copy.get(KEY_DATA_URI) !is Uri) copy.remove(KEY_DATA_URI)
                val bytes = copy.getByteArray(MESSAGE_IMAGE_KEY)
                copy.remove(MESSAGE_IMAGE_KEY)
                if (bytes != null) {
                    val uri = MemoryImageProvider.addAndGetUri(context, bytes)
                    try {
                        context.grantUriPermission(SYSTEM_UI_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: Exception) {}
                    copy.putParcelable(KEY_DATA_URI, uri)
                    if (!isImageMime(copy.getString(KEY_DATA_MIME_TYPE))) copy.putString(KEY_DATA_MIME_TYPE, "image/webp")
                } else {
                    // Without its data an image message is shown by its text only.
                    copy.remove(KEY_DATA_MIME_TYPE)
                }
                copy
            }
            extras.putParcelableArray(key, restored.toTypedArray<Parcelable>())
        }
    }

    fun decode(bytes: ByteArray): Bitmap? = try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) {
        null
    }

    private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
}
