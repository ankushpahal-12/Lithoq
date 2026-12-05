package app.platform.client.core.crypto

import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.database.dao.IdentityKeyRecord
import app.platform.client.core.database.dao.PeerIdentityTrustRecord
import app.platform.client.core.network.api.SovereignChunkCrypto
import app.platform.client.core.security.antiforensic.SecureZeroizer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic engine for E2EE circular User Profile & Group Avatars:
 * - HKDF-SHA256 separation of avatarEncKey (E2EE only), vaultReadToken, and ownerShredToken.
 * - Uniform 524,304 B single-chunk ciphertext padding (12B CSPRNG IV + 524,276B padded frame + 16B GCM tag)
 *   matching :8083's exact chunk cell size so avatar traffic is wire-indistinguishable.
 * - Context-bound AAD ("LITHOQ_AVATAR_V1|scope|targetId|version").
 * - Post-Quantum ML-DSA-44 descriptor signing & pinned trust verification.
 */
object SovereignAvatarCrypto {

    enum class AvatarScope {
        USER,
        GROUP
    }

    const val ROOT_KEY_BYTES = 32
    const val GCM_IV_BYTES = 12
    const val GCM_TAG_BYTES = 16
    const val GCM_TAG_BITS = 128
    const val AVATAR_CIPHER_CELL_BYTES = SovereignChunkCrypto.CHUNK_CIPHERTEXT_BYTES // 524,304 B
    const val AVATAR_PADDED_PLAIN_BYTES = AVATAR_CIPHER_CELL_BYTES - GCM_IV_BYTES - GCM_TAG_BYTES // 524,276 B
    const val MAX_AVATAR_IMAGE_BYTES = 262_144 // 256 KB stripped image ceiling

    private val secureRandom = SecureRandom()
    private val b64UrlNoPad = Base64.getUrlEncoder().withoutPadding()

    data class DerivedAvatarKeys(
        val rootKey: ByteArray,
        val avatarEncKey: ByteArray,
        val vaultReadToken: String,
        val downloadAuthVerifierHex: String,
        val ownerShredToken: String,
        val shredAuthVerifierHex: String
    ) {
        fun wipeSensitive() {
            SecureZeroizer.wipe(rootKey)
            SecureZeroizer.wipe(avatarEncKey)
        }
    }

    data class PreparedAvatarUpload(
        val blobId: String,
        val rootKey: ByteArray,
        val cipherBytes524304: ByteArray,
        val ciphertextSha256Hex: String,
        val plaintextSha256Hex: String,
        val downloadAuthVerifierHex: String,
        val ownerShredToken: String,
        val shredAuthVerifierHex: String,
        val descriptor: AvatarDescriptor
    )

