package de.marcely.notifsyncer.network.serializers

import android.content.Context
import de.marcely.notifsyncer.network.notification.NotificationPropDelta
import de.marcely.notifsyncer.network.notification.NotificationPropValue
import de.marcely.notifsyncer.network.notification.NotificationProperty
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

class NotificationPropDeltaSerializer(
    private val context: Context
) : KSerializer<NotificationPropDelta<Any>> {

    override val descriptor: SerialDescriptor =
        buildClassSerialDescriptor("NotificationPropValue") {
            element<Int>("id")
            element<String>("value")
        }

    override fun serialize(encoder: Encoder, value: NotificationPropDelta<Any>) {
        val composite = encoder.beginStructure(descriptor)
        val serializer = value.type.type.getDelta().getDeltaSerializer(context)

        composite.encodeIntElement(descriptor, 0, value.type.id)
        composite.encodeSerializableElement(descriptor, 1, serializer, value.deltaValue)
        composite.endStructure(descriptor)
    }

    @Suppress("UNCHECKED_CAST")
    override fun deserialize(decoder: Decoder): NotificationPropDelta<Any> {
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
                    val serializer = p.type.getDelta().getDeltaSerializer(context)
                    value = composite.decodeSerializableElement(descriptor, 1, serializer)
                }
                else -> error("Unexpected index: $index")
            }
        }
        composite.endStructure(descriptor)

        val finalProp = prop ?: error("Missing property ID")
        val finalValue = value ?: error("Missing property value")
        return NotificationPropDelta(finalProp, finalValue)
    }
}
