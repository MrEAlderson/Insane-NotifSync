package de.marcely.notifsyncer.security

import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The cryptography between two devices. Plain Java, so unit tests run the real thing.
 *
 * Pairing agrees on one long-term key per pair of devices. It is never used on data itself: each
 * connection proves it with [proof] and derives its own keys from it with [dataKey].
 */
internal object SessionCrypto {
    const val NONCE_BYTES = 16
    private const val GCM_TAG_BITS = 128
    private val random = SecureRandom()

    fun nonce(): ByteArray = ByteArray(NONCE_BYTES).also(random::nextBytes)

    // ---- Pairing ---------------------------------------------------------------------------------

    fun generateEcKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(256, random) }.generateKeyPair()

    /** The long-term key both sides get from each other's public key. Throws if the key is unusable. */
    fun deriveSharedKey(ownPrivateKey: PrivateKey, remotePublicKey: ByteArray, deviceIdA: String, deviceIdB: String): ByteArray {
        val remote = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(remotePublicKey))
        val secret = KeyAgreement.getInstance("ECDH").run {
            init(ownPrivateKey)
            doPhase(remote, true)
            generateSecret()
        }
        val (first, second) = listOf(deviceIdA, deviceIdB).sorted()
        return MessageDigest.getInstance("SHA-256").run {
            update(secret)
            update(first.toByteArray())
            update(0x00.toByte()) // delimiter to prevent ID concatenation collisions
            update(second.toByteArray())
            digest()
        }
    }

    /** The six digits both users compare. */
    fun computePin(key: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(key)
        val value = ByteBuffer.wrap(hash).int.toLong() and 0xFFFFFFFFL
        return (value % 1_000_000L).toString().padStart(6, '0')
    }

    // ---- Login -----------------------------------------------------------------------------------

    /**
     * Shows that [signerId] knows [key], to [verifierId], on this one connection. Who signs for whom
     * is part of it: an answer can't be sent back as one's own, nor used on another connection.
     */
    fun proof(key: ByteArray, signerId: String, verifierId: String, signerNonce: ByteArray, verifierNonce: ByteArray): ByteArray =
        hmac(key, "insn-v2-login", signerId.toByteArray(), verifierId.toByteArray(), signerNonce, verifierNonce)

    /** The key for what [senderId] sends to [receiverId] on this one connection. */
    fun dataKey(key: ByteArray, senderId: String, receiverId: String, senderNonce: ByteArray, receiverNonce: ByteArray): ByteArray =
        hmac(key, "insn-v2-data", senderId.toByteArray(), receiverId.toByteArray(), senderNonce, receiverNonce)

    /** Each field goes in with its length, so no two lists of fields give the same input. */
    private fun hmac(key: ByteArray, label: String, vararg fields: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            for (field in arrayOf(label.toByteArray(), *fields)) {
                update(ByteBuffer.allocate(4).putInt(field.size).array())
                update(field)
            }
            doFinal()
        }

    // ---- Data ------------------------------------------------------------------------------------

    /** Encrypts what one side sends, numbering it. Not thread-safe: one writer per connection. */
    class Sealer(key: ByteArray) {
        private val key = SecretKeySpec(key, "AES")
        private var last = 0L

        /** The number and the encrypted bytes. */
        fun seal(plain: ByteArray): Pair<Long, ByteArray> {
            val number = ++last
            return number to cipher(Cipher.ENCRYPT_MODE, key, number).doFinal(plain)
        }
    }

    /** Decrypts what the other side sent. Not thread-safe: one reader per connection. */
    class Opener(key: ByteArray) {
        private val key = SecretKeySpec(key, "AES")
        private var last = 0L

        /** Null if it was changed on the way, isn't from the peer, or was seen before. */
        fun open(number: Long, data: ByteArray): ByteArray? {
            if (number <= last) return null
            val plain = try {
                cipher(Cipher.DECRYPT_MODE, key, number).doFinal(data)
            } catch (_: java.security.GeneralSecurityException) {
                return null
            }
            last = number
            return plain
        }
    }

    /** The number is the IV: unique, as each connection and direction has a key of its own. */
    private fun cipher(mode: Int, key: SecretKeySpec, number: Long): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(GCM_TAG_BITS, ByteBuffer.allocate(12).putInt(0).putLong(number).array()))
        }
}
