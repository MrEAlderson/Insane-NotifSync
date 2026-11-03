package de.marcely.notifsyncer.security

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import javax.crypto.spec.SecretKeySpec

@RunWith(AndroidJUnit4::class)
class SecurityManagerTest {

    private lateinit var securityManager: SecurityManager

    @Before
    fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        securityManager = SecurityManager(context)
    }

    @Test
    fun testEncryptionDecryption() {
        val originalBytes = "Hello, Insane NotifSyncer!".toByteArray()
        val rawKey = securityManager.generateSharedKey()
        val secretKey = SecretKeySpec(rawKey, "AES")

        val encryptedData = securityManager.encrypt(originalBytes, secretKey)
        assertNotNull(encryptedData.iv)
        assertNotNull(encryptedData.ciphertext)

        val decryptedBytes = securityManager.decrypt(encryptedData, secretKey)
        assertArrayEquals(originalBytes, decryptedBytes)
    }

    @Test
    fun testKeyStorage() {
        val deviceId = "test_device_123"
        val rawKey = securityManager.generateSharedKey()
        
        securityManager.saveDeviceKey(deviceId, "Test Device", rawKey)
        assertTrue(securityManager.isDeviceAuthorized(deviceId))
        
        val storedKey = securityManager.getDeviceKey(deviceId)
        assertNotNull(storedKey)
        assertArrayEquals(rawKey, storedKey!!.encoded)
        
        securityManager.removeDevice(deviceId)
        assertFalse(securityManager.isDeviceAuthorized(deviceId))
    }
}
