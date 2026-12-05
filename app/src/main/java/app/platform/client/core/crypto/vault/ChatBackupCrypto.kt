package app.platform.client.core.crypto.vault

import app.platform.client.core.database.dao.ContactRecord
import app.platform.client.core.database.dao.ConversationRecord
import app.platform.client.core.database.dao.MessageRecord
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
 * End-to-End Encrypted Chat Archive Codec (Uncompressed bucket-padded AES-256-GCM bound to accountId AAD).
 * Serializes local SQLCipher conversations, messages, and contacts for zero-knowledge
 * cloud upload and 6-digit PIN decryption onto a new device.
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
        val disappearingSeconds: Long = 0L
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
        val expiresAt: Long = 0L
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
        val messageCount: Int
    )

    private val BACKUP_V2_MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'B'.code.toByte(), '2'.code.toByte())
    private const val BACKUP_V2_HEADER_BYTES = 8
    private const val BACKUP_V2_MIN_BUCKET_BYTES = 16 * 1024
    private const val BACKUP_V2_POWER_CAP_BYTES = 1024 * 1024
    private const val BACKUP_V2_STEP_BYTES = 256 * 1024
    private const val MAX_LEGACY_DECOMPRESSED_BYTES = 32 * 1024 * 1024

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

    private fun padBackupPlaintextV2(jsonBytes: ByteArray): ByteArray {
        val totalLen = computePaddedContainerSize(jsonBytes.size)
        val container = ByteArray(totalLen)
        val bb = ByteBuffer.wrap(container)
        bb.put(BACKUP_V2_MAGIC)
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

    private fun unpadBackupPlaintextV2(container: ByteArray): ByteArray {
        require(container.size >= BACKUP_V2_HEADER_BYTES + 1) { "Corrupted v2 backup envelope." }
        for (i in BACKUP_V2_MAGIC.indices) {
            if (container[i] != BACKUP_V2_MAGIC[i]) {
                throw SecurityException("Invalid v2 backup framing magic.")
            }
        }
        val payloadLen = ByteBuffer.wrap(container, 4, 4).int
        require(payloadLen >= 0 && payloadLen <= container.size - BACKUP_V2_HEADER_BYTES - 1) {
            "Invalid v2 backup payload length: $payloadLen"
        }
        if (container[BACKUP_V2_HEADER_BYTES + payloadLen] != 0x80.toByte()) {
            throw SecurityException("Invalid v2 backup padding sentinel.")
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
        chatBackupKey: ByteArray
    ): EncryptedChatBackupResult {
        require(chatBackupKey.size == 32) { "Chat backup key must be 32 bytes" }
        val b64 = Base64.getEncoder()
        val now = System.currentTimeMillis()

        val activeMessages = messages.filter { it.expiresAt == 0L || it.expiresAt > now }
        val archive = ChatBackupArchive(
            formatVersion = 2,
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
                    disappearingSeconds = c.disappearingSeconds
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
                    expiresAt = m.expiresAt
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
        val paddedPlaintext = padBackupPlaintextV2(rawJsonBytes)

        val iv = ByteArray(GCM_IV_LEN)
        SecureRandom().nextBytes(iv)
        val cipherText = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(chatBackupKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD("LITHOQ_CHAT_BACKUP_V2:$accountId".toByteArray(StandardCharsets.UTF_8))
            cipher.doFinal(paddedPlaintext)
        } finally {
            SecureZeroizer.wipe(rawJsonBytes)
            SecureZeroizer.wipe(paddedPlaintext)
        }

        val blobBytes = ByteBuffer.allocate(iv.size + cipherText.size)
            .put(iv)
            .put(cipherText)
            .array()

        val shaHex = MessageDigest.getInstance("SHA-256")
            .digest(blobBytes)
            .joinToString("") { "%02x".format(it) }

        return EncryptedChatBackupResult(
            encryptedChatBlobBase64 = b64.encodeToString(blobBytes),
            blobSha256 = shaHex,
            conversationCount = archive.conversations.size,
            messageCount = archive.messages.size
        )
    }

    fun decryptChatArchive(
        accountId: String,
        encryptedChatBlobBase64: String,
        expectedSha256: String,
        chatBackupKey: ByteArray
    ): ChatBackupArchive {
        require(chatBackupKey.size == 32) { "Chat backup key must be 32 bytes" }
        val blobBytes = Base64.getDecoder().decode(encryptedChatBlobBase64.trim())
        require(blobBytes.size > GCM_IV_LEN) { "Encrypted chat backup blob is invalid or truncated." }

        if (expectedSha256.isNotBlank()) {
            val actualHex = MessageDigest.getInstance("SHA-256")
                .digest(blobBytes)
                .joinToString("") { "%02x".format(it) }
            require(actualHex.equals(expectedSha256.trim(), ignoreCase = true)) {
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
                unpadBackupPlaintextV2(decryptedPlaintext!!)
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
}
