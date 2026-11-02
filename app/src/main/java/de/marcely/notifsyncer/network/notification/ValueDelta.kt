package de.marcely.notifsyncer.network.notification

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Bundle
import android.util.Log
import de.marcely.notifsyncer.network.serializers.BitmapSerializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable

// Used to reduce network traffic for complex objects
// Attempts to only transfer changes
interface ValueDelta<T> {

    fun getDeltaSerializer(context: Context): KSerializer<Any>

    fun computeDelta(old: T, new: T): Any? // null = no changes

    fun merge(old: T, delta: Any): T


    companion object {

        // Uses simple == checks and transfers the whole new object
        @JvmStatic
        fun <T> simple(type: ValueType<T>): ValueDelta<T> {
            return object : ValueDelta<T> {
                override fun getDeltaSerializer(context: Context): KSerializer<Any> {
                    return type.getSerializer(context) as KSerializer<Any>
                }

                override fun computeDelta(old: T, new: T): Any? {
                    return if (old == new)
                        null
                    else
                        new as Any
                }

                override fun merge(old: T, delta: Any): T {
                    return delta as T
                }
            }
        }

        @JvmStatic
        fun bundle(): ValueDelta<Bundle> {
            return object : ValueDelta<Bundle> {
                override fun getDeltaSerializer(context: Context): KSerializer<Any> =
                    BundleDelta.serializer() as KSerializer<Any>

                override fun computeDelta(old: Bundle, new: Bundle): Any? {
                    if (old == new)
                        return null
                    
                    // look for new and changed entries
                    val addOrChange = if (new.isEmpty) null else {
                        val bundle = SerializedBundle()
                        for (key in new.keySet()) {
                            @Suppress("DEPRECATION")
                            val newValue = new[key]
                            @Suppress("DEPRECATION")
                            val oldValue = old[key]

                            if (newValue != oldValue && newValue != null) {
                                bundle.set(key, newValue)
                            }
                        }
                        if (bundle.isEmpty()) null else bundle
                    }

                    // look for removals
                    val removals: Collection<String> = old
                        .keySet().filter { !new.containsKey(it) }
                        .toList()

                    // output result
                    Log.i("ValueDelta", "addOrChange: $addOrChange, removals: $removals")

                    return if ((addOrChange == null || addOrChange.isEmpty()) && removals.isEmpty())
                        null
                    else
                        BundleDelta(addOrChange, removals)
                }

                override fun merge(old: Bundle, delta: Any): Bundle {
                    delta is BundleDelta || throw IllegalArgumentException("Received wrong delta type ${delta.javaClass}")
                    
                    delta.addOrChange?.putAllInto(old)
                    delta.removals.forEach { old.remove(it) }
                    
                    return old
                }
            }
        }

        @JvmStatic
        fun icon(type: ValueType<Icon>): ValueDelta<Icon> {
            return object : ValueDelta<Icon> {
                override fun getDeltaSerializer(context: Context): KSerializer<Any> =
                    type.getSerializer(context) as KSerializer<Any>

                override fun computeDelta(old: Icon, new: Icon): Any? {
                    if (old == new)
                        return null

                    return if (old.toString()/*implemented it luckily*/ == new.toString())
                        null
                    else
                        new
                }

                override fun merge(old: Icon, delta: Any): Icon {
                    return delta as Icon // we always send whole object
                }
            }
        }
        
        @JvmStatic
        fun bitmap(type: ValueType<Bitmap>): ValueDelta<Bitmap> {
            return object : ValueDelta<Bitmap> {
                override fun getDeltaSerializer(context: Context): KSerializer<Any> =
                    type.getSerializer(context) as KSerializer<Any>

                override fun computeDelta(old: Bitmap, new: Bitmap): Any? {
                    if (old == new)
                        return null
                    
                    // no need to check all colors, that's precise enough
                    return if (old.width == new.width && old.height == new.height && old.config == new.config && old.rowBytes == new.rowBytes)
                        null
                    else
                        new
                }
                
                override fun merge(old: Bitmap, delta: Any): Bitmap {
                    return delta as Bitmap // we always send whole object
                }
            }
        }

        @JvmStatic // todo
        fun <T>array(type: ValueType<Array<T>>): ValueDelta<Array<T>> {
            return object : ValueDelta<Array<T>> {
                override fun getDeltaSerializer(context: Context): KSerializer<Any> =
                    type.getSerializer(context) as KSerializer<Any>

                override fun computeDelta(old: Array<T>, new: Array<T>): Any? {
                    return new
                }

                override fun merge(old: Array<T>, delta: Any): Array<T> {
                    return delta as Array<T> // we always send whole object
                }
            }
        }
    }

    @Serializable
    data class BundleDelta(
        val addOrChange: SerializedBundle?,
        val removals: Collection<String>
    )
}