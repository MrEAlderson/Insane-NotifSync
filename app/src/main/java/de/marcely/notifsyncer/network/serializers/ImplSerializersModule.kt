package de.marcely.notifsyncer.network.serializers

import android.app.RemoteInput
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Bundle
import de.marcely.notifsyncer.network.notification.NotificationPropDelta
import de.marcely.notifsyncer.network.notification.NotificationPropValue
import de.marcely.notifsyncer.network.notification.NotificationProperty
import kotlinx.serialization.KSerializer
import kotlinx.serialization.modules.SerializersModule

@Suppress("UNCHECKED_CAST")
object ImplSerializersModule {

    fun construct(context: Context) =
        SerializersModule {
            contextual(Bundle::class, BundleSerializer)
            contextual(Bitmap::class, BitmapSerializer)
            contextual(Icon::class, IconSerializer(context))
            contextual(RemoteInput::class, ParcelableSerializer(RemoteInput.CREATOR))
            contextual(NotificationPropValue::class, NotificationPropValueSerializer(context) as KSerializer<NotificationPropValue<*>>)
            contextual(NotificationPropDelta::class, NotificationPropDeltaSerializer(context) as KSerializer<NotificationPropDelta<*>>)
            contextual(NotificationProperty::class, NotificationPropSerializer as KSerializer<NotificationProperty<*>>)
        }
}
