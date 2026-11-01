package de.marcely.notifsyncer.network.serializers
import android.os.Bundle
import de.marcely.notifsyncer.network.notification.SerializedBundle
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ByteArraySerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

object BundleSerializer : KSerializer<Bundle> {

    override val descriptor: SerialDescriptor =
        SerialDescriptor("Bundle", ByteArraySerializer().descriptor)

    override fun serialize(encoder: Encoder, value: Bundle) {
        encoder.encodeSerializableValue(
            SerializedBundle.serializer(),
            SerializedBundle.from(value))
    }

    override fun deserialize(decoder: Decoder): Bundle {
        return decoder.decodeSerializableValue(SerializedBundle.serializer()).build()
    }
}