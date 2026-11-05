package de.marcely.notifsyncer.network.serializers

import android.content.Context
import android.graphics.drawable.Icon
import de.marcely.notifsyncer.utils.Utils
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ByteArraySerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

class IconSerializer(
    private val context: Context
) : KSerializer<Icon> {

    override val descriptor: SerialDescriptor =
        SerialDescriptor("Icon", ByteArraySerializer().descriptor)

    override fun serialize(encoder: Encoder, value: Icon) {
        val binary = try {
            Utils.asBitmapBinary(value, context)
        } catch (_: Exception) {
            ByteArray(0)
        }
        encoder.encodeSerializableValue(ByteArraySerializer(), binary)
    }

    override fun deserialize(decoder: Decoder): Icon {
        val binary = decoder.decodeSerializableValue(ByteArraySerializer())
        if (binary.isEmpty()) {
            return Icon.createWithResource(context, android.R.drawable.ic_dialog_info)
        }
        val bitmap = Utils.asBitmap(binary)
        return Icon.createWithBitmap(bitmap)
    }
}