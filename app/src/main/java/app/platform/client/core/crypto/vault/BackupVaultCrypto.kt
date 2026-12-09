package app.platform.client.core.crypto.vault

import app.platform.client.core.crypto.pin.Argon2idPinHasher
import app.platform.client.core.crypto.ratchet.PqTreeKemEngine
import app.platform.client.core.security.antiforensic.SecureZeroizer
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sovereign Master Backup Key Vault Cryptographic Engine.
 *
 * Implements client-side zero-knowledge key escrow for recovery:
 * 1. Derives 256-bit AES key from user's 6-digit PIN and a 16-byte random salt using Argon2id.
 * 2. Wraps the 64-byte sovereign seed with AES-256-GCM (12-byte random IV, 128-bit auth tag).
 * 3. Prepends the IV to ciphertext: [IV (12 bytes) | CipherText + Tag].
 * 4. Produces Base64-encoded strings for backend escrow via BackupKeyVaultService.
 */
object BackupVaultCrypto {

    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_LENGTH_BITS = 128
    private const val SALT_LENGTH = 16

    data class WrappedVaultResult(
        val wrappedBackupKeyBase64: String,
        val backupSaltBase64: String
    )

    /**
     * Wraps the sovereign master seed (64 bytes) using the user's 6-digit PIN.
     */
    fun wrapMasterSeed(
        masterSeed: ByteArray,
        pin: String,
        random: SecureRandom = SecureRandom()
    ): WrappedVaultResult {
        require(pin.matches(Regex("^[0-9]{6}$"))) { "PIN must be strictly 6 numeric digits" }
        require(masterSeed.isNotEmpty()) { "Master seed cannot be empty" }

        val salt = ByteArray(SALT_LENGTH)
        random.nextBytes(salt)

        val aesKeyBytes = Argon2idPinHasher.hashPin(pin, salt)
        val secretKey = SecretKeySpec(aesKeyBytes, "AES")

        val iv = ByteArray(GCM_IV_LENGTH)
        random.nextBytes(iv)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val cipherText = cipher.doFinal(masterSeed)

        val payload = ByteBuffer.allocate(iv.size + cipherText.size)
            .put(iv)
            .put(cipherText)
            .array()

        val b64 = Base64.getEncoder()
        return WrappedVaultResult(
            wrappedBackupKeyBase64 = b64.encodeToString(payload),
            backupSaltBase64 = b64.encodeToString(salt)
        )
    }

