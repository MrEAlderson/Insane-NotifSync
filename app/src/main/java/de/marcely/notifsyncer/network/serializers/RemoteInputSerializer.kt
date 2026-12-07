package de.marcely.notifsyncer.network.serializers

import android.app.RemoteInput
import android.os.Build
import android.os.Parcel
import de.marcely.notifsyncer.network.notification.SerializedBundle
import de.marcely.notifsyncer.network.notification.tolerating
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ByteArraySerializer
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.protobuf.ProtoBuf

/** What a RemoteInput says about itself, in a format that doesn't depend on the Android version. */
@Serializable
data class PlainRemoteInput(
    val resultKey: String,
    val label: String? = null,
    val choices: List<String> = emptyList(),
    val allowFreeFormInput: Boolean = true,
    val dataTypes: List<String> = emptyList(),
    val extras: SerializedBundle = SerializedBundle()
) {
    fun toBytes(): ByteArray = MAGIC + ProtoBuf.encodeToByteArray(this)

    companion object {
        /** Tells these bytes from a marshalled Parcel, which starts with the key's length. */
        private val MAGIC = byteArrayOf('N'.code.toByte(), 'S'.code.toByte(), 'R'.code.toByte(), 'I'.code.toByte())

        /** Null if [bytes] aren't in this format. */
        fun fromBytes(bytes: ByteArray): PlainRemoteInput? {
            if (bytes.size < MAGIC.size || !MAGIC.indices.all { bytes[it] == MAGIC[it] }) return null
            return ProtoBuf.decodeFromByteArray<PlainRemoteInput>(bytes.copyOfRange(MAGIC.size, bytes.size))
        }
    }
}

/**
 * [peerReadsPlain] says whether the connected device knows [PlainRemoteInput]; older versions
 * only read the marshalled Parcel.
 */
class RemoteInputSerializer(
    private val peerReadsPlain: () -> Boolean
) : KSerializer<RemoteInput> {

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("Parcelable", PrimitiveKind.BYTE)

    override fun serialize(encoder: Encoder, value: RemoteInput) {
        val bytes = if (peerReadsPlain()) plain(value).toBytes() else marshal(value)
        encoder.encodeSerializableValue(ByteArraySerializer(), bytes)
    }

    override fun deserialize(decoder: Decoder): RemoteInput {
        val bytes = decoder.decodeSerializableValue(ByteArraySerializer())
        // A stand-in rather than failing the whole notification: replies are filled in on the
        // source device, with its own RemoteInput.
        return tolerating("a reply field") { PlainRemoteInput.fromBytes(bytes)?.let(::build) ?: unmarshal(bytes) }
            ?: RemoteInput.Builder("reply_text").build()
    }

    private fun plain(input: RemoteInput) = PlainRemoteInput(
        resultKey = input.resultKey,
        label = input.label?.toString(),
        choices = input.choices?.map { it.toString() }.orEmpty(),
        allowFreeFormInput = input.allowFreeFormInput,
        dataTypes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) input.allowedDataTypes?.toList().orEmpty() else emptyList(),
        extras = SerializedBundle.from(input.extras)
    )

    private fun build(plain: PlainRemoteInput): RemoteInput {
        val builder = RemoteInput.Builder(plain.resultKey)
            .setLabel(plain.label)
            .setAllowFreeFormInput(plain.allowFreeFormInput)
            .addExtras(plain.extras.build())
        if (plain.choices.isNotEmpty()) builder.setChoices(plain.choices.toTypedArray<CharSequence>())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) plain.dataTypes.forEach { builder.setAllowDataType(it, true) }
        return builder.build()
    }

    private fun marshal(value: RemoteInput): ByteArray {
        val parcel = Parcel.obtain()
        return try {
            value.writeToParcel(parcel, 0)
            parcel.marshall()
        } finally {
            parcel.recycle()
        }
    }

    private fun unmarshal(bytes: ByteArray): RemoteInput {
        val parcel = Parcel.obtain()
        return try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            RemoteInput.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }
}
