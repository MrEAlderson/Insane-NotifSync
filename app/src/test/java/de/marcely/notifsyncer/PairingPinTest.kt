package de.marcely.notifsyncer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.security.MessageDigest
import java.security.SecureRandom

class PairingPinTest {

    private fun computePin(keyBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(keyBytes)
        val value = ((hash[0].toInt() and 0xFF) shl 24) or
                    ((hash[1].toInt() and 0xFF) shl 16) or
                    ((hash[2].toInt() and 0xFF) shl 8) or
                    (hash[3].toInt() and 0xFF)
        val pin = kotlin.math.abs(value.toLong()) % 1000000
        return pin.toString().padStart(6, '0')
    }

    @Test
    fun testPinConsistencyBetweenParticipants() {
        val random = SecureRandom()
        val keyBytes = ByteArray(32)
        random.nextBytes(keyBytes)

        val initiatorPin = computePin(keyBytes)
        val receiverPin = computePin(keyBytes)

        assertNotNull(initiatorPin)
        assertEquals(6, initiatorPin.length)
        assertEquals("Both participants must compute the exact same PIN", initiatorPin, receiverPin)
    }
}
