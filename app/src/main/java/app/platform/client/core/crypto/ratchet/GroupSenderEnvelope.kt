package app.platform.client.core.crypto.ratchet

import android.content.Context
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.network.api.JwksResponse
import app.platform.client.core.security.antiforensic.SecureZeroizer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets

/**
 * Authenticated inner sender envelope placed inside Post-Quantum TreeKEM MLS
 * group message plaintext ("LQGS") before AES-256-GCM encryption & 4KB chaff padding.
 *
 * Binds:
 * - senderAccountId, senderUsername, senderDisplayName
 * - sender Ed25519 identity key & optional identity-service Sealed Sender Certificate
 * - groupId, epoch, and sequenceNumber inside the signed canonical transcript
 *
 * Server blind group mailboxes (`deriveGroupMailboxIdHex`) remain zero-knowledge to `:8082`,
 * while group recipients can cryptographically verify the real sender without relay metadata.
 */
object GroupSenderEnvelope {

    private val MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'G'.code.toByte(), 'S'.code.toByte())
    private const val VERSION_V1: Byte = 0x01
    private val TRANSCRIPT_DOMAIN = "LITHOQ_TREEKEM_GROUP_SENDER_V1".toByteArray(StandardCharsets.UTF_8)

    // TreeKEM frame is 4096 bytes with 4-byte length prefix and 16-byte GCM tag.
    const val MAX_TREEKEM_PLAINTEXT_BYTES = PqTreeKemEngine.EXACT_FRAME_SIZE - 20

    data class VerifiedGroupSenderPayload(
        val senderAccountId: String,
        val senderUsername: String,
        val senderDisplayName: String,
        val senderEd25519PublicKey: ByteArray,
        val contentBytes: ByteArray,
        val isSignatureVerified: Boolean,
        val isCertificateVerified: Boolean
    )

    fun isEnvelope(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < MAGIC.size + 1) return false
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return false
        }
        return true
    }

    fun normalizeHandle(username: String, fallbackName: String, fallbackAccountId: String): String {
        val raw = username.trim()
        return when {
            raw.startsWith("@") && raw.length > 1 -> raw
            raw.isNotBlank() -> "@$raw"
            fallbackName.isNotBlank() -> "@${fallbackName.trim().lowercase().replace(Regex("\\s+"), "")}"
            else -> "@${fallbackAccountId.lowercase()}"
        }
    }

    fun seal(
        groupId: String,
        epoch: Long,
        sequenceNumber: Long,
        senderAccountId: String,
        senderUsername: String,
        senderDisplayName: String,
        contentBytes: ByteArray,
        ed25519PublicKey: ByteArray,
        ed25519PrivateKey: ByteArray,
        senderCertificate: ByteArray = ByteArray(0)
    ): ByteArray {
        require(senderAccountId.isNotBlank()) { "Sender account ID cannot be blank." }
        require(ed25519PublicKey.size == 32) { "Sender Ed25519 public key must be 32 bytes." }
        require(ed25519PrivateKey.size >= 32) { "Sender Ed25519 private key missing." }

        val cleanDisplayName = senderDisplayName.trim().take(96).ifBlank { senderAccountId }
        val cleanHandle = normalizeHandle(senderUsername, cleanDisplayName, senderAccountId).take(64)
        val transcript = buildTranscript(
            groupId = groupId,
            epoch = epoch,
            sequenceNumber = sequenceNumber,
            senderAccountId = senderAccountId.trim(),
            senderUsername = cleanHandle,
            senderDisplayName = cleanDisplayName,
            contentBytes = contentBytes
        )
        val signature = try {
            Curve25519Engine.signEd25519(transcript, ed25519PrivateKey)
        } finally {
            SecureZeroizer.zeroize(transcript)
        }

        val encodedWithCert = encodeEnvelope(
            senderAccountId = senderAccountId.trim(),
            senderUsername = cleanHandle,
            senderDisplayName = cleanDisplayName,
            ed25519PublicKey = ed25519PublicKey,
            senderCertificate = senderCertificate,
            signature = signature,
            contentBytes = contentBytes
        )
        if (encodedWithCert.size <= MAX_TREEKEM_PLAINTEXT_BYTES) {
            return encodedWithCert
        }

        if (senderCertificate.isNotEmpty()) {
            val encodedWithoutCert = encodeEnvelope(
                senderAccountId = senderAccountId.trim(),
                senderUsername = cleanHandle,
                senderDisplayName = cleanDisplayName,
                ed25519PublicKey = ed25519PublicKey,
                senderCertificate = ByteArray(0),
                signature = signature,
                contentBytes = contentBytes
            )
            if (encodedWithoutCert.size <= MAX_TREEKEM_PLAINTEXT_BYTES) {
                return encodedWithoutCert
            }
        }

        throw IllegalArgumentException("Group message exceeds maximum 4KB TreeKEM frame capacity.")
    }

    fun openAndVerify(
        context: Context?,
        groupId: String,
        epoch: Long,
        sequenceNumber: Long,
        decryptedBytes: ByteArray,
        trustedPeerKeyLookup: (accountId: String) -> ByteArray?,
        jwks: JwksResponse?,
        groupRosterAccountIds: Set<String> = emptySet()
    ): VerifiedGroupSenderPayload? {
        if (!isEnvelope(decryptedBytes)) return null
        if (decryptedBytes.size > PqTreeKemEngine.EXACT_FRAME_SIZE) return null

        return try {
            val dis = DataInputStream(ByteArrayInputStream(decryptedBytes))
            val magic = ByteArray(MAGIC.size)
            dis.readFully(magic)
            val version = dis.readByte()
            if (version != VERSION_V1) return null

            val senderAccountId = readShortString(dis, maxLen = 128)
            val senderUsername = readShortString(dis, maxLen = 128)
            val senderDisplayName = readShortString(dis, maxLen = 192)
            val senderEd25519Pub = readShortByteArray(dis, maxLen = 64)
            val senderCert = readShortByteArray(dis, maxLen = 2048)
            val signature = readShortByteArray(dis, maxLen = 128)
            val contentLen = dis.readInt()
            if (contentLen < 0 || contentLen > MAX_TREEKEM_PLAINTEXT_BYTES) return null
            val contentBytes = ByteArray(contentLen)
            dis.readFully(contentBytes)

            if (senderAccountId.isBlank() || signature.size != 64) {
                return VerifiedGroupSenderPayload(
                    senderAccountId = senderAccountId,
                    senderUsername = senderUsername,
                    senderDisplayName = senderDisplayName,
                    senderEd25519PublicKey = senderEd25519Pub,
                    contentBytes = contentBytes,
                    isSignatureVerified = false,
                    isCertificateVerified = false
                )
            }

            val cleanDisplayName = senderDisplayName.ifBlank { senderAccountId }
            val cleanHandle = normalizeHandle(senderUsername, cleanDisplayName, senderAccountId)
            val transcript = buildTranscript(
                groupId = groupId,
                epoch = epoch,
                sequenceNumber = sequenceNumber,
                senderAccountId = senderAccountId,
                senderUsername = cleanHandle,
                senderDisplayName = cleanDisplayName,
                contentBytes = contentBytes
            )

            val pinnedTrustKey = trustedPeerKeyLookup(senderAccountId)?.takeIf { it.size == 32 }
            val certVerified = if (senderCert.isNotEmpty() && jwks != null && senderEd25519Pub.size == 32) {
                SealedSenderCertificateManager.verifyCertificateToken(
                    context = context,
                    tokenBytes = senderCert,
                    expectedSenderAccountId = senderAccountId,
                    expectedSenderIdentityKeyPublic = senderEd25519Pub,
                    jwks = jwks
                )
            } else {
                null
            }

        val sigValid = try {
                when {
                    pinnedTrustKey != null -> {
                        val keyMatchesPin = senderEd25519Pub.isEmpty() || senderEd25519Pub.contentEquals(pinnedTrustKey)
                        keyMatchesPin && Curve25519Engine.verifyEd25519(transcript, signature, pinnedTrustKey)
                    }
                    certVerified != null -> {
                        Curve25519Engine.verifyEd25519(transcript, signature, certVerified.senderIdentityKeyPublic)
                    }
                    senderEd25519Pub.size == 32 -> {
                        val memberKnown = groupRosterAccountIds.isEmpty() ||
                            groupRosterAccountIds.any { it.equals(senderAccountId, ignoreCase = true) }
                        memberKnown && Curve25519Engine.verifyEd25519(transcript, signature, senderEd25519Pub)
                    }
                    else -> false
                }
            } finally {
                SecureZeroizer.zeroize(transcript)
            }

            VerifiedGroupSenderPayload(
                senderAccountId = senderAccountId,
                senderUsername = cleanHandle,
                senderDisplayName = cleanDisplayName,
                senderEd25519PublicKey = senderEd25519Pub,
                contentBytes = contentBytes,
                isSignatureVerified = sigValid,
                isCertificateVerified = certVerified != null
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun buildTranscript(
        groupId: String,
        epoch: Long,
        sequenceNumber: Long,
        senderAccountId: String,
        senderUsername: String,
        senderDisplayName: String,
        contentBytes: ByteArray
    ): ByteArray {
        val baos = ByteArrayOutputStream(256 + contentBytes.size)
        val dos = DataOutputStream(baos)
        dos.write(TRANSCRIPT_DOMAIN)
        writeLengthPrefixedString(dos, groupId)
        dos.writeLong(epoch)
        dos.writeLong(sequenceNumber)
        writeLengthPrefixedString(dos, senderAccountId)
        writeLengthPrefixedString(dos, senderUsername)
        writeLengthPrefixedString(dos, senderDisplayName)
        dos.writeInt(contentBytes.size)
        dos.write(contentBytes)
        dos.flush()
        return baos.toByteArray()
    }

    private fun encodeEnvelope(
        senderAccountId: String,
        senderUsername: String,
        senderDisplayName: String,
        ed25519PublicKey: ByteArray,
        senderCertificate: ByteArray,
        signature: ByteArray,
        contentBytes: ByteArray
    ): ByteArray {
        val baos = ByteArrayOutputStream(256 + senderCertificate.size + contentBytes.size)
        val dos = DataOutputStream(baos)
        dos.write(MAGIC)
        dos.writeByte(VERSION_V1.toInt())
        writeShortString(dos, senderAccountId)
        writeShortString(dos, senderUsername)
        writeShortString(dos, senderDisplayName)
        dos.writeShort(ed25519PublicKey.size)
        dos.write(ed25519PublicKey)
        dos.writeShort(senderCertificate.size)
        if (senderCertificate.isNotEmpty()) dos.write(senderCertificate)
        dos.writeShort(signature.size)
        dos.write(signature)
        dos.writeInt(contentBytes.size)
        dos.write(contentBytes)
        dos.flush()
        return baos.toByteArray()
    }

    private fun writeLengthPrefixedString(dos: DataOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        dos.writeInt(bytes.size)
        dos.write(bytes)
    }

    private fun writeShortString(dos: DataOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        dos.writeShort(bytes.size)
        dos.write(bytes)
    }

    private fun readShortString(dis: DataInputStream, maxLen: Int): String {
        val len = dis.readUnsignedShort()
        require(len <= maxLen) { "Invalid envelope string length: $len" }
        val buf = ByteArray(len)
        dis.readFully(buf)
        return String(buf, StandardCharsets.UTF_8)
    }

    private fun readShortByteArray(dis: DataInputStream, maxLen: Int): ByteArray {
        val len = dis.readUnsignedShort()
        require(len <= maxLen) { "Invalid envelope byte array length: $len" }
        val buf = ByteArray(len)
        if (len > 0) dis.readFully(buf)
        return buf
    }
}
