package de.marcely.notifsyncer.network.notification

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import de.marcely.notifsyncer.network.serializers.BitmapSerializer
import de.marcely.notifsyncer.network.serializers.BundleSerializer
import de.marcely.notifsyncer.network.serializers.IconSerializer
import de.marcely.notifsyncer.network.serializers.ParcelableSerializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ArraySerializer
import kotlinx.serialization.builtins.ByteArraySerializer
import kotlinx.serialization.builtins.serializer

class ValueType<T>(
    private val serializerFactory: (Context) -> KSerializer<T>,
    private val deltaFactory: (ValueType<T>) -> ValueDelta<T>
) {

    private var cachedSerializer: KSerializer<T>? = null
    private var cachedDelta: ValueDelta<T>? = null


    constructor(serializer: KSerializer<T>) :
            this({ _ -> serializer }, { ValueDelta.simple(it) }) {
        cachedSerializer = serializer
    }

    constructor(serializer: KSerializer<T>, deltaFactory: (ValueType<T>) -> ValueDelta<T>) :
            this({ _ -> serializer }, deltaFactory) {
        cachedSerializer = serializer
    }

    fun getSerializer(context: Context?): KSerializer<T> {
        cachedSerializer?.let { return it }
        val dummyContext = context ?: try {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val method = activityThreadClass.getMethod("currentApplication")
            method.invoke(null) as? Context
        } catch (_: Exception) { null }

        if (dummyContext != null) {
            try {
                val s = serializerFactory(dummyContext)
                cachedSerializer = s
                return s
            } catch (_: Exception) {}
        }

        @Suppress("UNCHECKED_CAST")
        return String.serializer() as KSerializer<T>
    }

    fun getDelta(): ValueDelta<T> {
        return cachedDelta ?: deltaFactory(this).also {
            cachedDelta = it
        }
    }


    companion object {

        val INT = ValueType(Int.serializer())
        val LONG = ValueType(Long.serializer())
        val STRING = ValueType(String.serializer())
        val BOOLEAN = ValueType(Boolean.serializer())
        val BYTE_ARRAY = ValueType(ByteArraySerializer())

        val BUNDLE = ValueType(
            BundleSerializer,
            { ValueDelta.bundle() }
        )

        val ICON = ValueType(
            { IconSerializer(it) },
            { ValueDelta.icon(it) })

        val BITMAP = ValueType<Bitmap>(
            BitmapSerializer,
            { ValueDelta.bitmap(it) }
        )

        val NOTIFICATION_ACTION = ValueType(SerializedNotificationAction.serializer())

        val BUBBLE_METADATA = ValueType(SerializedBubbleMetadata.serializer())

        @JvmStatic
        inline fun <reified T : Any> array(type: ValueType<T>): ValueType<Array<T>> {
            return ValueType(
                { ArraySerializer(type.getSerializer(it)) },
                { ValueDelta.array(it) })
        }
    }
}
