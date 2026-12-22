package de.marcely.notifsyncer

import de.marcely.notifsyncer.security.SessionCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.security.SecureRandom

class PairingPinTest {

    @Test
    fun testPinConsistencyBetweenParticipants() {
        val random = SecureRandom()
        val keyBytes = ByteArray(32)
        random.nextBytes(keyBytes)

        val initiatorPin = SessionCrypto.computePin(keyBytes)
        val receiverPin = SessionCrypto.computePin(keyBytes)

        assertNotNull(initiatorPin)
        assertEquals(6, initiatorPin.length)
        assertEquals("Both participants must compute the exact same PIN", initiatorPin, receiverPin)
    }
}
