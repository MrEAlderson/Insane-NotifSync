package de.marcely.notifsyncer.network.notification

import android.os.Bundle
import android.util.Log
import kotlinx.serialization.Serializable

@Serializable
sealed interface BundleValue {
    @Serializable data class BooleanVal(val value: Boolean) : BundleValue
    @Serializable data class ByteVal(val value: Byte) : BundleValue
    @Serializable data class CharVal(val value: Char) : BundleValue
    @Serializable data class ShortVal(val value: Short) : BundleValue
    @Serializable data class IntVal(val value: Int) : BundleValue
    @Serializable data class LongVal(val value: Long) : BundleValue
    @Serializable data class FloatVal(val value: Float) : BundleValue
    @Serializable data class DoubleVal(val value: Double) : BundleValue
    @Serializable data class StringVal(val value: String) : BundleValue
    @Serializable data class BundleVal(val value: SerializedBundle) : BundleValue

    @Serializable data class ByteArrayVal(val value: ByteArray) : BundleValue
    @Serializable data class IntArrayVal(val value: IntArray) : BundleValue
    @Serializable data class LongArrayVal(val value: LongArray) : BundleValue
    @Serializable data class StringListVal(val value: List<String>) : BundleValue
    @Serializable data class ValueListVal(val value: List<BundleValue>) : BundleValue
}

@Serializable
data class SerializedBundle(
    private val map: MutableMap<String, BundleValue> = mutableMapOf()
) {
    fun isEmpty(): Boolean = map.isEmpty()
    fun size(): Int = map.size
    //fun clear() = map.clear()
    //fun remove(key: String): Any? = map.remove(key)?.let(::unwrap)
    //fun get(key: String): Any? = map[key]?.let(::unwrap)
    fun set(key: String, value: Any?) {
        wrap(value)?.let { map[key] = it } ?: map.remove(key)
    }

    private fun wrap(o: Any?): BundleValue? = when (o) {
        null -> null
        is Boolean -> BundleValue.BooleanVal(o)
        is Byte -> BundleValue.ByteVal(o)
        is Char -> BundleValue.CharVal(o)
        is Short -> BundleValue.ShortVal(o)
        is Int -> BundleValue.IntVal(o)
        is Long -> BundleValue.LongVal(o)
        is Float -> BundleValue.FloatVal(o)
        is Double -> BundleValue.DoubleVal(o)
        is CharSequence -> BundleValue.StringVal(o.toString())
        is ByteArray -> BundleValue.ByteArrayVal(o)
        is IntArray -> BundleValue.IntArrayVal(o)
        is LongArray -> BundleValue.LongArrayVal(o)
        is Array<*> -> when {
            o.isArrayOf<CharSequence>() -> BundleValue.StringListVal(o.map { it.toString() })
            else -> BundleValue.ValueListVal(o.mapNotNull { wrap(it) })
        }
        is Bundle -> BundleValue.BundleVal(from(o))
        else -> {
            Log.w("SerializedBundle", "Unsupported value type: ${o::class.java.name}")
            null
        }
    }

    private fun unwrap(v: BundleValue): Any = when (v) {
        is BundleValue.BooleanVal -> v.value
        is BundleValue.ByteVal -> v.value
        is BundleValue.CharVal -> v.value
        is BundleValue.ShortVal -> v.value
        is BundleValue.IntVal -> v.value
        is BundleValue.LongVal -> v.value
        is BundleValue.FloatVal -> v.value
        is BundleValue.DoubleVal -> v.value
        is BundleValue.StringVal -> v.value
        is BundleValue.BundleVal -> v.value.build()
        is BundleValue.ByteArrayVal -> v.value
        is BundleValue.IntArrayVal -> v.value
        is BundleValue.LongArrayVal -> v.value
        is BundleValue.StringListVal -> v.value.toTypedArray()
        is BundleValue.ValueListVal -> v.value.map(::unwrap).toTypedArray()
    }

    fun putAllInto(bundle: Bundle) {
        for ((k, v) in map) when (v) {
            is BundleValue.BooleanVal -> bundle.putBoolean(k, v.value)
            is BundleValue.ByteVal -> bundle.putByte(k, v.value)
            is BundleValue.CharVal -> bundle.putChar(k, v.value)
            is BundleValue.ShortVal -> bundle.putShort(k, v.value)
            is BundleValue.IntVal -> bundle.putInt(k, v.value)
            is BundleValue.LongVal -> bundle.putLong(k, v.value)
            is BundleValue.FloatVal -> bundle.putFloat(k, v.value)
            is BundleValue.DoubleVal -> bundle.putDouble(k, v.value)
            is BundleValue.StringVal -> bundle.putString(k, v.value)
            is BundleValue.ByteArrayVal -> bundle.putByteArray(k, v.value)
            is BundleValue.IntArrayVal -> bundle.putIntArray(k, v.value)
            is BundleValue.LongArrayVal -> bundle.putLongArray(k, v.value)
            is BundleValue.StringListVal -> bundle.putStringArray(k, v.value.toTypedArray())
            is BundleValue.ValueListVal -> bundle.putStringArray(k, v.value.map { unwrap(it).toString() }.toTypedArray())
            is BundleValue.BundleVal -> bundle.putBundle(k, v.value.build())
        }
    }

    fun build(): Bundle = Bundle().also(::putAllInto)

    companion object {
        @JvmStatic
        fun from(bundle: Bundle): SerializedBundle = SerializedBundle().apply {
            val keys = try {
                bundle.keySet()
            } catch (_: Exception) {
                null
            }
            if (keys != null) {
                for (key in keys) {
                    runCatching {
                        @Suppress("DEPRECATION")
                        bundle.get(key)
                    }.getOrNull()?.let { set(key, it) }
                }
            }
        }
    }
}