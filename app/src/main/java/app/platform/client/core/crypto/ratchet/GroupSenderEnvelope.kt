package app.platform.client.core.crypto.ratchet

import android.content.Context
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.network.api.JwksResponse
import app.platform.client.core.network.transport.SignedManifestVerifier
import app.platform.client.core.security.antiforensic.SecureZeroizer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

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
    private const val VERSION_V2: Byte = 0x02
    private val TRANSCRIPT_DOMAIN_V1 = "LITHOQ_TREEKEM_GROUP_SENDER_V1".toByteArray(StandardCharsets.UTF_8)
    private val TRANSCRIPT_DOMAIN_V2 = "LITHOQ_TREEKEM_GROUP_SENDER_V2".toByteArray(StandardCharsets.UTF_8)

    // TreeKEM frame is 4096 bytes with 4-byte length prefix and 16-byte GCM tag.
    const val MAX_TREEKEM_PLAINTEXT_BYTES = PqTreeKemEngine.EXACT_FRAME_SIZE - 20
    private const val ML_DSA_44_APPROX_SIG_BYTES = 2420

    data class VerifiedGroupSenderPayload(
        val senderAccountId: String,
        val senderUsername: String,
        val senderDisplayName: String,
        val senderEd25519PublicKey: ByteArray,
        val contentBytes: ByteArray,
        val isSignatureVerified: Boolean,
        val isCertificateVerified: Boolean,
        val isPqcVerified: Boolean = false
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
        senderCertificate: ByteArray = ByteArray(0),
        mldsaPublicKey: ByteArray? = null,
        mldsaPrivateKey: ByteArray? = null
    ): ByteArray {
        require(senderAccountId.isNotBlank()) { "Sender account ID cannot be blank." }
        require(ed25519PublicKey.size == 32) { "Sender Ed25519 public key must be 32 bytes." }
        require(ed25519PrivateKey.size >= 32) { "Sender Ed25519 private key missing." }

        val cleanAccountId = senderAccountId.trim()
        val cleanDisplayName = senderDisplayName.trim().take(96).ifBlank { cleanAccountId }
        val cleanHandle = normalizeHandle(senderUsername, cleanDisplayName, cleanAccountId).take(64)
        val transcript = buildTranscript(
            version = VERSION_V2,
            groupId = groupId,
            epoch = epoch,
            sequenceNumber = sequenceNumber,
            senderAccountId = cleanAccountId,
            senderUsername = cleanHandle,
            senderDisplayName = cleanDisplayName,
            contentBytes = contentBytes
        )
        val edSignature: ByteArray
        val mldsaSignature: ByteArray
        try {
            edSignature = Curve25519Engine.signEd25519(transcript, ed25519PrivateKey)
            mldsaSignature = if (
                mldsaPrivateKey != null && mldsaPrivateKey.isNotEmpty() &&
                mldsaPublicKey != null && mldsaPublicKey.isNotEmpty()
            ) {
                MlDsaEngine.sign(
                    message = transcript,
                    privateKeyBytes = mldsaPrivateKey,
                    publicKeyBytes = mldsaPublicKey
                )
            } else {
                ByteArray(0)
            }
        } finally {
            SecureZeroizer.zeroize(transcript)
        }

        if (senderCertificate.isNotEmpty() && mldsaSignature.isNotEmpty()) {
            val encodedBoth = encodeEnvelope(
                version = VERSION_V2,
                senderAccountId = cleanAccountId,
                senderUsername = cleanHandle,
                senderDisplayName = cleanDisplayName,
                ed25519PublicKey = ed25519PublicKey,
                senderCertificate = senderCertificate,
                signature = edSignature,
                mldsaSignature = mldsaSignature,
                contentBytes = contentBytes
            )
            if (encodedBoth.size <= MAX_TREEKEM_PLAINTEXT_BYTES) {
                return encodedBoth
            }
        }

        if (mldsaSignature.isNotEmpty()) {
            val encodedWithPqc = encodeEnvelope(
                version = VERSION_V2,
                senderAccountId = cleanAccountId,
                senderUsername = cleanHandle,
                senderDisplayName = cleanDisplayName,
                ed25519PublicKey = ed25519PublicKey,
                senderCertificate = ByteArray(0),
                signature = edSignature,
                mldsaSignature = mldsaSignature,
                contentBytes = contentBytes
            )
            if (encodedWithPqc.size <= MAX_TREEKEM_PLAINTEXT_BYTES) {
                return encodedWithPqc
            }
        }

        if (senderCertificate.isNotEmpty()) {
            val encodedWithCert = encodeEnvelope(
                version = VERSION_V2,
                senderAccountId = cleanAccountId,
                senderUsername = cleanHandle,
                senderDisplayName = cleanDisplayName,
                ed25519PublicKey = ed25519PublicKey,
                senderCertificate = senderCertificate,
                signature = edSignature,
                mldsaSignature = ByteArray(0),
                contentBytes = contentBytes
            )
            if (encodedWithCert.size <= MAX_TREEKEM_PLAINTEXT_BYTES) {
                return encodedWithCert
            }
        }

        val encodedEdOnly = encodeEnvelope(
            version = VERSION_V2,
            senderAccountId = cleanAccountId,
            senderUsername = cleanHandle,
            senderDisplayName = cleanDisplayName,
            ed25519PublicKey = ed25519PublicKey,
            senderCertificate = ByteArray(0),
            signature = edSignature,
            mldsaSignature = ByteArray(0),
            contentBytes = contentBytes
        )
        if (encodedEdOnly.size <= MAX_TREEKEM_PLAINTEXT_BYTES) {
            return encodedEdOnly
        }

        throw IllegalArgumentException("Group message exceeds maximum 4KB TreeKEM frame capacity.")
    }

    /**
     * Reads only the unauthenticated sender account identifier header so callers can query
     * verified directory keys when the local peer trust cache has no entry yet.
     */
    fun peekUnverifiedSenderAccountId(decryptedBytes: ByteArray?): String? {
        if (!isEnvelope(decryptedBytes) || decryptedBytes == null || decryptedBytes.size > PqTreeKemEngine.EXACT_FRAME_SIZE) {
            return null
        }
        return try {
            val dis = DataInputStream(ByteArrayInputStream(decryptedBytes))
            val magic = ByteArray(MAGIC.size)
            dis.readFully(magic)
            val version = dis.readByte()
            if (version != VERSION_V1 && version != VERSION_V2) return null
            readShortString(dis, maxLen = 128).trim().takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    fun openAndVerify(
        context: Context?,
        groupId: String,
        epoch: Long,
        sequenceNumber: Long,
        decryptedBytes: ByteArray,
        trustedPeerKeyLookup: (accountId: String) -> ByteArray?,
        jwks: JwksResponse?,
        groupRosterAccountIds: Set<String> = emptySet(),
        trustedPeerPqcKeyLookup: (accountId: String) -> ByteArray? = { null },
        trustedManifestPins: SignedManifestVerifier.TrustedManifestKeyPins? = null,
        allowUnpinnedInDebug: Boolean = true
    ): VerifiedGroupSenderPayload? {
        if (!isEnvelope(decryptedBytes)) return null
        if (decryptedBytes.size > PqTreeKemEngine.EXACT_FRAME_SIZE) return null

        return try {
            val dis = DataInputStream(ByteArrayInputStream(decryptedBytes))
            val magic = ByteArray(MAGIC.size)
            dis.readFully(magic)
            val version = dis.readByte()
            if (version != VERSION_V1 && version != VERSION_V2) return null

            val senderAccountId = readShortString(dis, maxLen = 128).trim()
            val senderUsername = readShortString(dis, maxLen = 128)
            val senderDisplayName = readShortString(dis, maxLen = 192)
            val senderEd25519Pub = readShortByteArray(dis, maxLen = 64)
            val senderCert = readShortByteArray(dis, maxLen = 4096)
            val signature = readShortByteArray(dis, maxLen = 128)
            val mldsaSignature = if (version == VERSION_V2) {
                readShortByteArray(dis, maxLen = 4096)
            } else {
                ByteArray(0)
            }
            val contentLen = dis.readInt()
            if (contentLen < 0 || contentLen > MAX_TREEKEM_PLAINTEXT_BYTES || contentLen > dis.available()) {
                return null
            }
            val contentBytes = ByteArray(contentLen)
            dis.readFully(contentBytes)
            if (dis.available() != 0) return null

            if (senderAccountId.isBlank() || signature.size != 64) {
                return VerifiedGroupSenderPayload(
                    senderAccountId = senderAccountId,
                    senderUsername = senderUsername,
                    senderDisplayName = senderDisplayName,
                    senderEd25519PublicKey = senderEd25519Pub,
                    contentBytes = contentBytes,
                    isSignatureVerified = false,
                    isCertificateVerified = false,
                    isPqcVerified = false
                )
            }

            val memberAllowed = groupRosterAccountIds.isEmpty() ||
                groupRosterAccountIds.any { it.equals(senderAccountId, ignoreCase = true) }

            val cleanDisplayName = senderDisplayName.ifBlank { senderAccountId }
            val cleanHandle = normalizeHandle(senderUsername, cleanDisplayName, senderAccountId)
            val transcript = buildTranscript(
                version = version,
                groupId = groupId,
                epoch = epoch,
                sequenceNumber = sequenceNumber,
                senderAccountId = senderAccountId,
                senderUsername = cleanHandle,
                senderDisplayName = cleanDisplayName,
                contentBytes = contentBytes
            )

            val pinnedTrustKey = trustedPeerKeyLookup(senderAccountId)?.takeIf { it.size == 32 }
            val pinnedPqcKey = trustedPeerPqcKeyLookup(senderAccountId)?.takeIf { it.isNotEmpty() }
            val certVerified = if (senderCert.isNotEmpty() && jwks != null && senderEd25519Pub.size == 32) {
                SealedSenderCertificateManager.verifyCertificateToken(
                    context = context,
                    tokenBytes = senderCert,
                    expectedSenderAccountId = senderAccountId,
                    expectedSenderIdentityKeyPublic = senderEd25519Pub,
                    jwks = jwks,
                    trustedManifestPins = trustedManifestPins,
                    allowUnpinnedInDebug = allowUnpinnedInDebug
                )
            } else {
                null
            }

            var isPqcVerified = false
            val sigValid = try {
                if (!memberAllowed) {
                    false
                } else {
                    // Fail closed: require either a pinned PeerIdentityTrust key OR a composite
                    // RSA+ML-DSA-44 JWKS Sealed Sender Certificate. Never trust self-asserted keys.
                    val edSigValid = when {
                        pinnedTrustKey != null -> {
                            val keyMatchesPin = senderEd25519Pub.isEmpty() ||
                                MessageDigest.isEqual(senderEd25519Pub, pinnedTrustKey)
                            val certMatchesPin = certVerified == null ||
                                MessageDigest.isEqual(certVerified.senderIdentityKeyPublic, pinnedTrustKey)
                            keyMatchesPin && certMatchesPin &&
                                Curve25519Engine.verifyEd25519(transcript, signature, pinnedTrustKey)
                        }
                        certVerified != null -> {
                            MessageDigest.isEqual(senderEd25519Pub, certVerified.senderIdentityKeyPublic) &&
                                Curve25519Engine.verifyEd25519(transcript, signature, certVerified.senderIdentityKeyPublic)
                        }
                        else -> false
                    }

                    if (!edSigValid) {
                        false
                    } else if (mldsaSignature.isNotEmpty()) {
                        val directPqcOk = pinnedPqcKey != null &&
                            MlDsaEngine.verify(transcript, mldsaSignature, pinnedPqcKey)
                        isPqcVerified = directPqcOk || certVerified != null
                        if (pinnedPqcKey != null) directPqcOk else certVerified != null
                    } else {
                        isPqcVerified = certVerified != null
                        val sizeWithoutUntrustedCert = (decryptedBytes.size - senderCert.size) + ML_DSA_44_APPROX_SIG_BYTES
                        when {
                            certVerified != null -> true
                            pinnedPqcKey != null && version == VERSION_V2 &&
                                sizeWithoutUntrustedCert <= MAX_TREEKEM_PLAINTEXT_BYTES -> false
                            else -> true
                        }
                    }
                }
            } finally {
                SecureZeroizer.zeroize(transcript)
            }

            VerifiedGroupSenderPayload(
                senderAccountId = senderAccountId,
                senderUsername = cleanHandle,
                senderDisplayName = cleanDisplayName,
                senderEd25519PublicKey = pinnedTrustKey ?: certVerified?.senderIdentityKeyPublic ?: senderEd25519Pub,
                contentBytes = contentBytes,
                isSignatureVerified = sigValid,
                isCertificateVerified = certVerified != null,
                isPqcVerified = isPqcVerified
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun buildTranscript(
        version: Byte,
        groupId: String,
        epoch: Long,
        sequenceNumber: Long,
        senderAccountId: String,
        senderUsername: String,
        senderDisplayName: String,
        contentBytes: ByteArray
    ): ByteArray {
        val domain = if (version == VERSION_V2) TRANSCRIPT_DOMAIN_V2 else TRANSCRIPT_DOMAIN_V1
        val baos = ByteArrayOutputStream(256 + contentBytes.size)
        val dos = DataOutputStream(baos)
        dos.write(domain)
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
        version: Byte,
        senderAccountId: String,
        senderUsername: String,
        senderDisplayName: String,
        ed25519PublicKey: ByteArray,
        senderCertificate: ByteArray,
        signature: ByteArray,
        mldsaSignature: ByteArray,
        contentBytes: ByteArray
    ): ByteArray {
        val baos = ByteArrayOutputStream(256 + senderCertificate.size + mldsaSignature.size + contentBytes.size)
        val dos = DataOutputStream(baos)
        dos.write(MAGIC)
        dos.writeByte(version.toInt())
        writeShortString(dos, senderAccountId)
        writeShortString(dos, senderUsername)
        writeShortString(dos, senderDisplayName)
        dos.writeShort(ed25519PublicKey.size)
        dos.write(ed25519PublicKey)
        dos.writeShort(senderCertificate.size)
        if (senderCertificate.isNotEmpty()) dos.write(senderCertificate)
        dos.writeShort(signature.size)
        dos.write(signature)
        if (version == VERSION_V2) {
            dos.writeShort(mldsaSignature.size)
            if (mldsaSignature.isNotEmpty()) dos.write(mldsaSignature)
        }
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
