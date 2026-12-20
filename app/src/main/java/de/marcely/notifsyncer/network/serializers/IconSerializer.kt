package de.marcely.notifsyncer.network.serializers

import android.content.Context
import android.graphics.drawable.Icon
import android.util.Log
import de.marcely.notifsyncer.network.notification.tolerating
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
        // An icon can reference a resource of an app that isn't installed here (e.g. a notification
        // that originates from another device/profile). That's expected: send it empty, no stack trace.
        val binary = try {
            Utils.asBitmapBinary(value, context)
        } catch (e: IllegalArgumentException) {
            runCatching { Log.w("SyncService", "Icon not loadable here, sending it empty (${e.message})") }
            ByteArray(0)
        } catch (e: Exception) {
            tolerating("an icon") { throw e } ?: ByteArray(0)
        } catch (e: LinkageError) {
            tolerating("an icon") { throw e } ?: ByteArray(0)
        }
        encoder.encodeSerializableValue(ByteArraySerializer(), binary)
    }

    override fun deserialize(decoder: Decoder): Icon {
        val binary = decoder.decodeSerializableValue(ByteArraySerializer())
        val bitmap = if (binary.isEmpty()) null else tolerating("an icon") { Utils.asBitmap(binary) }
        return if (bitmap != null) Icon.createWithBitmap(bitmap)
        else Icon.createWithResource(context, android.R.drawable.ic_dialog_info)
    }
}