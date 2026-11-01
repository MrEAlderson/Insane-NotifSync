package de.marcely.notifsyncer.network.serializers

import android.content.Context
import android.util.Log
import de.marcely.notifsyncer.network.notification.NotificationPropValue
import de.marcely.notifsyncer.network.notification.NotificationProperty
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
class NotificationPropValueSerializer(
    private val context: Context?
) : KSerializer<NotificationPropValue<Any>> {

    override val descriptor: SerialDescriptor =
        buildClassSerialDescriptor("NotificationPropValue") {
            element<Int>("id")
            element<String>("value")
        }

    override fun serialize(encoder: Encoder, value: NotificationPropValue<Any>) {
        try {
            val composite = encoder.beginStructure(descriptor)
            val serializer = value.type.type.getSerializer(context)

            composite.encodeIntElement(descriptor, 0, value.type.id)
            composite.encodeSerializableElement(descriptor, 1, serializer, value.value)
            composite.endStructure(descriptor)
        } catch (e: Exception) {
            Log.e("NotificationPropValueSerializer", "Failed to serialize ${value.type.name}", e)
            throw e
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun deserialize(decoder: Decoder): NotificationPropValue<Any> {
        val composite = decoder.beginStructure(descriptor)
        var prop: NotificationProperty<Any>? = null
        var value: Any? = null

        while (true) {
            when (val index = composite.decodeElementIndex(descriptor)) {
                CompositeDecoder.DECODE_DONE -> break
                0 -> {
                    val id = composite.decodeIntElement(descriptor, 0)
                    prop = NotificationProperty.byId(id) as? NotificationProperty<Any>
                        ?: error("Unknown prop ID: $id")
                }
                1 -> {
                    val p = prop ?: error("Property ID must appear before value")
                    value = composite.decodeSerializableElement(descriptor, 1, p.type.getSerializer(context))
                }
                else -> error("Unexpected index: $index")
            }
        }
        composite.endStructure(descriptor)

        val finalProp = prop ?: error("Missing property ID")
        val finalValue = value ?: error("Missing property value")
        return NotificationPropValue(finalProp, finalValue)
    }
}
