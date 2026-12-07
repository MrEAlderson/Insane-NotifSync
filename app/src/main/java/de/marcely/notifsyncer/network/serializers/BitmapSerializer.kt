package de.marcely.notifsyncer.network.serializers

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.io.ByteArrayOutputStream
import java.util.WeakHashMap

object BitmapSerializer : KSerializer<Bitmap> {

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("Bitmap", PrimitiveKind.STRING)

    /**
     * Encoded bytes per Bitmap instance (Bitmap has identity equality). The same app icon is sent
     * with every new notification of that app, and re-encoding it to WebP each time is the most
     * expensive part of serializing a packet. Weak keys: an entry lives only as long as its Bitmap.
     * Bitmaps in this pipeline are never modified after creation, so a cached entry can't go stale.
     */
    private val encodedCache = WeakHashMap<Bitmap, ByteArray>()

    override fun serialize(encoder: Encoder, value: Bitmap) {
        val bytes = synchronized(encodedCache) { encodedCache[value] }
            ?: encode(value).also { synchronized(encodedCache) { encodedCache[value] = it } }

        encoder.encodeSerializableValue(
            kotlinx.serialization.builtins.ByteArraySerializer(),
            bytes
        )
    }

    private fun encode(value: Bitmap): ByteArray {
        // Hardware-Bitmap in Software-Bitmap konvertieren, falls nötig
        val safeBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && value.config == Bitmap.Config.HARDWARE) {
            value.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            value
        }

        val stream = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        safeBitmap.compress(format, 85, stream)

        if (safeBitmap != value) {
            safeBitmap.recycle()
        }

        return stream.toByteArray()
    }

    override fun deserialize(decoder: Decoder): Bitmap {
        val bytes = decoder.decodeSerializableValue(
            kotlinx.serialization.builtins.ByteArraySerializer()
        )
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            // A blank one instead of failing: that would lose the whole notification.
            ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }
}