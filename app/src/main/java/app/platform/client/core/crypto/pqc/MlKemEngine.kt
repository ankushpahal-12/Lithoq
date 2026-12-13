package app.platform.client.core.crypto.pqc

import org.bouncycastle.crypto.digests.SHAKEDigest
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor
import org.bouncycastle.pqc.crypto.mlkem.MLKEMGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyPairGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters
import org.bouncycastle.pqc.jcajce.provider.BouncyCastlePQCProvider
import java.security.SecureRandom
import java.security.Security

/**
 * Post-Quantum ML-KEM-1024 (Kyber-1024) Cryptographic Engine.
 *
 * Implements NIST FIPS 203 Key Encapsulation Mechanism (ML-KEM)
 * for quantum-resistant E2EE session establishment and prekey pools.
 */
object MlKemEngine {

    const val PUBLIC_KEY_SIZE = 1568
    const val PRIVATE_KEY_SIZE = 3168
    const val CIPHERTEXT_SIZE = 1568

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

    data class EncapsulationResult(
        val sharedSecret: ByteArray,
        val cipherText: ByteArray
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is EncapsulationResult) return false
            return sharedSecret.contentEquals(other.sharedSecret) && cipherText.contentEquals(other.cipherText)
        }

        override fun hashCode(): Int {
            return 31 * sharedSecret.contentHashCode() + cipherText.contentHashCode()
        }
    }

    /**
     * Generates an ML-KEM-1024 keypair.
     * Public Key size: 1568 bytes.
     * Private Key size: 3168 bytes.
     */
    fun generateKeyPair(random: SecureRandom = SecureRandom()): KeyPair {
        val gen = MLKEMKeyPairGenerator()
        gen.init(MLKEMKeyGenerationParameters(random, MLKEMParameters.ml_kem_1024))
        val kp = gen.generateKeyPair()

        val pub = (kp.public as MLKEMPublicKeyParameters).encoded
        val priv = (kp.private as MLKEMPrivateKeyParameters).encoded

        return KeyPair(pub, priv)
    }

    /**
     * Deterministically generates an ML-KEM-1024 keypair from a 32-byte seed using SHAKE-256 XOF.
     */
    fun fromSeed(seed: ByteArray): KeyPair {
        require(seed.size == 32) { "Seed must be strictly 32 bytes" }
        return generateKeyPair(Shake256Random(seed))
    }

    /**
     * Encapsulates a shared secret against a recipient's ML-KEM-1024 public key.
     * Returns the shared secret (32 bytes) and ciphertext (1568 bytes).
     */
    fun encapsulate(recipientPublicKeyBytes: ByteArray, random: SecureRandom = SecureRandom()): EncapsulationResult {
        val pubParams = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_1024, recipientPublicKeyBytes)
        val kemGen = MLKEMGenerator(random)
        val secretWithEncapsulation = kemGen.generateEncapsulated(pubParams)

        return EncapsulationResult(
            sharedSecret = secretWithEncapsulation.secret,
            cipherText = secretWithEncapsulation.encapsulation
        )
    }

    /**
     * Decapsulates the shared secret from a received ciphertext using the local private key.
     */
    fun decapsulate(cipherText: ByteArray, privateKeyBytes: ByteArray): ByteArray {
        val privParams = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_1024, privateKeyBytes)
        val kemExt = MLKEMExtractor(privParams)
        return kemExt.extractSecret(cipherText)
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
