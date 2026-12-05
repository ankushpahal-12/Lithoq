package app.platform.client.core.crypto.pqc

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.generators.X25519KeyPairGenerator
import org.bouncycastle.crypto.params.*
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Classical Curve25519 Engine:
 * - X25519 for Diffie-Hellman Key Agreement (32-byte keys)
 * - Ed25519 for Digital Signatures (Prekey & Identity Key signatures)
 */
object Curve25519Engine {

    data class KeyPair(
        val publicKey: ByteArray,
        val privateKey: ByteArray
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is KeyPair) return false
            return publicKey.contentEquals(other.publicKey) && privateKey.contentEquals(other.privateKey)
        }

        override fun hashCode(): Int {
            return 31 * publicKey.contentHashCode() + privateKey.contentHashCode()
        }
    }

    // =========================================================================
    // X25519 Key Agreement
    // =========================================================================

    fun generateX25519KeyPair(random: SecureRandom = SecureRandom()): KeyPair {
        val gen = X25519KeyPairGenerator()
        gen.init(X25519KeyGenerationParameters(random))
        val kp = gen.generateKeyPair()

        val pub = (kp.public as X25519PublicKeyParameters).encoded
        val priv = (kp.private as X25519PrivateKeyParameters).encoded
        return KeyPair(pub, priv)
    }

    /**
     * Derives an RFC 7748 X25519 keypair deterministically from a 32-byte seed.
     */
    fun generateX25519KeyPairFromSeed(seed: ByteArray): KeyPair {
        require(seed.size == 32) { "X25519 seed must be strictly 32 bytes" }
        val privParams = X25519PrivateKeyParameters(seed, 0)
        val pubParams = privParams.generatePublicKey()
        return KeyPair(pubParams.encoded, privParams.encoded)
    }

    fun computeSharedSecret(ourPrivateKey: ByteArray, theirPublicKey: ByteArray): ByteArray {
        val privParams = X25519PrivateKeyParameters(ourPrivateKey, 0)
        val pubParams = X25519PublicKeyParameters(theirPublicKey, 0)

        val agreement = X25519Agreement()
        agreement.init(privParams)
        val sharedSecret = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(pubParams, sharedSecret, 0)
        return sharedSecret
    }

    // =========================================================================
    // Ed25519 Digital Signatures
    // =========================================================================

    fun generateEd25519KeyPair(random: SecureRandom = SecureRandom()): KeyPair {
        val gen = Ed25519KeyPairGenerator()
        gen.init(Ed25519KeyGenerationParameters(random))
        val kp = gen.generateKeyPair()

        val pub = (kp.public as Ed25519PublicKeyParameters).encoded
        val priv = (kp.private as Ed25519PrivateKeyParameters).encoded
        return KeyPair(pub, priv)
    }

    /**
     * Derives an RFC 8032 Ed25519 keypair deterministically from a 32-byte seed.
     */
    fun generateEd25519KeyPairFromSeed(seed: ByteArray): KeyPair {
        require(seed.size == 32) { "Ed25519 seed must be strictly 32 bytes" }
        val privParams = Ed25519PrivateKeyParameters(seed, 0)
        val pubParams = privParams.generatePublicKey()
        return KeyPair(pubParams.encoded, privParams.encoded)
    }

    /**
     * Converts a 32-byte RFC 8032 Ed25519 private seed into the corresponding
     * Montgomery X25519 keypair via SHA-512 expansion and RFC 7748 clamping.
     */
    fun ed25519PrivateSeedToX25519(ed25519Seed: ByteArray): KeyPair {
        require(ed25519Seed.size == 32) { "Ed25519 seed must be strictly 32 bytes" }
        val digest = MessageDigest.getInstance("SHA-512").digest(ed25519Seed)
        val xPriv = digest.copyOfRange(0, 32)
        digest.fill(0)
        xPriv[0] = (xPriv[0].toInt() and 248).toByte()
        xPriv[31] = (xPriv[31].toInt() and 127).toByte()
        xPriv[31] = (xPriv[31].toInt() or 64).toByte()
        val privParams = X25519PrivateKeyParameters(xPriv, 0)
        val pubParams = privParams.generatePublicKey()
        return KeyPair(pubParams.encoded, privParams.encoded)
    }

    /**
     * Birational map from a 32-byte Ed25519 public key (Edwards y-coordinate)
     * to the corresponding 32-byte Montgomery X25519 public key: u = (1 + y) / (1 - y) mod (2^255 - 19).
     */
    fun ed25519PublicToX25519(ed25519PublicKey: ByteArray): ByteArray {
        require(ed25519PublicKey.size == 32) { "Ed25519 public key must be strictly 32 bytes" }
        val le = ed25519PublicKey.copyOf()
        le[31] = (le[31].toInt() and 0x7F).toByte()
        val be = le.reversedArray()
        val p = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19L))
        val y = BigInteger(1, be).mod(p)
        val denominator = BigInteger.ONE.subtract(y).mod(p)
        if (denominator == BigInteger.ZERO) {
            throw SecurityException("Invalid low-order Ed25519 public key point.")
        }
        val u = BigInteger.ONE.add(y).mod(p).multiply(denominator.modInverse(p)).mod(p)
        val uBe = u.toByteArray()
        val outBe = ByteArray(32)
        val srcStart = maxOf(0, uBe.size - 32)
        val copyLen = minOf(32, uBe.size)
        System.arraycopy(uBe, srcStart, outBe, 32 - copyLen, copyLen)
        return outBe.reversedArray()
    }

    fun signEd25519(message: ByteArray, privateKey: ByteArray): ByteArray {
        val privParams = Ed25519PrivateKeyParameters(privateKey, 0)
        val signer = Ed25519Signer()
        signer.init(true, privParams)
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun verifyEd25519(message: ByteArray, signature: ByteArray, publicKey: ByteArray): Boolean {
        return try {
            val pubParams = Ed25519PublicKeyParameters(publicKey, 0)
            val signer = Ed25519Signer()
            signer.init(false, pubParams)
            signer.update(message, 0, message.size)
            signer.verifySignature(signature)
        } catch (e: Exception) {
            false
        }
    }
}
