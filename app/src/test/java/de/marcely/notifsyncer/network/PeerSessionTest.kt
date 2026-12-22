package de.marcely.notifsyncer.network

import de.marcely.notifsyncer.network.PeerSession.RequestAnswer
import de.marcely.notifsyncer.network.PeerSession.ResponseAnswer
import de.marcely.notifsyncer.security.SessionCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerSessionTest {
    private val phone = "phone"
    private val car = "car"
    private val key = ByteArray(32) { it.toByte() }

    /** Two ends of one connection, logged in with [key]. */
    private fun loggedIn(phoneKey: ByteArray = key, carKey: ByteArray = key): Pair<PeerSession, PeerSession> {
        val a = PeerSession(phone, car)
        val b = PeerSession(car, phone)
        val nonceA = a.beginLogin(phoneKey)
        val nonceB = b.beginLogin(carKey)
        val proofA = a.onChallenge(car, nonceB)!!
        a.ownProofSent()
        val proofB = b.onChallenge(phone, nonceA)!!
        b.ownProofSent()
        a.onProof(car, proofB)
        b.onProof(phone, proofA)
        return a to b
    }

    // ---- Pairing ----

    @Test
    fun pairingGivesBothSidesTheSameKeyAndPin() {
        val initiator = PeerSession(phone, car)
        val responder = PeerSession(car, phone)

        val asked = responder.onPairingRequest(phone, initiator.startPairing()!!, isWanted = true) as RequestAnswer.AskUser
        val pin = initiator.onPairingKey(car, asked.ownPublicKey)
        assertEquals(asked.pin, pin)
        assertEquals(6, asked.pin.length)

        val saved = responder.acceptRequest()!!
        val answer = initiator.onPairingResponse(car, accepted = true) as ResponseAnswer.Paired
        assertArrayEquals(saved, answer.key)

        val nonceR = responder.beginLogin(saved)
        val nonceI = initiator.beginLogin(answer.key)
        assertNotNull(responder.onChallenge(phone, nonceI))
        assertNotNull(initiator.onChallenge(car, nonceR))
    }

    @Test
    fun anUnaskedAcceptanceDoesNotPair() {
        // The hole: ask us, then answer our side of it as if our user had asked.
        val attacker = SessionCrypto.generateEcKeyPair().public.encoded
        val victim = PeerSession(phone, car)
        victim.onPairingRequest(car, attacker, isWanted = true)
        assertSame(ResponseAnswer.Ignore, victim.onPairingResponse(car, accepted = true))
        assertNull(victim.onPairingKey(car, attacker))
        assertFalse(victim.hasKey)

        val untouched = PeerSession(phone, car)
        assertSame(ResponseAnswer.Ignore, untouched.onPairingResponse(car, accepted = true))
        assertNull(untouched.acceptRequest())
    }

    @Test
    fun requestsNeedAnOpenPairingScreen() {
        val session = PeerSession(phone, car)
        val request = SessionCrypto.generateEcKeyPair().public.encoded
        assertSame(RequestAnswer.Refuse, session.onPairingRequest(car, request, isWanted = false))
        assertNull(session.acceptRequest())
    }

    @Test
    fun requestsForAnotherIdentityOrAPairedDeviceAreRefused() {
        val request = SessionCrypto.generateEcKeyPair().public.encoded
        assertSame(RequestAnswer.Refuse, PeerSession(phone, car).onPairingRequest("someone", request, isWanted = true))
        val paired = PeerSession(phone, car).apply { beginLogin(key) }
        assertSame(RequestAnswer.Refuse, paired.onPairingRequest(car, request, isWanted = true))
        assertNull(paired.startPairing())
    }

    @Test
    fun theKeyBehindAShownPinCantBeSwapped() {
        val initiator = PeerSession(phone, car)
        initiator.startPairing()
        assertNotNull(initiator.onPairingKey(car, SessionCrypto.generateEcKeyPair().public.encoded))
        assertNull(initiator.onPairingKey(car, SessionCrypto.generateEcKeyPair().public.encoded))

        val responder = PeerSession(car, phone)
        val asked = responder.onPairingRequest(phone, SessionCrypto.generateEcKeyPair().public.encoded, isWanted = true)
        assertSame(
            RequestAnswer.Ignore,
            responder.onPairingRequest(phone, SessionCrypto.generateEcKeyPair().public.encoded, isWanted = true)
        )
        // Still the key whose PIN was shown, and only once.
        assertEquals((asked as RequestAnswer.AskUser).pin, SessionCrypto.computePin(responder.acceptRequest()!!))
        assertNull(responder.acceptRequest())
    }

    @Test
    fun acceptanceBeforeTheKeyIsIgnoredAndADeclineEndsIt() {
        val initiator = PeerSession(phone, car)
        initiator.startPairing()
        assertSame(ResponseAnswer.Ignore, initiator.onPairingResponse(car, accepted = true))
        assertSame(ResponseAnswer.Declined, initiator.onPairingResponse(car, accepted = false))
        assertSame(ResponseAnswer.Ignore, initiator.onPairingResponse(car, accepted = true))
    }

    @Test
    fun bothUsersTappingPairStillPairs() {
        val low = PeerSession(car, phone) // "car" < "phone"
        val high = PeerSession(phone, car)
        val fromLow = low.startPairing()!!
        val fromHigh = high.startPairing()!!
        assertSame(RequestAnswer.Ignore, low.onPairingRequest(phone, fromHigh, isWanted = true))
        val asked = high.onPairingRequest(car, fromLow, isWanted = true) as RequestAnswer.AskUser
        assertEquals(asked.pin, low.onPairingKey(phone, asked.ownPublicKey))
        val paired = low.onPairingResponse(phone, accepted = true) as ResponseAnswer.Paired
        assertArrayEquals(high.acceptRequest(), paired.key)
    }

    @Test(expected = java.security.GeneralSecurityException::class)
    fun garbageAsPublicKeyIsAnError() {
        PeerSession(phone, car).onPairingRequest(car, ByteArray(10), isWanted = true)
    }

    // ---- Login ----

    @Test
    fun loginVerifiesBothSides() {
        val (a, b) = loggedIn()
        assertTrue(a.isVerified)
        assertTrue(b.isVerified)
    }

    @Test
    fun differentKeysDontLogIn() {
        val (a, b) = loggedIn(carKey = ByteArray(32))
        assertFalse(a.isVerified)
        assertFalse(b.isVerified)
    }

    @Test
    fun ourOwnChallengeCantBeSentBack() {
        val victim = PeerSession(phone, car)
        val nonce = victim.beginLogin(key)
        // The peer doesn't know the key and lets us sign our own nonce.
        assertNull(victim.onChallenge(car, nonce))
        assertFalse(victim.isPeerVerified)

        // Nor does our answer to another nonce count as the peer's.
        val proof = victim.onChallenge(car, SessionCrypto.nonce())!!
        victim.ownProofSent()
        assertFalse(victim.onProof(car, proof))
        assertFalse(victim.isVerified)
    }

    @Test
    fun aProofFromASecondConnectionDoesNotCount() {
        val first = PeerSession(phone, car)
        val second = PeerSession(phone, car)
        val nonceFirst = first.beginLogin(key)
        second.beginLogin(key)
        val fromSecond = second.onChallenge(car, nonceFirst)!!
        first.onChallenge(car, SessionCrypto.nonce())
        assertFalse(first.onProof(car, fromSecond))
    }

    @Test
    fun loginPacketsForAnotherIdentityOrOutOfOrderAreRefused() {
        val session = PeerSession(phone, car)
        assertNull(session.onChallenge(car, SessionCrypto.nonce()))
        session.beginLogin(key)
        assertFalse(session.onProof(car, ByteArray(32)))
        assertNull(session.onChallenge("someone", SessionCrypto.nonce()))
        assertNull(session.onChallenge(car, ByteArray(3)))
        assertNotNull(session.onChallenge(car, SessionCrypto.nonce()))
        assertNull("One challenge per connection", session.onChallenge(car, SessionCrypto.nonce()))
    }

    // ---- Data ----

    @Test
    fun dataArrivesInBothDirections() {
        val (a, b) = loggedIn()
        repeat(3) { i ->
            val (n, data) = a.seal("hello $i".toByteArray())
            assertEquals("hello $i", b.open(n, data)!!.decodeToString())
        }
        val (n, data) = b.seal(ByteArray(0))
        assertEquals(0, a.open(n, data)!!.size)
    }

    @Test
    fun replayedReflectedAndChangedDataIsRefused() {
        val (a, b) = loggedIn()
        val (n, data) = a.seal("reply".toByteArray())
        assertNull("Our own packet back", a.open(n, data))
        assertNull("Renumbered", b.open(n + 1, data))
        assertNull("Changed", b.open(n, data.copyOf().also { it[0] = (it[0] + 1).toByte() }))
        assertNotNull(b.open(n, data))
        assertNull("Again", b.open(n, data))

        val (_, later) = loggedIn()
        assertNull("On a later connection", later.open(n, data))
    }

    @Test
    fun aSkippedNumberIsFine() {
        val (a, b) = loggedIn()
        a.seal(ByteArray(1))
        val (n, data) = a.seal("second".toByteArray())
        assertEquals("second", b.open(n, data)!!.decodeToString())
    }

    @Test
    fun nothingIsReadBeforeLogin() {
        val session = PeerSession(phone, car)
        session.beginLogin(key)
        assertNull(session.open(1, ByteArray(32)))
    }
}