    data class AvatarDescriptor(
        val scope: AvatarScope,
        val targetId: String,
        val signerAccountId: String,
        val version: Long,
        val blobId: String? = null,
        val rootKey: ByteArray = ByteArray(0),
        val ciphertextSha256: String = "",
        val plaintextSha256: String = "",
        val updatedAt: Long = System.currentTimeMillis(),
        val removed: Boolean = false,
        val signature: ByteArray = ByteArray(0)
    ) {
        fun serialize(): ByteArray {
            ByteArrayOutputStream().use { baos ->
                DataOutputStream(baos).use { dos ->
                    dos.writeByte(0x01)
                    dos.writeUTF(scope.name)
                    dos.writeUTF(targetId)
                    dos.writeUTF(signerAccountId)
                    dos.writeLong(version)
                    dos.writeBoolean(removed)
                    dos.writeUTF(blobId ?: "")
                    dos.writeShort(rootKey.size)
                    if (rootKey.isNotEmpty()) dos.write(rootKey)
                    dos.writeUTF(ciphertextSha256)
                    dos.writeUTF(plaintextSha256)
                    dos.writeLong(updatedAt)
                    dos.writeShort(signature.size)
                    if (signature.isNotEmpty()) dos.write(signature)
                    dos.flush()
                    return baos.toByteArray()
                }
            }
        }

        fun serializeForSigning(): ByteArray {
            ByteArrayOutputStream().use { baos ->
                DataOutputStream(baos).use { dos ->
                    dos.write("LITHOQ_AVATAR_DESCRIPTOR_SIG_V1".toByteArray(StandardCharsets.UTF_8))
                    dos.writeUTF(scope.name)
                    dos.writeUTF(targetId)
                    dos.writeUTF(signerAccountId)
                    dos.writeLong(version)
                    dos.writeBoolean(removed)
                    dos.writeUTF(blobId ?: "")
                    dos.writeUTF(ciphertextSha256.lowercase())
                    dos.writeUTF(plaintextSha256.lowercase())
                    dos.writeLong(updatedAt)
                    dos.flush()
                    return baos.toByteArray()
                }
            }
        }

        companion object {
            fun deserialize(bytes: ByteArray): AvatarDescriptor {
                ByteArrayInputStream(bytes).use { bais ->
                    DataInputStream(bais).use { dis ->
                        val ver = dis.readByte()
                        require(ver == 0x01.toByte()) { "Unsupported AvatarDescriptor version: $ver" }
                        val scope = AvatarScope.valueOf(dis.readUTF())
                        val targetId = dis.readUTF()
                        val signerAccountId = dis.readUTF()
                        val version = dis.readLong()
                        val removed = dis.readBoolean()
                        val blobId = dis.readUTF().takeIf { it.isNotBlank() }
                        val keyLen = dis.readShort().toInt() and 0xFFFF
                        require(keyLen <= 64) { "Invalid avatar root key length: $keyLen" }
                        val rootKey = ByteArray(keyLen).also { if (keyLen > 0) dis.readFully(it) }
                        val ciphertextSha256 = dis.readUTF()
                        val plaintextSha256 = dis.readUTF()
                        val updatedAt = dis.readLong()
                        val sigLen = dis.readShort().toInt() and 0xFFFF
                        require(sigLen <= 8192) { "Invalid avatar signature length: $sigLen" }
                        val signature = ByteArray(sigLen).also { if (sigLen > 0) dis.readFully(it) }
                        return AvatarDescriptor(
                            scope = scope,
                            targetId = targetId,
                            signerAccountId = signerAccountId,
                            version = version,
                            blobId = blobId,
                            rootKey = rootKey,
                            ciphertextSha256 = ciphertextSha256,
                            plaintextSha256 = plaintextSha256,
                            updatedAt = updatedAt,
                            removed = removed,
                            signature = signature
                        )
                    }
                }
            }
        }
    }

    fun generateRootKey(): ByteArray = ByteArray(ROOT_KEY_BYTES).also { secureRandom.nextBytes(it) }

    fun deriveKeys(rootKey32: ByteArray, blobUuid: UUID): DerivedAvatarKeys {
        require(rootKey32.size == ROOT_KEY_BYTES) { "avatarRootKey must be 32 bytes." }
        val salt = SovereignChunkCrypto.uuidToBytes(blobUuid)

        val encKey = SovereignChunkCrypto.hkdfSha256(
            ikm = rootKey32,
            salt = salt,
            info = "lithoq-avatar-enc-v1".toByteArray(StandardCharsets.UTF_8),
            length = ROOT_KEY_BYTES
        )
        val readCapBytes = SovereignChunkCrypto.hkdfSha256(
            ikm = rootKey32,
            salt = salt,
            info = "lithoq-avatar-read-cap-v1".toByteArray(StandardCharsets.UTF_8),
            length = ROOT_KEY_BYTES
        )
        val shredCapBytes = SovereignChunkCrypto.hkdfSha256(
            ikm = rootKey32,
            salt = salt,
            info = "lithoq-avatar-shred-cap-v1".toByteArray(StandardCharsets.UTF_8),
            length = ROOT_KEY_BYTES
        )
        return try {
            val readToken = b64UrlNoPad.encodeToString(readCapBytes)
            val shredToken = b64UrlNoPad.encodeToString(shredCapBytes)
            val downloadAuthVerifierHex = SovereignChunkCrypto.sha256Hex(
                readToken.toByteArray(StandardCharsets.UTF_8)
            )
            val shredAuthVerifierHex = SovereignChunkCrypto.sha256Hex(
                shredToken.toByteArray(StandardCharsets.UTF_8)
            )
            DerivedAvatarKeys(
                rootKey = rootKey32.copyOf(),
                avatarEncKey = encKey,
                vaultReadToken = readToken,
                downloadAuthVerifierHex = downloadAuthVerifierHex,
                ownerShredToken = shredToken,
                shredAuthVerifierHex = shredAuthVerifierHex
            )
        } finally {
            SecureZeroizer.wipe(readCapBytes)
            SecureZeroizer.wipe(shredCapBytes)
        }
    }

