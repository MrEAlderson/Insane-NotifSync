package de.marcely.notifsyncer.security

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class SecurityManager(context: Context) {
    private val secureRandom = SecureRandom()
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val prefs = EncryptedSharedPreferences.create(
        context,
        "secure_messenger_prefs",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    data class DeviceInfo(
        val id: String, 
        val name: String, 
        val isSyncEnabled: Boolean = true,
        val isPeerSyncEnabled: Boolean = true
    )

    fun isDeviceAuthorized(deviceId: String): Boolean {
        return prefs.contains("key_$deviceId")
    }

    fun getAuthorizedDevices(): List<DeviceInfo> {
        return prefs.all.keys
            .asSequence()
            .filter { it.startsWith("key_") }
            .map { key ->
                val id = key.removePrefix("key_")
                val name = prefs.getString("name_$id", "Unknown Device") ?: "Unknown Device"
                val isSyncEnabled = prefs.getBoolean("sync_enabled_$id", true)
                val isPeerSyncEnabled = prefs.getBoolean("peer_sync_enabled_$id", true)
                DeviceInfo(id, name, isSyncEnabled, isPeerSyncEnabled)
            }
            .toList()
    }

    fun removeDevice(deviceId: String) {
        prefs.edit {
            remove("key_$deviceId")
            remove("name_$deviceId")
            remove("sync_enabled_$deviceId")
            remove("peer_sync_enabled_$deviceId")
        }
    }

    fun clearAllDevices() {
        prefs.edit {
            clear()
        }
    }

    fun saveDeviceKey(deviceId: String, deviceName: String, key: ByteArray) {
        val keyStr = Base64.encodeToString(key, Base64.NO_WRAP)
        prefs.edit {
            putString("key_$deviceId", keyStr)
            putString("name_$deviceId", deviceName)
        }
    }

    fun setDeviceSyncEnabled(deviceId: String, enabled: Boolean) {
        prefs.edit {
            putBoolean("sync_enabled_$deviceId", enabled)
        }
    }

    fun setPeerSyncEnabled(deviceId: String, enabled: Boolean) {
        prefs.edit {
            putBoolean("peer_sync_enabled_$deviceId", enabled)
        }
    }

    fun getDeviceKey(deviceId: String): SecretKey? {
        val keyStr = prefs.getString("key_$deviceId", null) ?: return null
        val keyBytes = Base64.decode(keyStr, Base64.NO_WRAP)
        return SecretKeySpec(keyBytes, "AES")
    }

    fun getDeviceName(deviceId: String): String {
        return prefs.getString("name_$deviceId", "Unknown Device") ?: "Unknown Device"
    }

    fun generateSharedKey(): ByteArray {
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256, secureRandom)
        return keyGen.generateKey().encoded
    }

    fun generateEcKeyPair(): java.security.KeyPair {
        val keyPairGen = java.security.KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(256, secureRandom)
        return keyPairGen.generateKeyPair()
    }

    fun deriveEcdhSharedKey(
        localPrivateKey: java.security.PrivateKey,
        remotePublicKeyBytes: ByteArray,
        deviceIdA: String,
        deviceIdB: String
    ): ByteArray {
        val keyFactory = java.security.KeyFactory.getInstance("EC")
        val pubKeySpec = java.security.spec.X509EncodedKeySpec(remotePublicKeyBytes)
        val remotePublicKey = keyFactory.generatePublic(pubKeySpec)

        val ka = javax.crypto.KeyAgreement.getInstance("ECDH")
        ka.init(localPrivateKey)
        ka.doPhase(remotePublicKey, true)
        val rawSecret = ka.generateSecret()

        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(rawSecret)
        val sortedIds = listOf(deviceIdA, deviceIdB).sorted()
        digest.update(sortedIds[0].toByteArray(Charsets.UTF_8))
        digest.update(sortedIds[1].toByteArray(Charsets.UTF_8))
        return digest.digest()
    }

    fun encrypt(data: ByteArray, key: SecretKey): EncryptedData {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = ByteArray(12)
        secureRandom.nextBytes(iv)
        val spec = GCMParameterSpec(128, iv)
        cipher.init(Cipher.ENCRYPT_MODE, key, spec)
        val encrypted = cipher.doFinal(data)
        return EncryptedData(
            iv = Base64.encodeToString(iv, Base64.NO_WRAP),
            ciphertext = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        )
    }

    fun decrypt(encryptedData: EncryptedData, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = Base64.decode(encryptedData.iv, Base64.NO_WRAP)
        val spec = GCMParameterSpec(128, iv)
        cipher.init(Cipher.DECRYPT_MODE, key, spec)
        return cipher.doFinal(Base64.decode(encryptedData.ciphertext, Base64.NO_WRAP))
    }

    fun generateNonce(): String {
        val nonce = ByteArray(16)
        secureRandom.nextBytes(nonce)
        return Base64.encodeToString(nonce, Base64.NO_WRAP)
    }

    fun signNonce(nonce: String, key: SecretKey): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(key)
        val signature = mac.doFinal(nonce.toByteArray())
        return Base64.encodeToString(signature, Base64.NO_WRAP)
    }

    fun computePin(keyBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(keyBytes)
        val value = ((hash[0].toInt() and 0xFF) shl 24) or
                    ((hash[1].toInt() and 0xFF) shl 16) or
                    ((hash[2].toInt() and 0xFF) shl 8) or
                    (hash[3].toInt() and 0xFF)
        // Long avoids overflow of abs(Int.MIN_VALUE), which would yield a negative PIN
        val pin = kotlin.math.abs(value.toLong()) % 1000000
        return pin.toString().padStart(6, '0')
    }
}

@Serializable
data class EncryptedData(
    val iv: String,
    val ciphertext: String
)
