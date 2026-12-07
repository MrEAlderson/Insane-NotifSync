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
        val prepared = try {
            withImagesPrepared(key, value)
        } catch (e: Exception) {
            logSkipped("the images of $key", e)
            value.takeIf { it is Array<*> } // keep the messages themselves
        }
        wrap(prepared)?.let { map[key] = it } ?: map.remove(key)
    }

    /**
     * Pictures become shrunk WebP bytes (or nothing, if images are off), and the latest message
     * images are attached as bytes. Also on the delta path, which calls [set] directly.
     */
    private fun withImagesPrepared(key: String, value: Any?): Any? {
        if (value == null || value is ByteArray) return value
        val isPicture = key in NotificationImages.PICTURE_KEYS
        val isMessages = value is Array<*> &&
            (key == android.app.Notification.EXTRA_MESSAGES || key == android.app.Notification.EXTRA_HISTORIC_MESSAGES)
        if (!isPicture && !isMessages) return value
        // Not available in plain unit tests: keep the old behavior there.
        val context = runCatching { de.marcely.notifsyncer.MessengerApp.instance }.getOrNull() ?: return value
        val sendImages = runCatching { context.settingsManager.overlayShowImages }.getOrDefault(true)
        return when {
            isPicture -> if (sendImages) NotificationImages.encodePicture(context, value) else null
            sendImages -> NotificationImages.withMessageImages(context, value as Array<*>)
            else -> value
        }
    }

    /** Null if [o] can't be sent; one bad entry or list element doesn't take the others with it. */
    private fun wrap(o: Any?): BundleValue? = tolerating("a bundle value") { wrapValue(o) }

    private fun wrapValue(o: Any?): BundleValue? = when (o) {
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
        is Iterable<*> -> BundleValue.ValueListVal(o.mapNotNull { wrap(it) })
        is Bundle -> BundleValue.BundleVal(from(o))
        is android.graphics.Bitmap -> {
            try {
                BundleValue.ByteArrayVal(de.marcely.notifsyncer.utils.Utils.asBinary(o))
            } catch (_: Exception) { null }
        }
        is android.graphics.drawable.Icon -> {
            try {
                val bytes = de.marcely.notifsyncer.utils.Utils.asBitmapBinary(o, de.marcely.notifsyncer.MessengerApp.instance)
                BundleValue.ByteArrayVal(bytes)
            } catch (_: Exception) { null }
        }
        is android.content.pm.ApplicationInfo -> {
            BundleValue.StringVal(o.packageName)
        }
        // Content URIs of the source app can't be opened elsewhere; images travel as bytes instead
        // (see NotificationImages). The text still tells the receiver an attachment existed.
        is android.net.Uri -> BundleValue.StringVal(o.toString())
        else -> {
            var bundleResult: BundleValue? = null
            try {
                val method = o.javaClass.getMethod("toBundle")
                val b = method.invoke(o) as? Bundle
                if (b != null) {
                    bundleResult = BundleValue.BundleVal(from(b))
                }
            } catch (_: Exception) {}
            if (bundleResult == null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P && o is android.app.Person) {
                bundleResult = BundleValue.StringVal(o.name?.toString() ?: "")
            }
            bundleResult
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
            is BundleValue.ValueListVal -> {
                val unwrappedList = v.value.map(::unwrap)
                if (unwrappedList.all { it is Bundle }) {
                    @Suppress("UNCHECKED_CAST")
                    bundle.putParcelableArrayList(k, ArrayList(unwrappedList as List<Bundle>))
                } else if (unwrappedList.all { it is String }) {
                    @Suppress("UNCHECKED_CAST")
                    bundle.putStringArrayList(k, ArrayList(unwrappedList as List<String>))
                } else {
                    bundle.putStringArray(k, unwrappedList.map { it.toString() }.toTypedArray())
                }
            }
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
                    val value = runCatching {
                        @Suppress("DEPRECATION")
                        bundle.get(key)
                    }.getOrNull() ?: continue
                    set(key, value)

                    // A Person is sent as its name (see wrap) so existing readers keep working.
                    // Its full data (key, uri, avatar) travels in a sibling entry for the overlay.
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P && value is android.app.Person) {
                        tolerating("a person's data") { set(key + PERSON_DATA_SUFFIX, personToBundle(value)) }
                    }
                }
            }
        }

        /** Suffix of the sibling entry that carries a [android.app.Person]'s full data. */
        const val PERSON_DATA_SUFFIX = "_ns_person"

        @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.P)
        private fun personToBundle(person: android.app.Person): Bundle = Bundle().apply {
            person.name?.let { putString("name", it.toString()) }
            person.key?.let { putString("key", it) }
            person.uri?.let { putString("uri", it) }
            putBoolean("isBot", person.isBot)
            // Icons are converted to PNG bytes by wrap().
            person.icon?.let { putParcelable("icon", it) }
        }
    }
}