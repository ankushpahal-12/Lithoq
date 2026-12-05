package app.platform.client.core.crypto.transparency

import app.platform.client.core.crypto.pqc.MlDsaEngine
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

/**
 * Cryptographic helpers and wire-format codec for:
 * 1. ML-DSA-44 Master-Key Continuity Proofs ("Fixing the Trust Reset Problem")
 * 2. Compact 54-byte RFC 6962 Key Transparency STH Gossip-over-Ratchet envelopes
 */
object ContinuityAndGossipCodec {

    private val GOSSIP_MAGIC = byteArrayOf(0x1D, 'L'.code.toByte(), 'K'.code.toByte(), 'T'.code.toByte(), 'G'.code.toByte(), 0x01)
    private const val GOSSIP_HEADER_BYTES = 6 + 8 + 8 + 32 // 54 bytes total

    fun buildDeviceContinuityMessage(
        accountId: String,
        deviceId: String,
        identityKeyPublicBase64: String,
        kyberIdentityKeyPublicBase64: String,
        pqcIdentityKeyPublicBase64: String? = null
    ): String {
        val trimmedPqc = pqcIdentityKeyPublicBase64?.trim()
        return if (!trimmedPqc.isNullOrEmpty()) {
            "LITHOQ_DEVICE_CONTINUITY_V2:" +
                accountId.trim() + ":" +
                deviceId.trim() + ":" +
                identityKeyPublicBase64.trim() + ":" +
                kyberIdentityKeyPublicBase64.trim() + ":" +
                trimmedPqc
        } else {
            "LITHOQ_DEVICE_CONTINUITY_V1:" +
                accountId.trim() + ":" +
                deviceId.trim() + ":" +
                identityKeyPublicBase64.trim() + ":" +
                kyberIdentityKeyPublicBase64.trim()
        }
    }

    fun signDeviceContinuity(
        accountId: String,
        deviceId: String,
        identityKeyPublic: ByteArray,
        kyberIdentityKeyPublic: ByteArray,
        mlDsaPrivateKey: ByteArray,
        mlDsaPublicKey: ByteArray,
        pqcIdentityKeyPublic: ByteArray? = null
    ): String {
        val canonicalIkB64 = Base64.getEncoder().encodeToString(identityKeyPublic)
        val canonicalKyberIkB64 = Base64.getEncoder().encodeToString(kyberIdentityKeyPublic)
        val canonicalPqcIkB64 = pqcIdentityKeyPublic?.takeIf { it.isNotEmpty() }
            ?.let { Base64.getEncoder().encodeToString(it) }
        val payload = buildDeviceContinuityMessage(
            accountId = accountId,
            deviceId = deviceId,
            identityKeyPublicBase64 = canonicalIkB64,
            kyberIdentityKeyPublicBase64 = canonicalKyberIkB64,
            pqcIdentityKeyPublicBase64 = canonicalPqcIkB64
        ).toByteArray(StandardCharsets.UTF_8)
        val signature = MlDsaEngine.sign(payload, mlDsaPrivateKey, mlDsaPublicKey)
        return Base64.getEncoder().encodeToString(signature)
    }