    fun buildContextAad(scope: AvatarScope, targetId: String, version: Long): ByteArray {
        return "LITHOQ_AVATAR_V1|${scope.name}|$targetId|$version".toByteArray(StandardCharsets.UTF_8)
    }

    /**
     * Encrypts and uniformly pads stripped avatar image bytes to exactly 524,304 B:
     *   [12B CSPRNG IV] || AES-256-GCM(encKey, IV, AAD, [4B len | imageBytes | randomPadding])
     */
    fun encryptAndPadAvatar(
        rootKey32: ByteArray,
        blobUuid: UUID,
        scope: AvatarScope,
        targetId: String,
        version: Long,
        cleanImageBytes: ByteArray
    ): ByteArray {
        require(cleanImageBytes.isNotEmpty() && cleanImageBytes.size <= MAX_AVATAR_IMAGE_BYTES) {
            "Avatar image size (${cleanImageBytes.size} B) outside 1..$MAX_AVATAR_IMAGE_BYTES B."
        }
        val derived = deriveKeys(rootKey32, blobUuid)
        val paddedPlain = ByteArray(AVATAR_PADDED_PLAIN_BYTES)
        val iv = ByteArray(GCM_IV_BYTES)
        try {
            secureRandom.nextBytes(paddedPlain)
            secureRandom.nextBytes(iv)
            ByteBuffer.wrap(paddedPlain, 0, 4).putInt(cleanImageBytes.size)
            System.arraycopy(cleanImageBytes, 0, paddedPlain, 4, cleanImageBytes.size)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(derived.avatarEncKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(buildContextAad(scope, targetId, version))
            val sealed = cipher.doFinal(paddedPlain)
            val output = ByteArray(GCM_IV_BYTES + sealed.size)
            System.arraycopy(iv, 0, output, 0, GCM_IV_BYTES)
            System.arraycopy(sealed, 0, output, GCM_IV_BYTES, sealed.size)
            check(output.size == AVATAR_CIPHER_CELL_BYTES) {
                "Unexpected padded avatar ciphertext size: ${output.size}"
            }
            return output
        } finally {
            SecureZeroizer.wipe(paddedPlain)
            SecureZeroizer.wipe(iv)
            derived.wipeSensitive()
        }
    }

    /**
     * Decrypts a 524,304 B avatar ciphertext, verifying context AAD, GCM tag, and exact embedded length.
     */
    fun decryptAndUnpadAvatar(
        rootKey32: ByteArray,
        blobUuid: UUID,
        scope: AvatarScope,
        targetId: String,
        version: Long,
        cipherBytes: ByteArray,
        expectedCiphertextSha256: String? = null,
        expectedPlaintextSha256: String? = null
    ): ByteArray {
        require(rootKey32.size == ROOT_KEY_BYTES) { "avatarRootKey must be 32 bytes." }
        require(cipherBytes.size == AVATAR_CIPHER_CELL_BYTES) {
            "Expected $AVATAR_CIPHER_CELL_BYTES B padded avatar cell, got ${cipherBytes.size}."
        }
        if (!expectedCiphertextSha256.isNullOrBlank()) {
            val actualCipherSha = SovereignChunkCrypto.sha256Hex(cipherBytes)
            val match = MessageDigest.isEqual(
                actualCipherSha.toByteArray(StandardCharsets.UTF_8),
                expectedCiphertextSha256.trim().lowercase().toByteArray(StandardCharsets.UTF_8)
            )
            if (!match) {
                throw SecurityException("Avatar ciphertext SHA-256 mismatch.")
            }
        }

        val derived = deriveKeys(rootKey32, blobUuid)
        val iv = cipherBytes.copyOfRange(0, GCM_IV_BYTES)
        val body = cipherBytes.copyOfRange(GCM_IV_BYTES, cipherBytes.size)
        var paddedPlain: ByteArray? = null
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(derived.avatarEncKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(buildContextAad(scope, targetId, version))
            paddedPlain = cipher.doFinal(body)
            require(paddedPlain.size == AVATAR_PADDED_PLAIN_BYTES) { "Invalid padded plain cell size." }

            val imageLen = ByteBuffer.wrap(paddedPlain, 0, 4).int
            if (imageLen !in 1..MAX_AVATAR_IMAGE_BYTES || 4 + imageLen > paddedPlain.size) {
                throw SecurityException("Corrupt embedded avatar length: $imageLen")
            }
            val plainImage = paddedPlain.copyOfRange(4, 4 + imageLen)
            if (!expectedPlaintextSha256.isNullOrBlank()) {
                val actualPlainSha = SovereignChunkCrypto.sha256Hex(plainImage)
                val match = MessageDigest.isEqual(
                    actualPlainSha.toByteArray(StandardCharsets.UTF_8),
                    expectedPlaintextSha256.trim().lowercase().toByteArray(StandardCharsets.UTF_8)
                )
                if (!match) {
                    SecureZeroizer.wipe(plainImage)
                    throw SecurityException("Avatar plaintext SHA-256 mismatch.")
                }
            }
            return plainImage
        } finally {
            paddedPlain?.let { SecureZeroizer.wipe(it) }
            SecureZeroizer.wipe(iv)
            derived.wipeSensitive()
        }
    }

    /**
     * Full helper producing padded 524,304 B ciphertext, HKDF verifiers, and ML-DSA-44 signed descriptor.
     */
    fun prepareUploadAndSign(
        scope: AvatarScope,
        targetId: String,
        signerAccountId: String,
        version: Long,
        cleanImageBytes: ByteArray,
        identityKeyRecord: IdentityKeyRecord
    ): PreparedAvatarUpload {
        val blobUuid = UUID.randomUUID()
        val blobId = blobUuid.toString()
        val rootKey = generateRootKey()
        val derived = deriveKeys(rootKey, blobUuid)
        try {
            val cipherBytes = encryptAndPadAvatar(
                rootKey32 = rootKey,
                blobUuid = blobUuid,
                scope = scope,
                targetId = targetId,
                version = version,
                cleanImageBytes = cleanImageBytes
            )
            val cipherSha = SovereignChunkCrypto.sha256Hex(cipherBytes)
            val plainSha = SovereignChunkCrypto.sha256Hex(cleanImageBytes)
            val unsigned = AvatarDescriptor(
                scope = scope,
                targetId = targetId,
                signerAccountId = signerAccountId,
                version = version,
                blobId = blobId,
                rootKey = rootKey.copyOf(),
                ciphertextSha256 = cipherSha,
                plaintextSha256 = plainSha,
                updatedAt = System.currentTimeMillis(),
                removed = false
            )
            val signed = signDescriptor(unsigned, identityKeyRecord)
            return PreparedAvatarUpload(
                blobId = blobId,
                rootKey = rootKey.copyOf(),
                cipherBytes524304 = cipherBytes,
                ciphertextSha256Hex = cipherSha,
                plaintextSha256Hex = plainSha,
                downloadAuthVerifierHex = derived.downloadAuthVerifierHex,
                ownerShredToken = derived.ownerShredToken,
                shredAuthVerifierHex = derived.shredAuthVerifierHex,
                descriptor = signed
            )
        } finally {
            SecureZeroizer.wipe(rootKey)
            derived.wipeSensitive()
        }
    }

    fun signDescriptor(
        descriptor: AvatarDescriptor,
        identityKeyRecord: IdentityKeyRecord
    ): AvatarDescriptor {
        val priv = identityKeyRecord.mldsaPrivateKey
            ?: throw SecurityException("Device ML-DSA-44 private key missing; cannot sign avatar descriptor.")
        val sig = MlDsaEngine.sign(
            message = descriptor.serializeForSigning(),
            privateKeyBytes = priv,
            publicKeyBytes = identityKeyRecord.mldsaPublicKey
        )
        return descriptor.copy(signature = sig)
    }

    /**
     * Verifies an inbound AvatarDescriptor's ML-DSA-44 signature strictly against pinned keys in
     * PeerIdentityTrustDao (never trusting unverified keys carried inline).
     */
    fun verifyDescriptor(
        descriptor: AvatarDescriptor,
        trustRecord: PeerIdentityTrustRecord?,
        verifiedFallbackPqcKey: ByteArray? = null
    ): Boolean {
        if (descriptor.signature.isEmpty()) return false
        val payload = descriptor.serializeForSigning()
        val pinnedKeys = listOfNotNull(
            trustRecord?.pqcIdentityKeyPublic?.takeIf { it.isNotEmpty() },
            trustRecord?.masterRecoveryPublicKey?.takeIf { it.isNotEmpty() },
            verifiedFallbackPqcKey?.takeIf { it.isNotEmpty() }
        )
        if (pinnedKeys.isEmpty()) return false
        return pinnedKeys.any { pub ->
            MlDsaEngine.verify(payload, descriptor.signature, pub)
        }
    }
}
