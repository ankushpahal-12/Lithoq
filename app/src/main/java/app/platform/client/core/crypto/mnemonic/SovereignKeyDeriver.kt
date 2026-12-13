package app.platform.client.core.crypto.mnemonic

import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.ratchet.PqTreeKemEngine
import app.platform.client.core.security.antiforensic.SecureZeroizer
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import java.nio.charset.StandardCharsets


object SovereignKeyDeriver {

    private val SALT_ML_DSA = "SOVEREIGN_ML_DSA_SALT_V1".toByteArray(StandardCharsets.UTF_8)
    private val INFO_ML_DSA = "SOVEREIGN_ML_DSA_MASTER_V1".toByteArray(StandardCharsets.UTF_8)

    private val SALT_C25519 = "SOVEREIGN_C25519_SALT_V1".toByteArray(StandardCharsets.UTF_8)
    private val INFO_C25519 = "SOVEREIGN_CURVE25519_IK_V1".toByteArray(StandardCharsets.UTF_8)

    private val SALT_PIN = "SOVEREIGN_PIN_SALT_V1".toByteArray(StandardCharsets.UTF_8)
    private val INFO_PIN = "SOVEREIGN_ARGON2_SALT_V1".toByteArray(StandardCharsets.UTF_8)

    private val SALT_PQ_BACKUP_KEM = "LITHOQ_PQ_BACKUP_KEM_SALT_V3".toByteArray(StandardCharsets.UTF_8)
    private const val INFO_PQ_BACKUP_KEM = "LITHOQ_PQ_BACKUP_KEM_V3"

    data class SovereignKeys(
        val mlDsaMasterKeyPair: MlDsaEngine.KeyPair,
        val curve25519IdentityKeyPair: Curve25519Engine.KeyPair,
        val argon2Salt: ByteArray,
        val backupMlKemKeyPair: MlKemEngine.KeyPair? = null
    )

    /**
     * Derives all sovereign identity keys from a 64-byte seed.
     */
    fun deriveAll(seed: ByteArray): SovereignKeys {
        val mlDsaSeed = hkdfExpand(seed, SALT_ML_DSA, INFO_ML_DSA, 32)
        val mlDsaKp = MlDsaEngine.fromSeed(mlDsaSeed)
        SecureZeroizer.wipe(mlDsaSeed)

        val c25519Seed = hkdfExpand(seed, SALT_C25519, INFO_C25519, 32)
        val c25519Kp = Curve25519Engine.generateEd25519KeyPairFromSeed(c25519Seed)
        SecureZeroizer.wipe(c25519Seed)

        val argon2Salt = hkdfExpand(seed, SALT_PIN, INFO_PIN, 16)
        val backupKemKp = deriveBackupMlKemKeyPair(seed)

        return SovereignKeys(
            mlDsaMasterKeyPair = mlDsaKp,
            curve25519IdentityKeyPair = c25519Kp,
            argon2Salt = argon2Salt,
            backupMlKemKeyPair = backupKemKp
        )
    }

    /**
     * Deterministically derives a Category-5 ML-KEM-1024 backup encapsulation keypair
     * using HKDF-SHA3-512 over the 24-word Sovereign master seed.
     */
    fun deriveBackupMlKemKeyPair(seed: ByteArray): MlKemEngine.KeyPair {
        val pqSeed = PqTreeKemEngine.hkdfSha3_512(seed, SALT_PQ_BACKUP_KEM, INFO_PQ_BACKUP_KEM, 32)
        return try {
            MlKemEngine.fromSeed(pqSeed)
        } finally {
            SecureZeroizer.wipe(pqSeed)
        }
    }

    private fun hkdfExpand(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(length)
        hkdf.generateBytes(out, 0, length)
        return out
    }
}