    fun verifyDeviceContinuity(
        accountId: String,
        deviceId: String,
        identityKeyPublic: ByteArray,
        kyberIdentityKeyPublic: ByteArray,
        continuitySignatureBase64: String?,
        masterRecoveryPublicKey: ByteArray?,
        pqcIdentityKeyPublic: ByteArray? = null
    ): Boolean {
        if (continuitySignatureBase64.isNullOrBlank()) return false
        if (masterRecoveryPublicKey == null || masterRecoveryPublicKey.isEmpty()) return false
        if (accountId.isBlank() || deviceId.isBlank()) return false

        val sigBytes = try {
            Base64.getDecoder().decode(continuitySignatureBase64.trim())
        } catch (_: Exception) {
            return false
        }
        val canonicalIkB64 = Base64.getEncoder().encodeToString(identityKeyPublic)
        val canonicalKyberIkB64 = Base64.getEncoder().encodeToString(kyberIdentityKeyPublic)
        val canonicalPqcIkB64 = pqcIdentityKeyPublic?.takeIf { it.isNotEmpty() }
            ?.let { Base64.getEncoder().encodeToString(it) }
        val messageBytes = buildDeviceContinuityMessage(
            accountId = accountId,
            deviceId = deviceId,
            identityKeyPublicBase64 = canonicalIkB64,
            kyberIdentityKeyPublicBase64 = canonicalKyberIkB64,
            pqcIdentityKeyPublicBase64 = canonicalPqcIkB64
        ).toByteArray(StandardCharsets.UTF_8)

        return try {
            MlDsaEngine.verify(messageBytes, sigBytes, masterRecoveryPublicKey)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Symmetric canonical 60-digit Safety Number matching PrekeyDirectoryService.formatSafetyNumber
     * (lexicographically sorted Curve25519 + ML-KEM-1024 identity keys hashed with SHA-512).
     */
    fun computeCanonicalSafetyNumber(
        myEd25519Pub: ByteArray,
        myKyberPub: ByteArray,
        peerEd25519Pub: ByteArray,
        peerKyberPub: ByteArray
    ): String {
        val md = MessageDigest.getInstance("SHA-512")
        if (compareSignedBytes(myEd25519Pub, peerEd25519Pub) <= 0) {
            md.update(myEd25519Pub)
            md.update(peerEd25519Pub)
        } else {
            md.update(peerEd25519Pub)
            md.update(myEd25519Pub)
        }

        if (compareSignedBytes(myKyberPub, peerKyberPub) <= 0) {
            md.update(myKyberPub)
            md.update(peerKyberPub)
        } else {
            md.update(peerKyberPub)
            md.update(myKyberPub)
        }

        val digest = md.digest()
        val buffer = ByteBuffer.wrap(digest)
        val sb = StringBuilder(71)
        for (i in 0 until 12) {
            val rawInt = buffer.int
            val absVal = if (rawInt == Int.MIN_VALUE) Int.MAX_VALUE else kotlin.math.abs(rawInt)
            if (i > 0) sb.append(" ")
            sb.append("%05d".format(absVal % 100000))
        }
        return sb.toString()
    }

    private fun compareSignedBytes(a: ByteArray, b: ByteArray): Int {
        val minLen = minOf(a.size, b.size)
        for (i in 0 until minLen) {
            val cmp = a[i].compareTo(b[i])
            if (cmp != 0) return cmp
        }
        return a.size.compareTo(b.size)
    }

    data class GossipPayload(
        val epochId: Long,
        val treeSize: Long,
        val rootHashBase64: String
    )

    data class DecodedP2pPayload(
        val plaintext: String,
        val gossip: GossipPayload?
    )

    /**
     * Prepends a 54-byte binary RFC 6962 Signed Tree Head gossip header before AES-256-GCM encryption
     * whenever capacity inside the 4,096-byte normalized crypto frame permits.
     */
    fun encodeWithGossip(
        plaintextBytes: ByteArray,
        gossip: GossipPayload?,
        maxAllowedBytes: Int = 3800
    ): ByteArray {
        if (gossip == null || gossip.treeSize <= 0L || gossip.rootHashBase64.isBlank()) {
            return plaintextBytes
        }
        val rootBytes = try {
            Base64.getDecoder().decode(gossip.rootHashBase64.trim())
        } catch (_: Exception) {
            return plaintextBytes
        }
        if (rootBytes.size != 32) return plaintextBytes
        if (GOSSIP_HEADER_BYTES + plaintextBytes.size > maxAllowedBytes) {
            return plaintextBytes
        }

        return ByteBuffer.allocate(GOSSIP_HEADER_BYTES + plaintextBytes.size).apply {
            put(GOSSIP_MAGIC)
            putLong(gossip.epochId)
            putLong(gossip.treeSize)
            put(rootBytes)
            put(plaintextBytes)
        }.array()
    }

    /**
     * Extracts optional KT Gossip STH metadata from decrypted P2P plaintext bytes while
     * maintaining 100% backward compatibility with legacy plain-UTF8 payloads.
     */
    fun decodeWithGossip(decryptedBytes: ByteArray): DecodedP2pPayload {
        if (decryptedBytes.size < GOSSIP_HEADER_BYTES) {
            return DecodedP2pPayload(String(decryptedBytes, StandardCharsets.UTF_8), null)
        }
        for (i in GOSSIP_MAGIC.indices) {
            if (decryptedBytes[i] != GOSSIP_MAGIC[i]) {
                return DecodedP2pPayload(String(decryptedBytes, StandardCharsets.UTF_8), null)
            }
        }

        val bb = ByteBuffer.wrap(decryptedBytes)
        bb.position(GOSSIP_MAGIC.size)
        val epochId = bb.long
        val treeSize = bb.long
        val rootBytes = ByteArray(32)
        bb.get(rootBytes)

        val userBytes = ByteArray(decryptedBytes.size - GOSSIP_HEADER_BYTES)
        bb.get(userBytes)

        val gossip = if (treeSize > 0L && epochId >= 0L) {
            GossipPayload(
                epochId = epochId,
                treeSize = treeSize,
                rootHashBase64 = Base64.getEncoder().encodeToString(rootBytes)
            )
        } else {
            null
        }
        return DecodedP2pPayload(
            plaintext = String(userBytes, StandardCharsets.UTF_8),
            gossip = gossip
        )
    }
}
