package de.marcely.notifsyncer.network

import de.marcely.notifsyncer.security.SessionCrypto
import java.security.KeyPair
import java.security.MessageDigest

/**
 * What one connection knows about its peer, and what that peer may do: pairing, then login, then
 * encrypted data. Knows neither sockets nor Android, so the rules can be tested on their own.
 *
 * [peerId] is what the peer said in its handshake. It is only a claim until [isVerified].
 */
internal class PeerSession(private val ownId: String, val peerId: String) {

    /** Who asked for the pairing on this connection. Decides which pairing packets are acceptable. */
    private enum class Role { NONE, INITIATOR, RESPONDER }

    private var role = Role.NONE
    private var ownKeyPair: KeyPair? = null
    /** Agreed on, but not yet confirmed by the user who was asked. */
    private var pendingKey: ByteArray? = null

    /** The long-term key of the pairing, once there is one. */
    private var key: ByteArray? = null
    private var ownNonce: ByteArray? = null
    private var peerNonce: ByteArray? = null
    @Volatile private var sealer: SessionCrypto.Sealer? = null
    @Volatile private var opener: SessionCrypto.Opener? = null

    /** The peer has proven the pairing's key. */
    @Volatile var isPeerVerified = false
        private set
    @Volatile private var isOwnProofSent = false

    /** Both sides have proven the key: only now anything but pairing and login is exchanged. */
    val isVerified: Boolean get() = isPeerVerified && isOwnProofSent

    val hasKey: Boolean @Synchronized get() = key != null

    // ---- Pairing ---------------------------------------------------------------------------------

    /** Our user wants to pair with this peer: our public key to ask with, or null if that can't be now. */
    @Synchronized
    fun startPairing(): ByteArray? {
        if (key != null || role == Role.RESPONDER) return null
        role = Role.INITIATOR
        val pair = ownKeyPair ?: SessionCrypto.generateEcKeyPair().also { ownKeyPair = it }
        return pair.public.encoded
    }

    sealed interface RequestAnswer {
        /** Ask our user, who compares [pin]; the peer needs [ownPublicKey] to show the same one. */
        class AskUser(val ownPublicKey: ByteArray, val pin: String) : RequestAnswer
        /** Nothing to do: it is being asked already, or our own request goes first. */
        data object Ignore : RequestAnswer
        /** Nobody here wants to pair, or the peer isn't who it said it was. */
        data object Refuse : RequestAnswer
    }

    /** The peer wants to pair. [isWanted]: our user has "Pair Device" open. */
    @Synchronized
    fun onPairingRequest(deviceId: String, publicKey: ByteArray, isWanted: Boolean): RequestAnswer {
        if (deviceId != peerId || key != null) return RequestAnswer.Refuse
        when (role) {
            Role.RESPONDER -> return RequestAnswer.Ignore
            // Both users tapped "Pair": the request of the lower ID counts, on both sides.
            Role.INITIATOR -> if (ownId < peerId || pendingKey != null) return RequestAnswer.Ignore
            Role.NONE -> if (!isWanted) return RequestAnswer.Refuse
        }
        val pair = SessionCrypto.generateEcKeyPair()
        val shared = SessionCrypto.deriveSharedKey(pair.private, publicKey, ownId, peerId)
        role = Role.RESPONDER
        ownKeyPair = null
        pendingKey = shared
        return RequestAnswer.AskUser(pair.public.encoded, SessionCrypto.computePin(shared))
    }

    /** The peer's public key in answer to our request: the PIN to show, or null if we didn't ask. */
    @Synchronized
    fun onPairingKey(deviceId: String, publicKey: ByteArray): String? {
        // Only the first one: a later one would silently replace the key behind the PIN shown.
        if (deviceId != peerId || role != Role.INITIATOR || key != null || pendingKey != null) return null
        val pair = ownKeyPair ?: return null
        val shared = SessionCrypto.deriveSharedKey(pair.private, publicKey, ownId, peerId)
        pendingKey = shared
        return SessionCrypto.computePin(shared)
    }

    /**
     * Our user accepted the peer's request: the key to save, or null if there is no such request.
     * Only given once, so a second tap does nothing.
     */
    @Synchronized
    fun acceptRequest(): ByteArray? {
        if (role != Role.RESPONDER || key != null) return null
        return pendingKey.also { pendingKey = null }
    }

    sealed interface ResponseAnswer {
        class Paired(val key: ByteArray) : ResponseAnswer
        data object Declined : ResponseAnswer
        /** We didn't ask: nobody can pair with us by answering a question we never put. */
        data object Ignore : ResponseAnswer
    }

    /** The peer's user answered our request. */
    @Synchronized
    fun onPairingResponse(deviceId: String, accepted: Boolean): ResponseAnswer {
        if (deviceId != peerId || role != Role.INITIATOR || key != null) return ResponseAnswer.Ignore
        if (!accepted) {
            endPairing()
            return ResponseAnswer.Declined
        }
        return pendingKey?.let { ResponseAnswer.Paired(it) } ?: ResponseAnswer.Ignore
    }

    /** Forgets a pairing that wasn't completed. */
    @Synchronized
    fun endPairing() {
        role = Role.NONE
        ownKeyPair = null
        pendingKey = null
    }

    // ---- Login -----------------------------------------------------------------------------------

    /** Sets the pairing's key, from the store or just agreed on, and gives the nonce to challenge the peer with. */
    @Synchronized
    fun beginLogin(pairingKey: ByteArray): ByteArray {
        check(key == null) { "Login already begun" }
        endPairing()
        key = pairingKey
        return SessionCrypto.nonce().also { ownNonce = it }
    }

    /**
     * The peer's challenge: our proof for it, or null if it isn't acceptable. Call [ownProofSent]
     * once the proof is on its way.
     */
    @Synchronized
    fun onChallenge(deviceId: String, nonce: ByteArray): ByteArray? {
        val key = key ?: return null
        val own = ownNonce ?: return null
        // One per connection, and never our own coming back.
        if (deviceId != peerId || peerNonce != null) return null
        if (nonce.size != SessionCrypto.NONCE_BYTES || nonce.contentEquals(own)) return null
        peerNonce = nonce
        sealer = SessionCrypto.Sealer(SessionCrypto.dataKey(key, ownId, peerId, own, nonce))
        opener = SessionCrypto.Opener(SessionCrypto.dataKey(key, peerId, ownId, nonce, own))
        return SessionCrypto.proof(key, ownId, peerId, own, nonce)
    }

    fun ownProofSent() {
        if (sealer != null) isOwnProofSent = true
    }

    /** The peer's answer to our challenge. False if it doesn't prove the key. */
    @Synchronized
    fun onProof(deviceId: String, proof: ByteArray): Boolean {
        val key = key ?: return false
        val own = ownNonce ?: return false
        val peers = peerNonce ?: return false
        if (deviceId != peerId || isPeerVerified) return false
        if (!MessageDigest.isEqual(proof, SessionCrypto.proof(key, peerId, ownId, peers, own))) return false
        isPeerVerified = true
        return true
    }

    // ---- Data ------------------------------------------------------------------------------------

    /** Encrypts for the peer. Only from the connection's writer. */
    fun seal(plain: ByteArray): Pair<Long, ByteArray> {
        check(isVerified) { "Not logged in" }
        return sealer!!.seal(plain)
    }

    /** Decrypts from the peer; null if it isn't acceptable. Only from the connection's reader. */
    fun open(number: Long, data: ByteArray): ByteArray? = if (isVerified) opener?.open(number, data) else null
}
