package de.marcely.notifsyncer.network.serializers

import de.marcely.notifsyncer.network.notification.NotificationProperty
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

object NotificationPropSerializer : KSerializer<NotificationProperty<Any>> {

    override val descriptor: SerialDescriptor =
        SerialDescriptor("NotificationProperty", Int.serializer().descriptor)

    override fun serialize(encoder: Encoder, value: NotificationProperty<Any>) {
        encoder.encodeSerializableValue(Int.serializer(), value.id)
    }

    @Suppress("UNCHECKED_CAST")
    override fun deserialize(decoder: Decoder): NotificationProperty<Any> {
        val id = decoder.decodeSerializableValue(Int.serializer())

        return NotificationProperty.byId(id) as NotificationProperty<Any>? ?:
            throw IllegalArgumentException("Unknown property id: $id")
    }
}
