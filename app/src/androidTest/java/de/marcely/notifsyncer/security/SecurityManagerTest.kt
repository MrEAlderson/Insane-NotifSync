package de.marcely.notifsyncer.security

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecurityManagerTest {

    private lateinit var securityManager: SecurityManager

    @Before
    fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        securityManager = SecurityManager(context)
    }

    @Test
    fun testKeyStorage() {
        val deviceId = "test_device_123"
        val rawKey = ByteArray(32) { it.toByte() }
        
        securityManager.saveDeviceKey(deviceId, "Test Device", rawKey)
        assertTrue(securityManager.isDeviceAuthorized(deviceId))
        
        val storedKey = securityManager.getDeviceKey(deviceId)
        assertNotNull(storedKey)
        assertArrayEquals(rawKey, storedKey!!.encoded)
        
        securityManager.removeDevice(deviceId)
        assertFalse(securityManager.isDeviceAuthorized(deviceId))
    }
}
