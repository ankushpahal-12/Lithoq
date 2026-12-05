package app.platform.client.core.crypto.vault

import app.platform.client.core.crypto.pin.Argon2idPinHasher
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

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        return cipher.doFinal(cipherText)
    }
}
