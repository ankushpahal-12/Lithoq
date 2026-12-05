package app.platform.client.core.crypto.pqc

import org.bouncycastle.crypto.digests.SHAKEDigest
import org.bouncycastle.pqc.crypto.crystals.dilithium.*
import org.bouncycastle.pqc.jcajce.provider.BouncyCastlePQCProvider
import java.security.SecureRandom
import java.security.Security

/**
 * Post-Quantum ML-DSA-44 (Dilithium2) Cryptographic Engine.
 *
 * Implements NIST FIPS 204 Digital Signature Algorithm (Dilithium)
 * for quantum-resistant identity and authentication.
 */
@Suppress("unused")
object MlDsaEngine {

    init {
        if (Security.getProvider("BCPQC") == null) {
            Security.addProvider(BouncyCastlePQCProvider())
        }
    }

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

    /**
     * Generates a new ML-DSA-44 (Dilithium2) keypair using secure random.
     */
    fun generateKeyPair(random: SecureRandom = SecureRandom()): KeyPair {
        val gen = DilithiumKeyPairGenerator()
        gen.init(DilithiumKeyGenerationParameters(random, DilithiumParameters.dilithium2))
        val kp = gen.generateKeyPair()

        val pub = (kp.public as DilithiumPublicKeyParameters).encoded
        val priv = (kp.private as DilithiumPrivateKeyParameters).encoded

        return KeyPair(pub, priv)
    }

    /**
     * Generates an ML-DSA-44 keypair deterministically from a 32-byte seed (e.g. derived from BIP-39 mnemonic).
     * Uses NIST FIPS 202 SHAKE-256 Extendable-Output Function (XOF) to generate an infinite,
     * cryptographically uniform pseudo-random stream for polynomial sampling.
     */
    fun fromSeed(seed: ByteArray): KeyPair {
        require(seed.size == 32) { "Seed must be strictly 32 bytes" }
        val random = Shake256Random(seed)
        return generateKeyPair(random)
    }

    /**
     * Signs a message using the private key.
     */
    fun sign(
        message: ByteArray,
        privateKeyBytes: ByteArray,
        publicKeyBytes: ByteArray? = null
    ): ByteArray {
        val pubParams = publicKeyBytes?.let {
            DilithiumPublicKeyParameters(DilithiumParameters.dilithium2, it)
        }
        val privParams = DilithiumPrivateKeyParameters(DilithiumParameters.dilithium2, privateKeyBytes, pubParams)
        val signer = DilithiumSigner()
        signer.init(true, privParams)
        return signer.generateSignature(message)
    }

    /**
     * Verifies an ML-DSA-44 signature against a public key.
     */
    fun verify(message: ByteArray, signature: ByteArray, publicKeyBytes: ByteArray): Boolean {
        return try {
            val pubParams = DilithiumPublicKeyParameters(DilithiumParameters.dilithium2, publicKeyBytes)
            val signer = DilithiumSigner()
            signer.init(false, pubParams)
            signer.verifySignature(message, signature)
        } catch (_: Exception) {
            false
        }
    }

    private class Shake256Random(seed: ByteArray) : SecureRandom() {
        private val shake = SHAKEDigest(256)

        init {
            shake.update(seed, 0, seed.size)
        }

        override fun nextBytes(bytes: ByteArray) {
            shake.doOutput(bytes, 0, bytes.size)
        }
    }
}
