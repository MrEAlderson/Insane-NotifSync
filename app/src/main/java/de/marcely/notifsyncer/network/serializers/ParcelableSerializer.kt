package de.marcely.notifsyncer.network.serializers

import android.os.Parcel
import android.os.Parcelable
import android.util.Log
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ByteArraySerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

class ParcelableSerializer<T : Parcelable>(
    private val creator: Parcelable.Creator<T>
) : KSerializer<T> {

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("Parcelable", PrimitiveKind.BYTE)

    override fun serialize(encoder: Encoder, value: T) {
        val parcel = Parcel.obtain()

        try {
            value.writeToParcel(parcel, 0)
            val bytes = parcel.marshall()

            encoder.encodeSerializableValue(ByteArraySerializer(), bytes)
        } catch (e: Exception) {
            Log.e("ParcelableSerializer", "Failed to serialize ${creator.javaClass}", e)
            throw e
        } finally {
            parcel.recycle()
        }
    }

    override fun deserialize(decoder: Decoder): T {
        val bytes = decoder.decodeSerializableValue(ByteArraySerializer())
        val parcel = Parcel.obtain()

        return try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            creator.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }
}