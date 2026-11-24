package de.marcely.notifsyncer.sync

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.util.lruCache
import java.io.FileOutputStream
import java.io.IOException

class MemoryImageProvider : ContentProvider() {
    companion object {
        private const val AUTHORITY_SUFFIX = ".imageprovider"
        /** Budget in bytes: a count limit alone could pin 50 multi-MB picture attachments. */
        private const val MAX_CACHE_BYTES = 24 * 1024 * 1024
        private const val MAX_ENTRIES = 50

        // Each entry counts at least budget / MAX_ENTRIES, so it still never holds more than
        // MAX_ENTRIES images (the old limit), and large images count with their real size.
        private val imageCache = lruCache<String, ByteArray>(
            MAX_CACHE_BYTES,
            sizeOf = { _, value -> value.size.coerceAtLeast(MAX_CACHE_BYTES / MAX_ENTRIES) }
        )

        fun addAndGetUri(context: Context, bytes: ByteArray): Uri {
            val id = System.currentTimeMillis().toString() + "_" + bytes.contentHashCode()
            imageCache.put(id, bytes)
            return Uri.parse("content://${context.packageName}$AUTHORITY_SUFFIX/$id")
        }

        fun clear() {
            imageCache.evictAll()
        }
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = "image/jpeg"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val id = uri.lastPathSegment ?: return null
        val bytes = imageCache.get(id) ?: return null

        return try {
            openPipeHelper(uri, "image/jpeg", null, bytes) { output, _, _, _, data ->
                try {
                    FileOutputStream(output.fileDescriptor).use { it.write(data as ByteArray) }
                } catch (_: IOException) {
                }
            }
        } catch (_: IOException) {
            null
        }
    }
}
