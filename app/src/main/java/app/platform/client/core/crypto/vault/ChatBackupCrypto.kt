package app.platform.client.core.crypto.vault

import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.ratchet.PqTreeKemEngine
import app.platform.client.core.crypto.transparency.ContinuityAndGossipCodec
import app.platform.client.core.database.dao.ContactRecord
import app.platform.client.core.database.dao.ConversationRecord
import app.platform.client.core.database.dao.MessageDao
import app.platform.client.core.database.dao.MessageRecord
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.bouncycastle.crypto.digests.SHA3Digest
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import app.platform.client.core.security.antiforensic.SecureZeroizer
import java.util.zip.GZIPInputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-End Encrypted Chat Archive Codec (LQB3):
 * - Per-backup 256-bit forward-isolated CEK_epoch derived from Master chatBackupKey + 32B epochNonce via HKDF-SHA3-512
 * - Self-framing LQB3 outer header (backupVersion + epochNonce) bound into AES-256-GCM AAD
 * - Post-quantum 256-bit collision-resistant SHA3-512 integrity verification
 * - Uncompressed bucket-padded plaintext frame (stops CRIME/BREACH & hides record counts)
 */
object ChatBackupCrypto {

    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    data class BackupContactDto(
        val lookupHashBase64: String,
        val encryptedPayloadBase64: String,
        val recipientAccountId: String? = null,
        val safetyNumber: String? = null,
        val isVerified: Boolean = false,
        val updatedAt: Long = 0L
    )

    @Serializable
    data class BackupConversationDto(
        val conversationId: String,
        val peerAccountId: String,
        val peerUsername: String,
        val peerDisplayName: String,
        val lastMessage: String,
        val lastTimestamp: Long,
        val unreadCount: Int,
        val isPinned: Boolean,
        val isMuted: Boolean,
        val safetyNumber: String,
        val isVerified: Boolean,
        val disappearingSeconds: Long = 0L,
        val isConfidential: Boolean = false
    )

    @Serializable
    data class BackupMessageDto(
        val messageId: String,
        val conversationId: String,
        val senderAccountId: String,
        val recipientAccountId: String,
        val content: String,
        val timestamp: Long,
        val status: String,
        val isOutgoing: Boolean,
        val sequenceNumber: Long,
        val isStarred: Boolean = false,
        val isPinned: Boolean = false,
        val replyToId: String? = null,
        val senderDisplayName: String? = null,
        val messageType: String = "TEXT",
        val expiresAt: Long = 0L,
        val isConfidential: Boolean = false
    )

    @Serializable
    data class ChatBackupArchive(
        val formatVersion: Int = 1,
        val accountId: String,
        val exportedAtMillis: Long,
        val conversations: List<BackupConversationDto>,
        val messages: List<BackupMessageDto>,
        val contacts: List<BackupContactDto>
    )

    data class EncryptedChatBackupResult(
        val encryptedChatBlobBase64: String,
        val blobSha256: String,
        val conversationCount: Int,
        val messageCount: Int,
        val formatVersion: Int = FORMAT_VERSION_V3,
        val backupVersion: Long = 1L,
        val epochNonceBase64: String = "",
        val blobSha3_512: String = ""
    )

    data class EncryptedChatBackupBytesResult(
        val blobBytes: ByteArray,
        val blobSha256: String,
        val conversationCount: Int,
        val messageCount: Int,
        val formatVersion: Int = FORMAT_VERSION_V3,
        val backupVersion: Long = 1L,
        val epochNonceBase64: String = "",
        val blobSha3_512: String = ""
    )

    const val FORMAT_VERSION_V2 = 2
    const val FORMAT_VERSION_V3 = 3
    private const val EPOCH_NONCE_BYTES = 32
    private const val LQB3_HEADER_FLAGS: Short = 0x0003
    private const val LQB3_OUTER_HEADER_BYTES = 4 + 2 + 8 + EPOCH_NONCE_BYTES

