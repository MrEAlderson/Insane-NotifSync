package de.marcely.notifsyncer.security

import android.content.Context
import android.os.UserManager
import android.util.Log
import de.marcely.notifsyncer.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

class SecurityManager(context: Context) {
    private val appContext = context.applicationContext
    private val userManager = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
    private val store = PairingStore(appContext)

    private val isUnlocked: Boolean
        get() = userManager?.isUserUnlocked ?: true

    private val lock = Any()
    /** Decrypted pairings, loaded once. Guarded by [lock]; replaced (never mutated) on writes. */
    @Volatile private var devices: Map<String, PairingStore.Device>? = null

    private val loader = StoreLoader(
        load = { store.load() },
        isDamaged = { PairingStore.isDamaged(it) },
        now = { android.os.SystemClock.elapsedRealtime() },
        onFailure = { Log.w("SecurityManager", "Failed to load pairing store", it) }
    )

    /**
     * Returns the loaded pairings, or null while the user is locked (direct boot) or the store
     * can't be read right now (see [StoreLoader]). Blocks while loading: not on the main thread
     * before [awaitLoaded] is through.
     */
    private fun devices(): Map<String, PairingStore.Device>? {
        devices?.let { return it }
        if (!isUnlocked) return null
        synchronized(lock) {
            devices?.let { return it }
            return when (val outcome = loader.attempt()) {
                is StoreLoader.Outcome.Loaded -> outcome.value.also { publish(it) }
                StoreLoader.Outcome.Unavailable -> null
                StoreLoader.Outcome.GiveUp -> try {
                    Log.e("SecurityManager", "Pairing store unreadable, setting it aside")
                    store.setAside()
                    notifyPairingsReset()
                    emptyMap<String, PairingStore.Device>().also { publish(it) }
                } catch (e: Exception) {
                    Log.e("SecurityManager", "Failed to start a new pairing store", e)
                    null
                }
            }
        }
    }

    private fun publish(loaded: Map<String, PairingStore.Device>) {
        devices = loaded
        _devicesVersion.update { it + 1 }
    }

    val isLoaded: Boolean get() = devices != null

    /** Waits until the pairings are loaded. True if that worked right away. */
    suspend fun awaitLoaded(): Boolean {
        var atOnce = true
        while (withContext(Dispatchers.IO) { devices() } == null) {
            atOnce = false
            delay(1_000)
        }
        return atOnce
    }

    private val _devicesVersion = MutableStateFlow(0L)

    /** Bumped on every change to the paired devices, so the UI refreshes whoever made the change. */
    val devicesVersion: StateFlow<Long> = _devicesVersion.asStateFlow()

    /**
     * Applies [change] to a copy of the pairings and persists it: not on the main thread. False if
     * it couldn't be persisted; it still holds until the app restarts.
     */
    private fun update(change: (LinkedHashMap<String, PairingStore.Device>) -> Unit): Boolean {
        val isSaved = synchronized(lock) {
            val current = devices() ?: return false
            val updated = LinkedHashMap(current).also(change)
            if (updated == current) return true
            devices = updated
            try {
                store.save(updated)
                true
            } catch (e: Exception) {
                Log.e("SecurityManager", "Failed to persist pairing store", e)
                false
            }
        }
        _devicesVersion.update { it + 1 }
        return isSaved
    }

    @Volatile private var pendingResetNotice: String? = null

    /** Called after the pairings had to be set aside because they can't be read. */
    private fun notifyPairingsReset() {
        val message = appContext.getString(R.string.event_pairings_unreadable)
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
    fun getAuthorizedDevices(): List<DeviceInfo> = infoOf(devices())

    /** The same without ever waiting: empty until the pairings are loaded (see [devicesVersion]). */
    fun knownDevices(): List<DeviceInfo> = infoOf(devices)

    private fun infoOf(devices: Map<String, PairingStore.Device>?): List<DeviceInfo> =
        devices?.values?.map { DeviceInfo(it.id, it.name, it.syncEnabled, it.peerSyncEnabled) } ?: emptyList()

    fun removeDevice(deviceId: String) {
        update { it.remove(deviceId) }
    }

    fun clearAllDevices() {
        update { it.clear() }
    }

    /** False if the pairing couldn't be saved: then there is none. */
    fun saveDeviceKey(deviceId: String, deviceName: String, key: ByteArray): Boolean = synchronized(lock) {
        val before = devices() ?: return false
        val isSaved = update { map ->
            val existing = map[deviceId]
            map[deviceId] = existing?.copy(name = deviceName, key = key.copyOf())
                ?: PairingStore.Device(deviceId, deviceName, key.copyOf())
        }
        if (!isSaved) publish(before)
        isSaved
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

    fun getDeviceName(deviceId: String): String = devices()?.get(deviceId)?.name ?: appContext.getString(R.string.device_unknown)
}