    /**
     * Unwraps and recovers the sovereign master seed given the 6-digit PIN, salt, and wrapped payload.
     */
    fun unwrapMasterSeed(
        wrappedBackupKeyBase64: String,
        backupSaltBase64: String,
        pin: String
    ): ByteArray {
        require(pin.matches(Regex("^[0-9]{6}$"))) { "PIN must be strictly 6 numeric digits" }

        val b64 = Base64.getDecoder()
        val payload = b64.decode(wrappedBackupKeyBase64.trim())
        val salt = b64.decode(backupSaltBase64.trim())

        require(payload.size > GCM_IV_LENGTH) { "Invalid wrapped payload size" }

        val aesKeyBytes = Argon2idPinHasher.hashPin(pin, salt)
        val secretKey = SecretKeySpec(aesKeyBytes, "AES")

        val buffer = ByteBuffer.wrap(payload)
        val iv = ByteArray(GCM_IV_LENGTH)
        buffer.get(iv)
        val cipherText = ByteArray(buffer.remaining())
        buffer.get(cipherText)

        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            cipher.doFinal(cipherText)
        } finally {
            SecureZeroizer.wipe(aesKeyBytes)
            SecureZeroizer.wipe(salt)
        }
    }

    /**
     * Enclave OPRF v2 wrapping: combines Argon2id(PIN, salt) + 256-bit Enclave OPRF secret
     * (+ optional 256-bit recovery factor / Passkey PRF secret) via HKDF-SHA3-512 before AES-256-GCM.
     */
    fun wrapMasterSeedV2(
        masterSeed: ByteArray,
        pin: String,
        oprfKeyWrapSecret: ByteArray,
        optionalRecoveryFactor: ByteArray? = null,
        random: SecureRandom = SecureRandom()
    ): WrappedVaultResult {
        require(pin.matches(Regex("^[0-9]{6}$"))) { "PIN must be strictly 6 numeric digits" }
        require(masterSeed.isNotEmpty()) { "Master seed cannot be empty" }
        require(oprfKeyWrapSecret.size == 32) { "OPRF secret must be 32 bytes." }

        val salt = ByteArray(SALT_LENGTH).also { random.nextBytes(it) }
        val argonKey = Argon2idPinHasher.hashPin(pin, salt)
        val combinedAesKey = deriveStretchedVaultKey(argonKey, oprfKeyWrapSecret, optionalRecoveryFactor)
        val iv = ByteArray(GCM_IV_LENGTH).also { random.nextBytes(it) }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(combinedAesKey, "AES"), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            val cipherText = cipher.doFinal(masterSeed)

            val payload = ByteBuffer.allocate(iv.size + cipherText.size)
                .put(iv)
                .put(cipherText)
                .array()
            val b64 = Base64.getEncoder()
            WrappedVaultResult(
                wrappedBackupKeyBase64 = b64.encodeToString(payload),
                backupSaltBase64 = b64.encodeToString(salt)
            )
        } finally {
            SecureZeroizer.wipe(argonKey)
            SecureZeroizer.wipe(combinedAesKey)
            SecureZeroizer.wipe(iv)
        }
    }

    /**
     * Unwraps an Enclave OPRF v2 Master Seed envelope using Argon2id(PIN, salt) + OPRF secret.
     */
    fun unwrapMasterSeedV2(
        wrappedBackupKeyBase64: String,
        backupSaltBase64: String,
        pin: String,
        oprfKeyWrapSecret: ByteArray,
        optionalRecoveryFactor: ByteArray? = null
    ): ByteArray {
        require(pin.matches(Regex("^[0-9]{6}$"))) { "PIN must be strictly 6 numeric digits" }
        require(oprfKeyWrapSecret.size == 32) { "OPRF secret must be 32 bytes." }

        val b64 = Base64.getDecoder()
        val payload = b64.decode(wrappedBackupKeyBase64.trim())
        val salt = b64.decode(backupSaltBase64.trim())
        require(payload.size > GCM_IV_LENGTH) { "Invalid wrapped payload size" }

        val argonKey = Argon2idPinHasher.hashPin(pin, salt)
        val combinedAesKey = deriveStretchedVaultKey(argonKey, oprfKeyWrapSecret, optionalRecoveryFactor)
        return try {
            val buffer = ByteBuffer.wrap(payload)
            val iv = ByteArray(GCM_IV_LENGTH)
            buffer.get(iv)
            val cipherText = ByteArray(buffer.remaining())
            buffer.get(cipherText)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(combinedAesKey, "AES"), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            cipher.doFinal(cipherText)
        } finally {
            SecureZeroizer.wipe(argonKey)
            SecureZeroizer.wipe(combinedAesKey)
            SecureZeroizer.wipe(salt)
        }
    }

    private fun deriveStretchedVaultKey(
        argonKey: ByteArray,
        oprfKeyWrapSecret: ByteArray,
        optionalRecoveryFactor: ByteArray?
    ): ByteArray {
        val extraLen = optionalRecoveryFactor?.size ?: 0
        val ikm = ByteArray(argonKey.size + oprfKeyWrapSecret.size + extraLen)
        System.arraycopy(argonKey, 0, ikm, 0, argonKey.size)
        System.arraycopy(oprfKeyWrapSecret, 0, ikm, argonKey.size, oprfKeyWrapSecret.size)
        if (optionalRecoveryFactor != null && extraLen > 0) {
            System.arraycopy(optionalRecoveryFactor, 0, ikm, argonKey.size + oprfKeyWrapSecret.size, extraLen)
        }
        return try {
            PqTreeKemEngine.hkdfSha3_512(ikm, null, "LITHOQ-VAULT-OPRF-WRAP-V2", 32)
        } finally {
            SecureZeroizer.wipe(ikm)
        }
    }
}
