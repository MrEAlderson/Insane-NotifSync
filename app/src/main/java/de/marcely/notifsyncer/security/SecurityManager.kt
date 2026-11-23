package de.marcely.notifsyncer.security

import android.content.Context
import android.os.UserManager
import android.util.Base64
import android.util.Log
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
    private val appContext = context.applicationContext
    private val secureRandom = SecureRandom()
    private val userManager = appContext.getSystemService(Context.USER_SERVICE) as? UserManager

    private val isUnlocked: Boolean
        get() = userManager?.isUserUnlocked ?: true

    private var _masterKey: MasterKey? = null
    private val masterKey: MasterKey
        get() {
            _masterKey?.let { return it }
            val key = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            _masterKey = key
            return key
        }

    private var _prefs: android.content.SharedPreferences? = null
    private val prefsLock = Any()
    private val prefs: android.content.SharedPreferences?
        get() {
            if (!isUnlocked) return null
            synchronized(prefsLock) {
                _prefs?.let { return it }
                try {
                    return createEncryptedPrefs()
                } catch (e: Exception) {
                    Log.w("SecurityManager", "Failed to create EncryptedSharedPreferences, retrying once before resetting", e)
                }
                // Retry once: a momentary Keystore/binder hiccup shouldn't cost every pairing.
                try {
                    return createEncryptedPrefs()
                } catch (e: Exception) {
                    Log.e("SecurityManager", "Retry failed, resetting (likely a corrupt or un-decryptable prefs file)", e)
                }
                return try {
                    appContext.deleteSharedPreferences("secure_messenger_prefs")
                    devicesCache = null // the on-disk prefs were wiped, so the in-memory cache is now stale
                    val recreated = createEncryptedPrefs()
                    notifyPairingsReset()
                    recreated
                } catch (e2: Exception) {
                    Log.e("SecurityManager", "Failed to recreate EncryptedSharedPreferences after reset", e2)
                    null
                }
            }
        }

    /** Called after pairings had to be wiped due to an unrecoverable prefs failure, e.g. a restore to a new device. */
    private fun notifyPairingsReset() {
        try {
            (appContext as? de.marcely.notifsyncer.MessengerApp)?.syncController?.onProtocolEvent(
                "Secure pairing storage could not be read and was reset. Please re-pair your devices."
            )
        } catch (_: Exception) {
            // syncController may not be initialized yet (e.g. very early startup); nothing more to do.
        }
    }

    private fun createEncryptedPrefs(): android.content.SharedPreferences {
        val sharedPrefs = EncryptedSharedPreferences.create(
            appContext,
            "secure_messenger_prefs",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        _prefs = sharedPrefs
        return sharedPrefs
    }

    data class DeviceInfo(
        val id: String, 
        val name: String, 
        val isSyncEnabled: Boolean = true,
        val isPeerSyncEnabled: Boolean = true
    )

    fun isDeviceAuthorized(deviceId: String): Boolean {
        return prefs?.contains("key_$deviceId") == true
    }

    @Volatile private var devicesCache: List<DeviceInfo>? = null

    private fun editPrefs(block: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs?.edit(action = block)
        devicesCache = null // invalidate after the write so a concurrent reader can't re-cache stale data
    }

    /** Decrypting every pref entry is expensive and this is polled often, so cache until the next write. */
    fun getAuthorizedDevices(): List<DeviceInfo> {
        devicesCache?.let { return it }
        val p = prefs ?: return emptyList()
        return loadAuthorizedDevices(p).also { devicesCache = it }
    }

    private fun loadAuthorizedDevices(p: android.content.SharedPreferences): List<DeviceInfo> {
        return p.all.keys
            .asSequence()
            .filter { it.startsWith("key_") }
            .map { key ->
                val id = key.removePrefix("key_")
                val name = p.getString("name_$id", "Unknown Device") ?: "Unknown Device"
                val isSyncEnabled = p.getBoolean("sync_enabled_$id", true)
                val isPeerSyncEnabled = p.getBoolean("peer_sync_enabled_$id", true)
                DeviceInfo(id, name, isSyncEnabled, isPeerSyncEnabled)
            }
            .toList()
    }

    fun removeDevice(deviceId: String) {
        editPrefs {
            remove("key_$deviceId")
            remove("name_$deviceId")
            remove("sync_enabled_$deviceId")
            remove("peer_sync_enabled_$deviceId")
        }
    }

    fun clearAllDevices() {
        editPrefs {
            clear()
        }
    }

    fun saveDeviceKey(deviceId: String, deviceName: String, key: ByteArray) {
        val keyStr = Base64.encodeToString(key, Base64.NO_WRAP)
        editPrefs {
            putString("key_$deviceId", keyStr)
            putString("name_$deviceId", deviceName)
        }
    }

    fun setDeviceSyncEnabled(deviceId: String, enabled: Boolean) {
        editPrefs {
            putBoolean("sync_enabled_$deviceId", enabled)
        }
    }

    fun setPeerSyncEnabled(deviceId: String, enabled: Boolean) {
        editPrefs {
            putBoolean("peer_sync_enabled_$deviceId", enabled)
        }
    }

    fun getDeviceKey(deviceId: String): SecretKey? {
        val keyStr = prefs?.getString("key_$deviceId", null) ?: return null
        val keyBytes = Base64.decode(keyStr, Base64.NO_WRAP)
        return SecretKeySpec(keyBytes, "AES")
    }

    fun getDeviceName(deviceId: String): String {
        return prefs?.getString("name_$deviceId", "Unknown Device") ?: "Unknown Device"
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
        digest.update(0x00.toByte()) // delimiter to prevent ID concatenation collisions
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
        val signature = mac.doFinal(nonce.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(signature, Base64.NO_WRAP)
    }

    fun computePin(keyBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(keyBytes)
        val value = ((hash[0].toLong() and 0xFFL) shl 24) or
                    ((hash[1].toLong() and 0xFFL) shl 16) or
                    ((hash[2].toLong() and 0xFFL) shl 8) or
                    (hash[3].toLong() and 0xFFL)
        val pin = kotlin.math.abs(value) % 1000000L
        return pin.toString().padStart(6, '0')
    }
}

@Serializable
data class EncryptedData(
    val iv: String,
    val ciphertext: String
)
