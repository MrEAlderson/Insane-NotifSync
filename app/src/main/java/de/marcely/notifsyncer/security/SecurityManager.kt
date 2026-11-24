package de.marcely.notifsyncer.security

import android.content.Context
import android.os.UserManager
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
    private val store = PairingStore(appContext)

    private val isUnlocked: Boolean
        get() = userManager?.isUserUnlocked ?: true

    private val lock = Any()
    /** Decrypted pairings, loaded once. Guarded by [lock]; replaced (never mutated) on writes. */
    @Volatile private var devices: Map<String, PairingStore.Device>? = null

    /**
     * Returns the loaded pairings, or null while the user is locked (direct boot) or if storage is
     * unusable. A load failure is retried once (a momentary Keystore/binder hiccup shouldn't cost
     * every pairing); only then is the store wiped and the user told to re-pair.
     */
    private fun devices(): Map<String, PairingStore.Device>? {
        devices?.let { return it }
        if (!isUnlocked) return null
        synchronized(lock) {
            devices?.let { return it }
            for (attempt in 1..2) {
                try {
                    return store.load().also {
                        devices = it
                        _devicesVersion.update { v -> v + 1 }
                    }
                } catch (e: Exception) {
                    Log.w("SecurityManager", "Failed to load pairing store (attempt $attempt)", e)
                }
            }
            Log.e("SecurityManager", "Pairing store unreadable, resetting (likely corrupt or its key was lost)")
            return try {
                store.wipe()
                val empty = emptyMap<String, PairingStore.Device>()
                store.save(empty, synchronous = true)
                devices = empty
                notifyPairingsReset()
                empty
            } catch (e: Exception) {
                Log.e("SecurityManager", "Failed to recreate pairing store after reset", e)
                null
            }
        }
    }

    /** Applies [change] to a copy of the pairings and persists it. */
    private val _devicesVersion = MutableStateFlow(0L)

    /** Bumped on every change to the paired devices, so the UI refreshes whoever made the change. */
    val devicesVersion: StateFlow<Long> = _devicesVersion.asStateFlow()

    private fun update(change: (LinkedHashMap<String, PairingStore.Device>) -> Unit) {
        synchronized(lock) {
            val current = devices() ?: return
            val updated = LinkedHashMap(current).also(change)
            devices = updated
            try {
                store.save(updated)
            } catch (e: Exception) {
                Log.e("SecurityManager", "Failed to persist pairing store", e)
            }
        }
        _devicesVersion.update { it + 1 }
    }

    @Volatile private var pendingResetNotice: String? = null

    /** Called after pairings had to be wiped due to an unrecoverable storage failure. */
    private fun notifyPairingsReset() {
        val message = "Secure pairing storage could not be read and was reset. Please re-pair your devices."
        try {
            (appContext as? de.marcely.notifsyncer.MessengerApp)?.syncController?.onProtocolEvent(message, sticky = true)
        } catch (_: Exception) {
            // syncController isn't initialized yet (very early startup): SyncController picks it
            // up via consumePairingsResetNotice() when it is created.
            pendingResetNotice = message
        }
    }

    /** Returns (once) a reset notice raised before SyncController existed. */
    fun consumePairingsResetNotice(): String? = pendingResetNotice.also { pendingResetNotice = null }

    data class DeviceInfo(
        val id: String,
        val name: String,
        val isSyncEnabled: Boolean = true,
        val isPeerSyncEnabled: Boolean = true
    )

    fun isDeviceAuthorized(deviceId: String): Boolean = devices()?.containsKey(deviceId) == true

    /** Served from memory; the store is only decrypted once per process. */
    fun getAuthorizedDevices(): List<DeviceInfo> =
        devices()?.values?.map { DeviceInfo(it.id, it.name, it.syncEnabled, it.peerSyncEnabled) } ?: emptyList()

    fun removeDevice(deviceId: String) {
        update { it.remove(deviceId) }
    }

    fun clearAllDevices() {
        update { it.clear() }
    }

    fun saveDeviceKey(deviceId: String, deviceName: String, key: ByteArray) {
        update { map ->
            val existing = map[deviceId]
            map[deviceId] = existing?.copy(name = deviceName, key = key.copyOf())
                ?: PairingStore.Device(deviceId, deviceName, key.copyOf())
        }
    }

    fun setDeviceSyncEnabled(deviceId: String, enabled: Boolean) {
        update { map -> map[deviceId]?.let { map[deviceId] = it.copy(syncEnabled = enabled) } }
    }

    fun setPeerSyncEnabled(deviceId: String, enabled: Boolean) {
        update { map -> map[deviceId]?.let { map[deviceId] = it.copy(peerSyncEnabled = enabled) } }
    }

    fun getDeviceKey(deviceId: String): SecretKey? {
        val device = devices()?.get(deviceId) ?: return null
        return SecretKeySpec(device.key, "AES")
    }

    fun getDeviceName(deviceId: String): String = devices()?.get(deviceId)?.name ?: "Unknown Device"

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
