package de.marcely.notifsyncer.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Build
import kotlin.math.max
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream

import android.service.notification.StatusBarNotification
import kotlin.math.pow
import kotlin.math.roundToInt

object Utils {

    /** Raw icon bytes above this are re-encoded via the scaled (<=256px) WebP path instead of sent as-is. */
    private const val MAX_RAW_ICON_BYTES = 512 * 1024

    @JvmStatic
    fun getNotificationUniqueId(sbn: StatusBarNotification): Int {
        val tag = sbn.tag
        return if (!tag.isNullOrEmpty()) {
            (tag + "_" + sbn.id).hashCode()
        } else {
            sbn.id
        }
    }

    @JvmStatic
    @Throws(IllegalArgumentException::class)
    fun asBitmapBinary(icon: Icon, context: Context): ByteArray {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            when (icon.type) {
                // read uri
                Icon.TYPE_URI, Icon.TYPE_URI_ADAPTIVE_BITMAP -> {
                    runCatching {
                        icon.uri.let { uri ->
                            context.contentResolver.openInputStream(uri)?.use { stream ->
                                val bytes = stream.readBytes()
                                // Only read the header to validate the image instead of decoding all pixels
                                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                                if (bounds.outWidth > 0 && bounds.outHeight > 0 && bytes.size <= MAX_RAW_ICON_BYTES) {
                                    return bytes
                                }
                            }
                        }
                    }
                }
            }
        }

        // Anything else, raw data icons too (their bytes have no public getter): rasterize
        val drawable = loadDrawableSafely(icon, context)
            ?: throw IllegalArgumentException("Failed to load icon: ${describeIcon(icon, context)}")

        return asBitmapBinary(drawable)
    }

    /** Human-readable details of [icon] for logs: type, package (and whether it's installed), resource/uri. */
    fun describeIcon(icon: Icon, context: Context): String {
        val sb = StringBuilder()
        // Icon.toString() is public API and lists type plus package/resource id, uri or bitmap size.
        runCatching { sb.append(icon.toString()) }.onFailure { sb.append("Icon(?)") }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                if (icon.type == Icon.TYPE_RESOURCE) {
                    val pkg = icon.resPackage
                    val installed = pkg == "android" || runCatching {
                        context.packageManager.getPackageInfo(pkg, 0); true
                    }.getOrDefault(false)
                    sb.append(" [resPackage=").append(pkg)
                        .append(", installed=").append(installed)
                        .append(", resId=0x").append(Integer.toHexString(icon.resId)).append(']')
                } else if (icon.type == Icon.TYPE_URI || icon.type == Icon.TYPE_URI_ADAPTIVE_BITMAP) {
                    sb.append(" [uri=").append(icon.uri).append(']')
                }
            }
        }
        return sb.toString()
    }

    fun loadDrawableSafely(icon: Icon, context: Context): Drawable? {
        // Icon.getType/getResPackage/getResId are public only from API 28; on 24-27 they throw
        // NoSuchMethodError, so older devices go straight to loadDrawable() below.
        var resPackage: String? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (icon.type == Icon.TYPE_RESOURCE) {
                val pkg = icon.resPackage
                val resId = icon.resId
                resPackage = pkg
                if (pkg != null && resId != 0) {
                    try {
                        val res = if (pkg == "android") {
                            android.content.res.Resources.getSystem()
                        } else {
                            context.packageManager.getResourcesForApplication(pkg)
                        }
                        res.getResourceName(resId)
                        return res.getDrawable(resId, null)
                    } catch (_: Exception) {
                        // fall through to the other strategies below
                    }
                }
            }
        }
        try {
            icon.loadDrawable(context)?.let { return it }
        } catch (_: Exception) {
        }
        // Last resort: load it in the context of the app that owns the resource
        if (resPackage != null && resPackage != "android") {
            try {
                val pkgContext = context.createPackageContext(resPackage, 0)
                return icon.loadDrawable(pkgContext)
            } catch (_: Exception) {
            }
        }
        return null
    }

    fun asBitmapBinary(drawable: Drawable): ByteArray {
        val b = asBitmap(drawable)
        val bytes = asBinary(b)
        b.recycle()
        return bytes
    }

    @JvmStatic
    fun asBitmap(drawable: Drawable): Bitmap {
        val width = if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else 128
        val height = if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else 128

        // Cap size to avoid huge packets
        val scale = if (width > 256 || height > 256) {
            256f / max(width, height)
        } else 1f

        val targetWidth = (width * scale).toInt().coerceAtLeast(1)
        val targetHeight = (height * scale).toInt().coerceAtLeast(1)

        val bitmap = createBitmap(targetWidth, targetHeight)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, targetWidth, targetHeight)
        drawable.draw(canvas)
        return bitmap
    }

    @JvmStatic
    fun asBinary(bitmap: Bitmap): ByteArray {
        val outputStream = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        bitmap.compress(format, 85, outputStream)
        return outputStream.toByteArray()
    }

    @JvmStatic
    @Throws(IllegalArgumentException::class)
    fun asBitmap(binary: ByteArray): Bitmap {
        return BitmapFactory.decodeByteArray(binary, 0, binary.size)
            ?: throw IllegalArgumentException("Could not decode raw bytes into Bitmap")
    }

    fun Float.round(decimals: Int): Float {
        val multiplier = 10.toDouble().pow(decimals.toDouble()).toFloat()
        return (this * multiplier).roundToInt() / multiplier
    }
}
