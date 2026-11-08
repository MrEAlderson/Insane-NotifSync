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

object BitmapSerializer : KSerializer<Bitmap> {

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("Bitmap", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Bitmap) {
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

        encoder.encodeSerializableValue(
            kotlinx.serialization.builtins.ByteArraySerializer(),
            stream.toByteArray()
        )
    }

    override fun deserialize(decoder: Decoder): Bitmap {
        val bytes = decoder.decodeSerializableValue(
            kotlinx.serialization.builtins.ByteArraySerializer()
        )
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IllegalArgumentException("Failed to decode Bitmap from byte array")
    }
}