package de.marcely.notifsyncer.security

import android.content.Context
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PairingStoreMigrationTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        clearAndDelete(context, PairingStore.PREFS_NAME)
        clearAndDelete(context, LegacyPairingReader.PREFS_NAME)
    }

    @Suppress("DEPRECATION")
    private fun writeLegacyPairing(id: String, name: String, key: ByteArray, syncEnabled: Boolean) {
        val masterKey = androidx.security.crypto.MasterKey.Builder(context)
            .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM)
            .build()
        val prefs = androidx.security.crypto.EncryptedSharedPreferences.create(
            context,
            LegacyPairingReader.PREFS_NAME,
            masterKey,
            androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        prefs.edit()
            .putString("key_$id", Base64.encodeToString(key, Base64.NO_WRAP))
            .putString("name_$id", name)
            .putBoolean("sync_enabled_$id", syncEnabled)
            .commit()
    }

    @Test
    fun migratesLegacyPairingsAndDeletesOldFile() {
        val key = ByteArray(32) { it.toByte() }
        writeLegacyPairing("legacy_device", "Old Phone", key, syncEnabled = false)
        assertTrue(LegacyPairingReader(context).exists())

        val manager = SecurityManager(context)
        val devices = manager.getAuthorizedDevices()

        assertEquals(1, devices.size)
        assertEquals("legacy_device", devices[0].id)
        assertEquals("Old Phone", devices[0].name)
        assertFalse(devices[0].isSyncEnabled)
        assertTrue(devices[0].isPeerSyncEnabled)
        assertArrayEquals(key, manager.getDeviceKey("legacy_device")!!.encoded)
        assertFalse("Legacy file must be gone after migration", LegacyPairingReader(context).exists())

        // A fresh instance reads the migrated data back from the new store.
        val reloaded = SecurityManager(context)
        assertTrue(reloaded.isDeviceAuthorized("legacy_device"))
        assertArrayEquals(key, reloaded.getDeviceKey("legacy_device")!!.encoded)
    }

    @Test
    fun persistsAcrossInstances() {
        val key = ByteArray(32) { (it * 3).toByte() }
        SecurityManager(context).apply {
            saveDeviceKey("dev", "Device", key)
            setPeerSyncEnabled("dev", false)
        }
        // save() uses apply(); a new SharedPreferences read in-process sees the pending value.
        val reloaded = SecurityManager(context)
        assertTrue(reloaded.isDeviceAuthorized("dev"))
        // Other tests' engines write through the app-wide SecurityManager into the same store,
        // so only look at this test's device.
        assertFalse(reloaded.getAuthorizedDevices().single { it.id == "dev" }.isPeerSyncEnabled)
        assertArrayEquals(key, reloaded.getDeviceKey("dev")!!.encoded)
        reloaded.removeDevice("dev")
    }
}