    private val BACKUP_V2_MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'B'.code.toByte(), '2'.code.toByte())
    private val BACKUP_V3_MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'B'.code.toByte(), '3'.code.toByte())
    private const val BACKUP_V2_HEADER_BYTES = 8
    private const val BACKUP_V2_MIN_BUCKET_BYTES = 16 * 1024
    private const val BACKUP_V2_POWER_CAP_BYTES = 1024 * 1024
    private const val BACKUP_V2_STEP_BYTES = 256 * 1024
    private const val MAX_LEGACY_DECOMPRESSED_BYTES = 32 * 1024 * 1024

    fun sha3_512Hex(data: ByteArray): String {
        val digest = SHA3Digest(512)
        digest.update(data, 0, data.size)
        val out = ByteArray(digest.digestSize)
        digest.doFinal(out, 0)
        return out.joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(data)
            .joinToString("") { "%02x".format(it) }

    fun deriveEpochContentKey(
        chatBackupKey: ByteArray,
        accountId: String,
        backupVersion: Long,
        epochNonce: ByteArray
    ): ByteArray {
        require(chatBackupKey.size == 32) { "Chat backup KDK must be 32 bytes" }
        require(epochNonce.size == EPOCH_NONCE_BYTES) { "epochNonce must be 32 bytes" }
        require(backupVersion >= 1L) { "backupVersion must be >= 1" }
        val canonicalAccount = accountId.trim().uppercase()
        require(canonicalAccount.isNotEmpty()) { "accountId cannot be blank" }
        return PqTreeKemEngine.hkdfSha3_512(
            ikm = chatBackupKey,
            salt = epochNonce,
            info = "LITHOQ_CHAT_BACKUP_V3|CEK|$canonicalAccount|$backupVersion",
            outputLength = 32
        )
    }

    internal fun buildV3Aad(accountId: String, backupVersion: Long, epochNonceBase64: String): ByteArray {
        val canonicalAccount = accountId.trim().uppercase()
        return "LITHOQ_CHAT_BACKUP_V3|$canonicalAccount|$backupVersion|${epochNonceBase64.trim()}"
            .toByteArray(StandardCharsets.UTF_8)
    }

    fun buildCanonicalManifestV3(
        accountId: String,
        backupVersion: Long,
        formatVersion: Int,
        epochNonceBase64: String,
        blobSha3_512Hex: String,
        conversationCount: Int,
        messageCount: Int,
        signerDeviceId: String,
        manifestTimestampMs: Long
    ): String {
        val canonicalAccount = accountId.trim().uppercase()
        val cleanDeviceId = signerDeviceId.trim()
        require(canonicalAccount.isNotEmpty()) { "accountId cannot be blank" }
        require(cleanDeviceId.isNotEmpty()) { "signerDeviceId cannot be blank" }
        require(manifestTimestampMs > 0L) { "manifestTimestampMs must be positive" }
        return listOf(
            "LITHOQ_BACKUP_MANIFEST_V3",
            canonicalAccount,
            backupVersion.toString(),
            formatVersion.toString(),
            epochNonceBase64.trim(),
            blobSha3_512Hex.trim().lowercase(),
            conversationCount.coerceAtLeast(0).toString(),
            messageCount.coerceAtLeast(0).toString(),
            cleanDeviceId,
            manifestTimestampMs.toString()
        ).joinToString("|")
    }

    fun buildCanonicalManifestV4(
        accountId: String,
        backupVersion: Long,
        formatVersion: Int,
        epochNonceBase64: String,
        blobSha3_512Hex: String,
        conversationCount: Int,
        messageCount: Int,
        signerDeviceId: String,
        manifestTimestampMs: Long,
        storageProvider: String
    ): String {
        val canonicalAccount = accountId.trim().uppercase()
        val cleanDeviceId = signerDeviceId.trim()
        val cleanProvider = storageProvider.trim().uppercase().ifEmpty { "POSTGRES_INLINE" }
        require(canonicalAccount.isNotEmpty()) { "accountId cannot be blank" }
        require(cleanDeviceId.isNotEmpty()) { "signerDeviceId cannot be blank" }
        require(manifestTimestampMs > 0L) { "manifestTimestampMs must be positive" }
        return listOf(
            "LITHOQ_BACKUP_MANIFEST_V4",
            canonicalAccount,
            backupVersion.toString(),
            formatVersion.toString(),
            epochNonceBase64.trim(),
            blobSha3_512Hex.trim().lowercase(),
            conversationCount.coerceAtLeast(0).toString(),
            messageCount.coerceAtLeast(0).toString(),
            cleanDeviceId,
            manifestTimestampMs.toString(),
            cleanProvider
        ).joinToString("|")
    }

    fun signManifestV3(
        accountId: String,
        backupVersion: Long,
        formatVersion: Int,
        epochNonceBase64: String,
        blobSha3_512Hex: String,
        conversationCount: Int,
        messageCount: Int,
        signerDeviceId: String,
        manifestTimestampMs: Long,
        mldsaPrivateKey: ByteArray,
        mldsaPublicKey: ByteArray? = null,
        storageProvider: String? = null
    ): String {
        require(mldsaPrivateKey.isNotEmpty()) { "Device ML-DSA-44 private key required to sign backup manifest." }
        val cleanProvider = storageProvider?.trim()?.takeIf { it.isNotEmpty() }
        val canonical = if (cleanProvider != null) {
            buildCanonicalManifestV4(
                accountId = accountId,
                backupVersion = backupVersion,
                formatVersion = formatVersion,
                epochNonceBase64 = epochNonceBase64,
                blobSha3_512Hex = blobSha3_512Hex,
                conversationCount = conversationCount,
                messageCount = messageCount,
                signerDeviceId = signerDeviceId,
                manifestTimestampMs = manifestTimestampMs,
                storageProvider = cleanProvider
            )
        } else {
            buildCanonicalManifestV3(
                accountId = accountId,
                backupVersion = backupVersion,
                formatVersion = formatVersion,
                epochNonceBase64 = epochNonceBase64,
                blobSha3_512Hex = blobSha3_512Hex,
                conversationCount = conversationCount,
                messageCount = messageCount,
                signerDeviceId = signerDeviceId,
                manifestTimestampMs = manifestTimestampMs
            )
        }
        val sig = MlDsaEngine.sign(
            message = canonical.toByteArray(StandardCharsets.UTF_8),
            privateKeyBytes = mldsaPrivateKey,
            publicKeyBytes = mldsaPublicKey
        )
        return Base64.getEncoder().encodeToString(sig)
    }

    fun verifyManifestV3(
        accountId: String,
        backupVersion: Long,
        formatVersion: Int,
        epochNonceBase64: String,
        blobSha3_512Hex: String,
        conversationCount: Int,
        messageCount: Int,
        signerDeviceId: String?,
        manifestTimestampMs: Long?,
        manifestMldsaSigBase64: String?,
        signerPqcIdentityKeyPublicBase64: String?,
        signerContinuitySignatureBase64: String? = null,
        signerIdentityKeyPublicBase64: String? = null,
        signerKyberIdentityKeyPublicBase64: String? = null,
        localMasterRecoveryPublicKey: ByteArray? = null,
        storageProvider: String? = null
    ) {
        val cleanDevice = signerDeviceId?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw SecurityException("LQB3 backup missing signerDeviceId.")
        val cleanTs = manifestTimestampMs?.takeIf { it > 0L }
            ?: throw SecurityException("LQB3 backup missing valid manifestTimestampMs.")
        val cleanSigB64 = manifestMldsaSigBase64?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw SecurityException("LQB3 backup missing ML-DSA-44 manifest signature.")
        val cleanPqcPubB64 = signerPqcIdentityKeyPublicBase64?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw SecurityException("LQB3 backup missing signer ML-DSA-44 public key.")

        val b64 = Base64.getDecoder()
        val sigBytes = try {
            b64.decode(cleanSigB64)
        } catch (_: IllegalArgumentException) {
            throw SecurityException("LQB3 backup manifest signature is malformed Base64.")
        }
        val pqcPubBytes = try {
            b64.decode(cleanPqcPubB64)
        } catch (_: IllegalArgumentException) {
            throw SecurityException("LQB3 backup signer ML-DSA-44 public key is malformed Base64.")
        }
        if (sigBytes.isEmpty() || pqcPubBytes.isEmpty()) {
            throw SecurityException("LQB3 backup ML-DSA-44 manifest signature or public key is empty.")
        }

        val cleanProvider = storageProvider?.trim()?.takeIf { it.isNotEmpty() }
        val v4Valid = cleanProvider != null && MlDsaEngine.verify(
            buildCanonicalManifestV4(
                accountId = accountId,
                backupVersion = backupVersion,
                formatVersion = formatVersion,
                epochNonceBase64 = epochNonceBase64,
                blobSha3_512Hex = blobSha3_512Hex,
                conversationCount = conversationCount,
                messageCount = messageCount,
                signerDeviceId = cleanDevice,
                manifestTimestampMs = cleanTs,
                storageProvider = cleanProvider
            ).toByteArray(StandardCharsets.UTF_8),
            sigBytes,
            pqcPubBytes
        )
        val v3Valid = !v4Valid && MlDsaEngine.verify(
            buildCanonicalManifestV3(
                accountId = accountId,
                backupVersion = backupVersion,
                formatVersion = formatVersion,
                epochNonceBase64 = epochNonceBase64,
                blobSha3_512Hex = blobSha3_512Hex,
                conversationCount = conversationCount,
                messageCount = messageCount,
                signerDeviceId = cleanDevice,
                manifestTimestampMs = cleanTs
            ).toByteArray(StandardCharsets.UTF_8),
            sigBytes,
            pqcPubBytes
        )
        if (!v4Valid && !v3Valid) {
            throw SecurityException("LQB3 backup ML-DSA-44 manifest signature verification failed.")
        }

        // If device continuity chain metadata & local Master Recovery public key are both present,
        // verify the offline trust chain MasterRecoveryPublicKey -> SignerDevicePqcIdentityKey.
        if (localMasterRecoveryPublicKey != null
            && localMasterRecoveryPublicKey.isNotEmpty()
            && !signerContinuitySignatureBase64.isNullOrBlank()
        ) {
            val ikPubB64 = signerIdentityKeyPublicBase64?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw SecurityException("LQB3 continuity verification missing signer identityKeyPublic.")
            val kyberPubB64 = signerKyberIdentityKeyPublicBase64?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw SecurityException("LQB3 continuity verification missing signer kyberIdentityKeyPublic.")
            val ikPub = b64.decode(ikPubB64)
            val kyberPub = b64.decode(kyberPubB64)
            val validContinuity = ContinuityAndGossipCodec.verifyDeviceContinuity(
                accountId = accountId,
                deviceId = cleanDevice,
                identityKeyPublic = ikPub,
                kyberIdentityKeyPublic = kyberPub,
                continuitySignatureBase64 = signerContinuitySignatureBase64,
                masterRecoveryPublicKey = localMasterRecoveryPublicKey,
                pqcIdentityKeyPublic = pqcPubBytes
            )
            if (!validContinuity) {
                throw SecurityException(
                    "LQB3 backup signer continuity signature failed verification against Master Recovery Public Key."
                )
            }
        }
    }

    /**
     * Rounds uncompressed v2 plaintext envelope length up to coarse power-of-2 / 256 KiB
     * buckets (>= 16 KiB) to conceal record sizes without pre-encryption compression.
     */
    fun computePaddedContainerSize(rawPayloadLength: Int): Int {
        require(rawPayloadLength >= 0) { "Payload length cannot be negative." }
        val minRequired = BACKUP_V2_HEADER_BYTES + rawPayloadLength + 1
        if (minRequired <= BACKUP_V2_MIN_BUCKET_BYTES) {
            return BACKUP_V2_MIN_BUCKET_BYTES
        }
        var bucket = BACKUP_V2_MIN_BUCKET_BYTES
        while (bucket < minRequired && bucket < BACKUP_V2_POWER_CAP_BYTES) {
            bucket = bucket shl 1
        }
        if (bucket >= minRequired) {
            return bucket
        }
        val remainder = (minRequired - BACKUP_V2_POWER_CAP_BYTES) % BACKUP_V2_STEP_BYTES
        return if (remainder == 0) {
            minRequired
        } else {
            minRequired + (BACKUP_V2_STEP_BYTES - remainder)
        }
    }

    private fun padBackupPlaintext(jsonBytes: ByteArray, magic: ByteArray): ByteArray {
        val totalLen = computePaddedContainerSize(jsonBytes.size)
        val container = ByteArray(totalLen)
        val bb = ByteBuffer.wrap(container)
        bb.put(magic)
        bb.putInt(jsonBytes.size)
        bb.put(jsonBytes)
        bb.put(0x80.toByte())
        val padLen = totalLen - bb.position()
        if (padLen > 0) {
            val randomPad = ByteArray(padLen)
            SecureRandom().nextBytes(randomPad)
            bb.put(randomPad)
            SecureZeroizer.wipe(randomPad)
        }
        return container
    }

    private fun unpadBackupPlaintext(container: ByteArray, expectedMagic: ByteArray): ByteArray {
        require(container.size >= BACKUP_V2_HEADER_BYTES + 1) { "Corrupted padded backup envelope." }
        for (i in expectedMagic.indices) {
            if (container[i] != expectedMagic[i]) {
                throw SecurityException("Invalid backup container framing magic.")
            }
        }
        val payloadLen = ByteBuffer.wrap(container, 4, 4).int
        require(payloadLen >= 0 && payloadLen <= container.size - BACKUP_V2_HEADER_BYTES - 1) {
            "Invalid backup container payload length: $payloadLen"
        }
        if (container[BACKUP_V2_HEADER_BYTES + payloadLen] != 0x80.toByte()) {
            throw SecurityException("Invalid backup container padding sentinel.")
        }
        return container.copyOfRange(BACKUP_V2_HEADER_BYTES, BACKUP_V2_HEADER_BYTES + payloadLen)
    }

    private fun boundedGzipDecompress(compressed: ByteArray, maxBytes: Int): ByteArray {
        GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val read = gzip.read(buf)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw SecurityException("Legacy backup exceeds maximum permitted decompressed size ($maxBytes bytes).")
                }
                out.write(buf, 0, read)
            }
            SecureZeroizer.wipe(buf)
            return out.toByteArray()
        }
    }

    fun encryptChatArchive(
        accountId: String,
        conversations: List<ConversationRecord>,
        messages: List<MessageRecord>,
        contacts: List<ContactRecord>,
        chatBackupKey: ByteArray,
        backupVersion: Long = 1L,
        epochNonce: ByteArray? = null,
        random: SecureRandom = SecureRandom()
    ): EncryptedChatBackupResult {
        val raw = encryptChatArchiveBytes(
            accountId = accountId,
            conversations = conversations,
            messages = messages,
            contacts = contacts,
            chatBackupKey = chatBackupKey,
            backupVersion = backupVersion,
            epochNonce = epochNonce,
            random = random
        )
        return EncryptedChatBackupResult(
            encryptedChatBlobBase64 = Base64.getEncoder().encodeToString(raw.blobBytes),
            blobSha256 = raw.blobSha256,
            conversationCount = raw.conversationCount,
            messageCount = raw.messageCount,
            formatVersion = raw.formatVersion,
            backupVersion = raw.backupVersion,
            epochNonceBase64 = raw.epochNonceBase64,
            blobSha3_512 = raw.blobSha3_512
        )
    }

    fun encryptChatArchiveBytes(
        accountId: String,
        conversations: List<ConversationRecord>,
        messages: List<MessageRecord>,
        contacts: List<ContactRecord>,
        chatBackupKey: ByteArray,
        backupVersion: Long = 1L,
        epochNonce: ByteArray? = null,
        random: SecureRandom = SecureRandom()
    ): EncryptedChatBackupBytesResult {
        require(chatBackupKey.size == 32) { "Chat backup key must be 32 bytes" }
        require(backupVersion >= 1L) { "backupVersion must be >= 1" }
        val actualEpochNonce = if (epochNonce != null) {
            require(epochNonce.size == EPOCH_NONCE_BYTES) { "epochNonce must be 32 bytes" }
            epochNonce.copyOf()
        } else {
            ByteArray(EPOCH_NONCE_BYTES).also { random.nextBytes(it) }
        }
        val b64 = Base64.getEncoder()
        val epochNonceB64 = b64.encodeToString(actualEpochNonce)
        val now = System.currentTimeMillis()

        val activeMessages = messages.filter {
            MessageDao.isMessageIncludedInBackup(it.content, it.expiresAt, now)
        }
        val archive = ChatBackupArchive(
            formatVersion = FORMAT_VERSION_V3,
            accountId = accountId,
            exportedAtMillis = now,
            conversations = conversations.map { c ->
                BackupConversationDto(
                    conversationId = c.conversationId,
                    peerAccountId = c.peerAccountId,
                    peerUsername = c.peerUsername,
                    peerDisplayName = c.peerDisplayName,
                    lastMessage = c.lastMessage,
                    lastTimestamp = c.lastTimestamp,
                    unreadCount = c.unreadCount,
                    isPinned = c.isPinned,
                    isMuted = c.isMuted,
                    safetyNumber = c.safetyNumber,
                    isVerified = c.isVerified,
                    disappearingSeconds = c.disappearingSeconds,
                    isConfidential = c.isConfidential
                )
            },
            messages = activeMessages.map { m ->
                BackupMessageDto(
                    messageId = m.messageId,
                    conversationId = m.conversationId,
                    senderAccountId = m.senderAccountId,
                    recipientAccountId = m.recipientAccountId,
                    content = m.content,
                    timestamp = m.timestamp,
                    status = m.status,
                    isOutgoing = m.isOutgoing,
                    sequenceNumber = m.sequenceNumber,
                    isStarred = m.isStarred,
                    isPinned = m.isPinned,
                    replyToId = m.replyToId,
                    senderDisplayName = m.senderDisplayName,
                    messageType = m.messageType,
                    expiresAt = m.expiresAt,
                    isConfidential = m.isConfidential
                )
            },
            contacts = contacts.map { ct ->
                BackupContactDto(
                    lookupHashBase64 = b64.encodeToString(ct.lookupHash),
                    encryptedPayloadBase64 = b64.encodeToString(ct.encryptedPayload),
                    recipientAccountId = ct.recipientAccountId,
                    safetyNumber = ct.safetyNumber,
                    isVerified = ct.isVerified,
                    updatedAt = ct.updatedAt
                )
            }
        )

        val rawJsonBytes = json.encodeToString(archive).toByteArray(StandardCharsets.UTF_8)
        val paddedPlaintext = padBackupPlaintext(rawJsonBytes, BACKUP_V3_MAGIC)
        val iv = ByteArray(GCM_IV_LEN).also { random.nextBytes(it) }
        var cekEpoch: ByteArray? = null
        val cipherText = try {
            cekEpoch = deriveEpochContentKey(chatBackupKey, accountId, backupVersion, actualEpochNonce)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(cekEpoch, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(buildV3Aad(accountId, backupVersion, epochNonceB64))
            cipher.doFinal(paddedPlaintext)
        } finally {
            cekEpoch?.let { SecureZeroizer.wipe(it) }
            SecureZeroizer.wipe(rawJsonBytes)
            SecureZeroizer.wipe(paddedPlaintext)
        }

        val blobBytes = try {
            ByteBuffer.allocate(LQB3_OUTER_HEADER_BYTES + iv.size + cipherText.size)
                .put(BACKUP_V3_MAGIC)
                .putShort(LQB3_HEADER_FLAGS)
                .putLong(backupVersion)
                .put(actualEpochNonce)
                .put(iv)
                .put(cipherText)
                .array()
        } finally {
            SecureZeroizer.wipe(actualEpochNonce)
        }

        val sha256Hex = sha256Hex(blobBytes)
        val sha3_512Hex = sha3_512Hex(blobBytes)

        return EncryptedChatBackupBytesResult(
            blobBytes = blobBytes,
            blobSha256 = sha256Hex,
            conversationCount = archive.conversations.size,
            messageCount = archive.messages.size,
            formatVersion = FORMAT_VERSION_V3,
            backupVersion = backupVersion,
            epochNonceBase64 = epochNonceB64,
            blobSha3_512 = sha3_512Hex
        )
    }

    /**
     * Verifies LQB3 outer header framing, SHA3-512 ciphertext digest, and ML-DSA-44 manifest
     * signature offline BEFORE calling /oprf-evaluate (zero PIN attempts burned on bad files).
     */
    fun preVerifyExternalLqb3Blob(
        accountId: String,
        blobBytes: ByteArray,
        expectedBackupVersion: Long,
        expectedFormatVersion: Int,
        epochNonceBase64: String?,
        expectedSha3_512: String?,
        conversationCount: Int,
        messageCount: Int,
        signerDeviceId: String?,
        manifestTimestampMs: Long?,
        manifestMldsaSigBase64: String?,
        signerPqcIdentityKeyPublicBase64: String?,
        signerContinuitySignatureBase64: String? = null,
        signerIdentityKeyPublicBase64: String? = null,
        signerKyberIdentityKeyPublicBase64: String? = null,
        localMasterRecoveryPublicKey: ByteArray? = null,
        storageProvider: String? = null
    ) {
        require(expectedFormatVersion >= FORMAT_VERSION_V3) {
            "External storage requires formatVersion >= LQB3."
        }
        val cleanNonceB64 = epochNonceBase64?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw SecurityException("LQB3 backup manifest missing epochNonceBase64.")
        val cleanSha3Hex = expectedSha3_512?.trim()?.takeIf { it.length == 128 }
            ?: throw SecurityException("LQB3 backup manifest missing SHA3-512 integrity digest.")
        val expectedNonceBytes = Base64.getDecoder().decode(cleanNonceB64)
        require(expectedNonceBytes.size == EPOCH_NONCE_BYTES) { "LQB3 epochNonce must decode to 32 bytes." }

        try {
            val actualSha3Hex = sha3_512Hex(blobBytes)
            if (!MessageDigest.isEqual(
                    actualSha3Hex.lowercase().toByteArray(StandardCharsets.UTF_8),
                    cleanSha3Hex.lowercase().toByteArray(StandardCharsets.UTF_8)
                )
            ) {
                throw SecurityException("Encrypted chat backup integrity check (SHA3-512) failed.")
            }

            require(blobBytes.size > LQB3_OUTER_HEADER_BYTES + GCM_IV_LEN + (GCM_TAG_BITS / 8)) {
                "LQB3 encrypted backup container is truncated."
            }
            for (i in BACKUP_V3_MAGIC.indices) {
                if (blobBytes[i] != BACKUP_V3_MAGIC[i]) {
                    throw SecurityException("Invalid LQB3 container magic header.")
                }
            }
            val bb = ByteBuffer.wrap(blobBytes, 4, LQB3_OUTER_HEADER_BYTES - 4)
            val flags = bb.short
            val headerVersion = bb.long
            val headerNonce = ByteArray(EPOCH_NONCE_BYTES).also { bb.get(it) }
            try {
                if (flags != LQB3_HEADER_FLAGS) {
                    throw SecurityException("Unsupported LQB3 container flags.")
                }
                if (headerVersion != expectedBackupVersion) {
                    throw SecurityException("LQB3 backup version mismatch (anti-rollback check failed).")
                }
                if (!MessageDigest.isEqual(headerNonce, expectedNonceBytes)) {
                    throw SecurityException("LQB3 epochNonce header mismatch.")
                }
            } finally {
                SecureZeroizer.wipe(headerNonce)
            }

            verifyManifestV3(
                accountId = accountId,
                backupVersion = expectedBackupVersion,
                formatVersion = expectedFormatVersion,
                epochNonceBase64 = cleanNonceB64,
                blobSha3_512Hex = cleanSha3Hex,
                conversationCount = conversationCount,
                messageCount = messageCount,
                signerDeviceId = signerDeviceId,
                manifestTimestampMs = manifestTimestampMs,
                manifestMldsaSigBase64 = manifestMldsaSigBase64,
                signerPqcIdentityKeyPublicBase64 = signerPqcIdentityKeyPublicBase64,
                signerContinuitySignatureBase64 = signerContinuitySignatureBase64,
                signerIdentityKeyPublicBase64 = signerIdentityKeyPublicBase64,
                signerKyberIdentityKeyPublicBase64 = signerKyberIdentityKeyPublicBase64,
                localMasterRecoveryPublicKey = localMasterRecoveryPublicKey,
                storageProvider = storageProvider
            )
        } finally {
            SecureZeroizer.wipe(expectedNonceBytes)
        }
    }

    fun decryptChatArchiveBytes(
        accountId: String,
        blobBytes: ByteArray,
        expectedSha256: String,
        chatBackupKey: ByteArray,
        formatVersion: Int = FORMAT_VERSION_V2,
        expectedBackupVersion: Long = 1L,
        epochNonceBase64: String? = null,
        expectedSha3_512: String? = null
    ): ChatBackupArchive {
        require(chatBackupKey.size == 32) { "Chat backup key must be 32 bytes" }
        require(blobBytes.size > GCM_IV_LEN) { "Encrypted chat backup blob is invalid or truncated." }

        val isLqb3 = formatVersion >= FORMAT_VERSION_V3
            || !epochNonceBase64.isNullOrBlank()
            || !expectedSha3_512.isNullOrBlank()
        if (isLqb3) {
            return decryptChatArchiveLqb3(
                accountId = accountId,
                blobBytes = blobBytes,
                chatBackupKey = chatBackupKey,
                expectedBackupVersion = expectedBackupVersion,
                epochNonceBase64 = epochNonceBase64,
                expectedSha3_512 = expectedSha3_512
            )
        }

        if (blobBytes.size >= BACKUP_V3_MAGIC.size
            && BACKUP_V3_MAGIC.indices.all { blobBytes[it] == BACKUP_V3_MAGIC[it] }
        ) {
            throw SecurityException("LQB3 downgrade blocked: cannot decrypt LQB3 backup as legacy format.")
        }

        if (expectedSha256.isNotBlank()) {
            val actualHex = sha256Hex(blobBytes)
            require(
                MessageDigest.isEqual(
                    actualHex.lowercase().toByteArray(StandardCharsets.UTF_8),
                    expectedSha256.trim().lowercase().toByteArray(StandardCharsets.UTF_8)
                )
            ) {
                "Encrypted chat backup integrity check (SHA-256) failed."
            }
        }

        val bb = ByteBuffer.wrap(blobBytes)
        val iv = ByteArray(GCM_IV_LEN)
        bb.get(iv)
        val ct = ByteArray(bb.remaining())
        bb.get(ct)

        val keySpec = SecretKeySpec(chatBackupKey, "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        var decryptedPlaintext: ByteArray? = null
        var jsonBytes: ByteArray? = null
        try {
            val isV2 = try {
                cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.updateAAD("LITHOQ_CHAT_BACKUP_V2:$accountId".toByteArray(StandardCharsets.UTF_8))
                decryptedPlaintext = cipher.doFinal(ct)
                true
            } catch (_: AEADBadTagException) {
                cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.updateAAD("LITHOQ_CHAT_BACKUP_V1:$accountId".toByteArray(StandardCharsets.UTF_8))
                decryptedPlaintext = cipher.doFinal(ct)
                false
            }

            jsonBytes = if (isV2) {
                unpadBackupPlaintext(decryptedPlaintext!!, BACKUP_V2_MAGIC)
            } else {
                boundedGzipDecompress(decryptedPlaintext!!, MAX_LEGACY_DECOMPRESSED_BYTES)
            }
            val jsonText = String(jsonBytes, StandardCharsets.UTF_8)
            val archive = json.decodeFromString<ChatBackupArchive>(jsonText)
            require(archive.accountId == accountId) { "Backup archive account mismatch." }
            return archive
        } finally {
            decryptedPlaintext?.let { SecureZeroizer.wipe(it) }
            jsonBytes?.let { SecureZeroizer.wipe(it) }
        }
    }

    fun decryptChatArchive(
        accountId: String,
        encryptedChatBlobBase64: String,
        expectedSha256: String,
        chatBackupKey: ByteArray,
        formatVersion: Int = FORMAT_VERSION_V2,
        expectedBackupVersion: Long = 1L,
        epochNonceBase64: String? = null,
        expectedSha3_512: String? = null
    ): ChatBackupArchive {
        val blobBytes = Base64.getDecoder().decode(encryptedChatBlobBase64.trim())
        return decryptChatArchiveBytes(
            accountId = accountId,
            blobBytes = blobBytes,
            expectedSha256 = expectedSha256,
            chatBackupKey = chatBackupKey,
            formatVersion = formatVersion,
            expectedBackupVersion = expectedBackupVersion,
            epochNonceBase64 = epochNonceBase64,
            expectedSha3_512 = expectedSha3_512
        )
    }

    private fun decryptChatArchiveLqb3(
        accountId: String,
        blobBytes: ByteArray,
        chatBackupKey: ByteArray,
        expectedBackupVersion: Long,
        epochNonceBase64: String?,
        expectedSha3_512: String?
    ): ChatBackupArchive {
        val cleanNonceB64 = epochNonceBase64?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw SecurityException("LQB3 backup missing epochNonce metadata.")
        val cleanSha3Hex = expectedSha3_512?.trim()
            ?.takeIf { it.length == 128 }
            ?: throw SecurityException("LQB3 backup missing valid SHA3-512 integrity digest.")
        val expectedNonceBytes = Base64.getDecoder().decode(cleanNonceB64)
        require(expectedNonceBytes.size == EPOCH_NONCE_BYTES) {
            "LQB3 epochNonce must decode to 32 bytes."
        }
        require(expectedBackupVersion >= 1L) { "LQB3 expectedBackupVersion must be >= 1." }

        val actualSha3Hex = sha3_512Hex(blobBytes)
        if (!MessageDigest.isEqual(
                actualSha3Hex.lowercase().toByteArray(StandardCharsets.UTF_8),
                cleanSha3Hex.lowercase().toByteArray(StandardCharsets.UTF_8)
            )
        ) {
            throw SecurityException("Encrypted chat backup integrity check (SHA3-512) failed.")
        }

        require(blobBytes.size > LQB3_OUTER_HEADER_BYTES + GCM_IV_LEN + (GCM_TAG_BITS / 8)) {
            "LQB3 encrypted backup container is truncated."
        }
        for (i in BACKUP_V3_MAGIC.indices) {
            if (blobBytes[i] != BACKUP_V3_MAGIC[i]) {
                throw SecurityException("Invalid LQB3 container magic header.")
            }
        }

        val bb = ByteBuffer.wrap(blobBytes, 4, blobBytes.size - 4)
        val flags = bb.short
        val headerVersion = bb.long
        val headerNonce = ByteArray(EPOCH_NONCE_BYTES).also { bb.get(it) }
        if (flags != LQB3_HEADER_FLAGS) {
            throw SecurityException("Unsupported LQB3 container flags.")
        }
        if (headerVersion != expectedBackupVersion) {
            throw SecurityException("LQB3 backup version mismatch (anti-rollback check failed).")
        }
        if (!MessageDigest.isEqual(headerNonce, expectedNonceBytes)) {
            throw SecurityException("LQB3 epochNonce header mismatch.")
        }

        val iv = ByteArray(GCM_IV_LEN).also { bb.get(it) }
        val ct = ByteArray(bb.remaining()).also { bb.get(it) }

        var cekEpoch: ByteArray? = null
        var decryptedPlaintext: ByteArray? = null
        var jsonBytes: ByteArray? = null
        try {
            cekEpoch = deriveEpochContentKey(chatBackupKey, accountId, expectedBackupVersion, expectedNonceBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(cekEpoch, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(buildV3Aad(accountId, expectedBackupVersion, cleanNonceB64))
            val plain = cipher.doFinal(ct).also { decryptedPlaintext = it }

            jsonBytes = unpadBackupPlaintext(plain, BACKUP_V3_MAGIC)
            val archive = json.decodeFromString<ChatBackupArchive>(String(jsonBytes, StandardCharsets.UTF_8))
            require(archive.formatVersion >= FORMAT_VERSION_V3) {
                "LQB3 inner archive version downgrade rejected."
            }
            require(archive.accountId.equals(accountId.trim(), ignoreCase = true)) {
                "LQB3 backup archive account mismatch."
            }
            return archive
        } finally {
            cekEpoch?.let { SecureZeroizer.wipe(it) }
            SecureZeroizer.wipe(expectedNonceBytes)
            SecureZeroizer.wipe(headerNonce)
            decryptedPlaintext?.let { SecureZeroizer.wipe(it) }
            jsonBytes?.let { SecureZeroizer.wipe(it) }
        }
    }
}
