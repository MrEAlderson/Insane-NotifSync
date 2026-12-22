package de.marcely.notifsyncer.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persistent store for paired devices, replacing the deprecated androidx.security
 * EncryptedSharedPreferences.
 *
 * All pairings are kept as one protobuf blob, encrypted with AES-256-GCM under a non-exportable
 * Android Keystore key, inside a plain SharedPreferences file. The blob is decrypted once on
 * load; reads are then served from memory by [SecurityManager].
 *
 * On first load, pairings from the old EncryptedSharedPreferences file are migrated and the old
 * file and its master key are deleted. That one-time read is the only remaining use of the
 * security-crypto library (see [LegacyPairingReader]).
 */
@OptIn(ExperimentalSerializationApi::class)
internal class PairingStore(context: Context) {

    companion object {
        const val PREFS_NAME = "secure_pairing_store"
        private const val KEY_BLOB = "blob"
        /** Pairings that couldn't be read, see [setAside]. */
        private const val KEY_SET_ASIDE = "blob_set_aside"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "notifsyncer_pairing_store_key"
        private const val GCM_TAG_BITS = 128
        private const val TAG = "PairingStore"

        /**
         * Whether [e] says that the data is damaged or its key is gone, rather than that the
         * Keystore just didn't answer (which it reports with many other exceptions).
         */
        fun isDamaged(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(10).any {
            it is javax.crypto.AEADBadTagException || it is KeyLostException ||
                it is android.security.keystore.KeyPermanentlyInvalidatedException ||
                // Not what we wrote (SerializationException is one of these).
                it is IllegalArgumentException
        }
    }

    class KeyLostException : Exception("The pairing store's key is gone")

    @Serializable
    data class Device(
        @ProtoNumber(1) val id: String,
        @ProtoNumber(2) val name: String,
        @ProtoNumber(3) val key: ByteArray,
        @ProtoNumber(4) val syncEnabled: Boolean = true,
        @ProtoNumber(5) val peerSyncEnabled: Boolean = true
    ) {
        override fun equals(other: Any?): Boolean =
            other is Device && id == other.id && name == other.name && key.contentEquals(other.key) &&
                syncEnabled == other.syncEnabled && peerSyncEnabled == other.peerSyncEnabled

        override fun hashCode(): Int = id.hashCode()
    }

    @Serializable
    private data class Snapshot(@ProtoNumber(1) val devices: List<Device> = emptyList())

    private val appContext = context.applicationContext
    private val protobuf = ProtoBuf { encodeDefaults = true }

    private val prefs get() = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Loads all devices, migrating from the legacy store on first use.
     * Throws if the stored data exists but can't be decrypted or parsed.
     */
    fun load(): LinkedHashMap<String, Device> {
        val blob = prefs.getString(KEY_BLOB, null)
        if (blob != null) return decode(blob).ifEmpty { restoreSetAside() ?: LinkedHashMap() }

        val legacy = LegacyPairingReader(appContext)
        if (!legacy.exists()) return LinkedHashMap()

        val migrated = legacy.readAll().associateByTo(LinkedHashMap()) { it.id }
        // Persist synchronously before deleting the source, so a crash in between can't lose pairings.
        save(migrated, synchronous = true)
        legacy.delete()
        Log.i(TAG, "Migrated ${migrated.size} pairing(s) from EncryptedSharedPreferences")
        return migrated
    }

    private fun decode(blob: String): LinkedHashMap<String, Device> =
        protobuf.decodeFromByteArray<Snapshot>(decrypt(Base64.decode(blob, Base64.NO_WRAP)))
            .devices.associateByTo(LinkedHashMap()) { it.id }

    private fun encode(devices: Collection<Device>): String =
        Base64.encodeToString(encrypt(protobuf.encodeToByteArray(Snapshot(devices.toList()))), Base64.NO_WRAP)

    fun save(devices: Map<String, Device>, synchronous: Boolean = false) {
        val blob = encode(devices.values)
        prefs.edit(commit = synchronous) {
            putString(KEY_BLOB, blob)
            // The user has decided on the pairings since: old ones must not come back.
            remove(KEY_SET_ASIDE)
        }
    }

    /**
     * Starts anew without the stored pairings, which can't be read. They are kept and tried once
     * more at the next start of the app, unless the user has paired a device by then.
     */
    fun setAside() {
        val empty = encode(emptyList())
        val unreadable = prefs.getString(KEY_BLOB, null)
        prefs.edit(commit = true) {
            putString(KEY_BLOB, empty)
            if (unreadable != null) putString(KEY_SET_ASIDE, unreadable)
        }
    }

    private fun restoreSetAside(): LinkedHashMap<String, Device>? {
        val blob = prefs.getString(KEY_SET_ASIDE, null) ?: return null
        val devices = try {
            decode(blob)
        } catch (e: Exception) {
            Log.w(TAG, "The pairings set aside still can't be read", e)
            return null
        }
        Log.i(TAG, "Restored ${devices.size} pairing(s) set aside earlier")
        save(devices, synchronous = true)
        return devices
    }

    /** Null only if there is no such key; throws if the Keystore can't tell. */
    private fun existingKey(): SecretKey? =
        KeyStore.getInstance(KEYSTORE).apply { load(null) }.getKey(KEY_ALIAS, null) as? SecretKey

    private fun secretKey(): SecretKey {
        existingKey()?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    /** Output layout: [iv length (1 byte)][iv][ciphertext + GCM tag]. */
    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey()) // Keystore picks a fresh random IV
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain)
        return byteArrayOf(iv.size.toByte()) + iv + ciphertext
    }

    private fun decrypt(data: ByteArray): ByteArray {
        require(data.isNotEmpty()) { "Corrupt pairing store blob" }
        val ivLength = data[0].toInt() and 0xFF
        require(ivLength in 12..16 && data.size > 1 + ivLength) { "Corrupt pairing store blob" }
        val iv = data.copyOfRange(1, 1 + ivLength)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // Never a new key here: it couldn't decrypt anything.
        cipher.init(Cipher.DECRYPT_MODE, existingKey() ?: throw KeyLostException(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(data, 1 + ivLength, data.size - 1 - ivLength)
    }
}

/**
 * deleteSharedPreferences() only removes the file; the process keeps serving its cached
 * contents. Clear through the cached instance first so the data is gone in memory too.
 */
internal fun clearAndDelete(context: Context, name: String) {
    context.getSharedPreferences(name, Context.MODE_PRIVATE).edit(commit = true) { clear() }
    context.deleteSharedPreferences(name)
}

/**
 * Read-only access to the pre-2026-11 EncryptedSharedPreferences pairing file, kept only to
 * migrate existing pairings. Once all installs have migrated, this class and the
 * security-crypto dependency can be removed.
 */
@Suppress("DEPRECATION")
internal class LegacyPairingReader(private val context: Context) {
    companion object {
        const val PREFS_NAME = "secure_messenger_prefs"
        /** Default alias used by androidx.security MasterKey. */
        private const val MASTER_KEY_ALIAS = "_androidx_security_master_key_"
    }

    /** True if the legacy file has any content (checked without decrypting). */
    fun exists(): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).all.isNotEmpty()

    fun readAll(): List<PairingStore.Device> {
        val masterKey = androidx.security.crypto.MasterKey.Builder(context)
            .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM)
            .build()
        val prefs = androidx.security.crypto.EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        return prefs.all.keys
            .filter { it.startsWith("key_") }
            .mapNotNull { prefKey ->
                val id = prefKey.removePrefix("key_")
                val keyStr = prefs.getString(prefKey, null) ?: return@mapNotNull null
                PairingStore.Device(
                    id = id,
                    name = prefs.getString("name_$id", "Unknown Device") ?: "Unknown Device",
                    key = Base64.decode(keyStr, Base64.NO_WRAP),
                    syncEnabled = prefs.getBoolean("sync_enabled_$id", true),
                    peerSyncEnabled = prefs.getBoolean("peer_sync_enabled_$id", true)
                )
            }
    }

    fun delete() {
        clearAndDelete(context, PREFS_NAME)
        try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias(MASTER_KEY_ALIAS)) keyStore.deleteEntry(MASTER_KEY_ALIAS)
        } catch (e: Exception) {
            Log.w("PairingStore", "Could not delete legacy master key", e)
        }
    }
}
