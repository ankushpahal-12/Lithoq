package app.platform.client.core.call.crypto

import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.security.antiforensic.SecureZeroizer
import org.bouncycastle.crypto.digests.SHA3Digest
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.KeyParameter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * Hybrid Post-Quantum Sealed Call Invite ("LQCI" v1 / v2) for Option A Blind Call Tokens (`wk_...`).
 *
 * - "LQCI" v2 mixes a 256-bit PQXDH-exchanged `pqCallPushKey` + ephemeral X25519 ECDH via HKDF-SHA3-512
 *   and binds an 8-byte blind `keyHint` + inner caller Ed25519 signature (~280–340 Base64URL chars).
 * - "LQCI" v1 (ephemeral X25519 + Ed25519) remains readable only for peers without a pinned `pqCallPushKey`.
 */
object SealedCallInviteCrypto {

    private val MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'C'.code.toByte(), 'I'.code.toByte())
    private const val VERSION_V1: Byte = 0x01
    private const val VERSION_V2: Byte = 0x02
    private const val GCM_IV_LEN = 12
    private const val KEY_HINT_LEN = 8
    private const val GCM_TAG_BITS = 128
    private const val ED25519_SIG_LEN = 64
    private const val MAX_INVITE_SKEW_MS = 180_000L

    private val SIG_DOMAIN_V1 = "LITHOQ_SEALED_CALL_INVITE_V1".toByteArray(StandardCharsets.UTF_8)
    private val SIG_DOMAIN_V2 = "LITHOQ_SEALED_CALL_INVITE_V2".toByteArray(StandardCharsets.UTF_8)
    private val HINT_DOMAIN_V2 = "LQCI_HINT_V2|".toByteArray(StandardCharsets.UTF_8)
    private val HKDF_SALT_V1 = "Lithoq-SealedCallInvite-v1".toByteArray(StandardCharsets.UTF_8)
    private val HKDF_INFO_V1 = "SealedCallInvite-AES256GCM-Key-v1".toByteArray(StandardCharsets.UTF_8)
    private val HKDF_SALT_V2 = "Lithoq-SealedCallInvite-v2".toByteArray(StandardCharsets.UTF_8)
    private val HKDF_INFO_V2 = "SealedCallInvite-HybridPQ-AES256GCM-v2".toByteArray(StandardCharsets.UTF_8)
    private val PEER_PUSH_KEY_SALT = "Lithoq-PeerCallPushKey-v2".toByteArray(StandardCharsets.UTF_8)
    private val AAD_PREFIX_V1 = "LQCI_V1:".toByteArray(StandardCharsets.UTF_8)
    private val AAD_PREFIX_V2 = "LQCI_V2:".toByteArray(StandardCharsets.UTF_8)
    private val CSPRNG = SecureRandom()
    private val B64_URL = Base64.getUrlEncoder().withoutPadding()

    data class VerifiedSealedCallInvite(
        val callerAccountId: String,
        val callerDisplayName: String,
        val calleeProof: String,
        val isVideo: Boolean,
        val issuedAtMs: Long
    )

    fun generateCalleeProofAndDigest(): Pair<String, String> {
        val raw = ByteArray(32).also { CSPRNG.nextBytes(it) }
        val proof = try {
            B64_URL.encodeToString(raw)
        } finally {
            SecureZeroizer.wipe(raw)
        }
        val digestHex = sha256Hex(proof)
        return proof to digestHex
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.trim().toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    internal fun truncateUtf8(raw: String, maxBytes: Int): String {
        val clean = raw.trim()
        if (maxBytes <= 0 || clean.isEmpty()) return ""
        var usedBytes = 0
        var endIndex = 0
        while (endIndex < clean.length) {
            val cp = clean.codePointAt(endIndex)
            val charLen = Character.charCount(cp)
            val utf8Len = when {
                cp <= 0x7F -> 1
                cp <= 0x7FF -> 2
                cp <= 0xFFFF -> 3
                else -> 4
            }
            if (usedBytes + utf8Len > maxBytes) break
            usedBytes += utf8Len
            endIndex += charLen
        }
        return clean.substring(0, endIndex)
    }

    fun derivePeerPqCallPushKey(
        masterPushKey32: ByteArray,
        peerAccountId: String
    ): ByteArray {
        require(masterPushKey32.size == 32) { "masterPushKey32 must be strictly 32 bytes." }
        val normalizedPeer = peerAccountId.trim().uppercase(Locale.ROOT)
        require(normalizedPeer.isNotEmpty()) { "peerAccountId required for pairwise call push key derivation." }
        return hkdfSha3_512Key32(
            ikm = masterPushKey32,
            salt = PEER_PUSH_KEY_SALT,
            info = "PeerCallPushKey-v2|$normalizedPeer".toByteArray(StandardCharsets.UTF_8)
        )
    }

    fun sealInvite(
        callerAccountId: String,
        callerDisplayName: String,
        calleeProof: String,
        isVideo: Boolean,
        recipientEd25519PublicKey: ByteArray,
        callerEd25519PrivateKey: ByteArray,
        issuedAtMs: Long = System.currentTimeMillis(),
        pqCallPushKey: ByteArray? = null
    ): String {
        require(callerAccountId.isNotBlank()) { "callerAccountId required" }
        require(calleeProof.isNotBlank()) { "calleeProof required" }
        require(recipientEd25519PublicKey.size == 32) { "Recipient Ed25519 public key must be 32 bytes." }
        require(callerEd25519PrivateKey.size >= 32) { "Caller Ed25519 private key missing." }
        if (pqCallPushKey != null) {
            require(pqCallPushKey.size == 32) { "pqCallPushKey must be strictly 32 bytes." }
        }

        val versionByte = if (pqCallPushKey != null) VERSION_V2 else VERSION_V1
        val sigDomain = if (pqCallPushKey != null) SIG_DOMAIN_V2 else SIG_DOMAIN_V1
        val fieldsBytes = ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.writeByte(versionByte.toInt())
                dos.writeUTF(callerAccountId.trim().take(64))
                dos.writeUTF(
                    truncateUtf8(callerDisplayName, 32)
                        .ifBlank { callerAccountId.trim().take(24) }
                )
                dos.writeUTF(calleeProof.trim().take(96))
                dos.writeLong(issuedAtMs)
                dos.writeBoolean(isVideo)
                dos.flush()
                baos.toByteArray()
            }
        }

        val sigTranscript = ByteArray(sigDomain.size + fieldsBytes.size)
        System.arraycopy(sigDomain, 0, sigTranscript, 0, sigDomain.size)
        System.arraycopy(fieldsBytes, 0, sigTranscript, sigDomain.size, fieldsBytes.size)
        val signature = try {
            Curve25519Engine.signEd25519(sigTranscript, callerEd25519PrivateKey)
        } finally {
            SecureZeroizer.wipe(sigTranscript)
        }
        require(signature.size == ED25519_SIG_LEN) { "Unexpected Ed25519 signature length." }

        val innerPlaintext = ByteArray(fieldsBytes.size + ED25519_SIG_LEN)
        System.arraycopy(fieldsBytes, 0, innerPlaintext, 0, fieldsBytes.size)
        System.arraycopy(signature, 0, innerPlaintext, fieldsBytes.size, ED25519_SIG_LEN)
        SecureZeroizer.wipe(fieldsBytes)

        val recipientX25519Pub = Curve25519Engine.ed25519PublicToX25519(recipientEd25519PublicKey)
        val eph = Curve25519Engine.generateX25519KeyPair(CSPRNG)
        val dhSecret = Curve25519Engine.computeSharedSecret(eph.privateKey, recipientX25519Pub)
        SecureZeroizer.zeroize(eph.privateKey)

        val iv = ByteArray(GCM_IV_LEN).also { CSPRNG.nextBytes(it) }
        val keyHint = pqCallPushKey?.let { computeKeyHint(it, iv, eph.publicKey) }
        val aesKey = try {
            if (pqCallPushKey != null && keyHint != null) {
                deriveKeyV2(pqCallPushKey, dhSecret, eph.publicKey, recipientX25519Pub, keyHint)
            } else {
                deriveKeyV1(dhSecret, eph.publicKey, recipientX25519Pub)
            }
        } finally {
            SecureZeroizer.zeroize(dhSecret)
        }

        val aad = if (keyHint != null) {
            buildAadV2(eph.publicKey, recipientX25519Pub, keyHint)
        } else {
            buildAadV1(eph.publicKey, recipientX25519Pub)
        }

        val ciphertext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(innerPlaintext)
        } finally {
            SecureZeroizer.zeroize(aesKey)
            SecureZeroizer.zeroize(innerPlaintext)
        }

        val wireSize = MAGIC.size + 1 + GCM_IV_LEN + (keyHint?.size ?: 0) + 32 + ciphertext.size
        val wire = ByteBuffer.allocate(wireSize).apply {
            put(MAGIC)
            put(versionByte)
            if (keyHint != null) {
                put(iv)
                put(keyHint)
                put(eph.publicKey)
            } else {
                put(eph.publicKey)
                put(iv)
            }
            put(ciphertext)
        }.array()
        return B64_URL.encodeToString(wire)
    }

    fun openAndVerify(
        sealedInviteB64: String,
        recipientEd25519PrivateKey: ByteArray,
        peerEd25519PublicKeyLookup: (senderAccountId: String) -> ByteArray?,
        peerPqPushKeyCandidates: List<Pair<String, ByteArray>> = emptyList(),
        peerHasPinnedPqKeyLookup: (senderAccountId: String) -> Boolean = { false },
        nowMs: Long = System.currentTimeMillis()
    ): VerifiedSealedCallInvite? {
        if (sealedInviteB64.isBlank() || recipientEd25519PrivateKey.size < 32) return null
        val wire = runCatching { Base64.getUrlDecoder().decode(sealedInviteB64.trim()) }.getOrNull()
            ?: runCatching { Base64.getDecoder().decode(sealedInviteB64.trim()) }.getOrNull()
            ?: return null

        val minV1Len = MAGIC.size + 1 + 32 + GCM_IV_LEN + 16 + ED25519_SIG_LEN + 10
        if (wire.size < minV1Len) return null
        for (i in MAGIC.indices) {
            if (wire[i] != MAGIC[i]) return null
        }

        val bb = ByteBuffer.wrap(wire)
        bb.position(MAGIC.size)
        val versionByte = bb.get()

        val seed32 = recipientEd25519PrivateKey.copyOfRange(0, 32)
        val recipientX25519 = try {
            Curve25519Engine.ed25519PrivateSeedToX25519(seed32)
        } catch (_: Exception) {
            SecureZeroizer.zeroize(seed32)
            return null
        }
        SecureZeroizer.zeroize(seed32)

        return try {
            when (versionByte) {
                VERSION_V2 -> openV2Envelope(
                    bb = bb,
                    recipientX25519 = recipientX25519,
                    peerPqPushKeyCandidates = peerPqPushKeyCandidates,
                    peerEd25519PublicKeyLookup = peerEd25519PublicKeyLookup,
                    nowMs = nowMs
                )
                VERSION_V1 -> openV1Envelope(
                    bb = bb,
                    recipientX25519 = recipientX25519,
                    peerEd25519PublicKeyLookup = peerEd25519PublicKeyLookup,
                    peerHasPinnedPqKeyLookup = peerHasPinnedPqKeyLookup,
                    nowMs = nowMs
                )
                else -> null
            }
        } finally {
            SecureZeroizer.zeroize(recipientX25519.privateKey)
        }
    }

    private fun openV1Envelope(
        bb: ByteBuffer,
        recipientX25519: Curve25519Engine.KeyPair,
        peerEd25519PublicKeyLookup: (senderAccountId: String) -> ByteArray?,
        peerHasPinnedPqKeyLookup: (senderAccountId: String) -> Boolean,
        nowMs: Long
    ): VerifiedSealedCallInvite? {
        if (bb.remaining() < 32 + GCM_IV_LEN + 16 + ED25519_SIG_LEN + 10) return null
        val ephPub = ByteArray(32).also { bb.get(it) }
        val iv = ByteArray(GCM_IV_LEN).also { bb.get(it) }
        val ciphertext = ByteArray(bb.remaining()).also { bb.get(it) }

        val dhSecret = try {
            Curve25519Engine.computeSharedSecret(recipientX25519.privateKey, ephPub)
        } catch (_: Exception) {
            return null
        }
        val aesKey = deriveKeyV1(dhSecret, ephPub, recipientX25519.publicKey)
        SecureZeroizer.zeroize(dhSecret)
        val aad = buildAadV1(ephPub, recipientX25519.publicKey)

        val innerPlaintext = decryptAesGcm(aesKey, iv, aad, ciphertext) ?: return null
        val verified = parseAndVerifyInnerPlaintext(
            innerPlaintext = innerPlaintext,
            expectedVersion = VERSION_V1,
            sigDomain = SIG_DOMAIN_V1,
            expectedPeerAccountId = null,
            peerEd25519PublicKeyLookup = peerEd25519PublicKeyLookup,
            nowMs = nowMs
        ) ?: return null

        // Anti-downgrade guard: reject unsigned-PQ V1 if this sender already has a pinned PQ push key
        if (peerHasPinnedPqKeyLookup(verified.callerAccountId)) {
            return null
        }
        return verified
    }

    private fun openV2Envelope(
        bb: ByteBuffer,
        recipientX25519: Curve25519Engine.KeyPair,
        peerPqPushKeyCandidates: List<Pair<String, ByteArray>>,
        peerEd25519PublicKeyLookup: (senderAccountId: String) -> ByteArray?,
        nowMs: Long
    ): VerifiedSealedCallInvite? {
        if (bb.remaining() < GCM_IV_LEN + KEY_HINT_LEN + 32 + 16 + ED25519_SIG_LEN + 10) return null
        val iv = ByteArray(GCM_IV_LEN).also { bb.get(it) }
        val keyHint = ByteArray(KEY_HINT_LEN).also { bb.get(it) }
        val ephPub = ByteArray(32).also { bb.get(it) }
        val ciphertext = ByteArray(bb.remaining()).also { bb.get(it) }

        val matchingCandidates = peerPqPushKeyCandidates.filter { (_, pqKey) ->
            pqKey.size == 32 && MessageDigest.isEqual(computeKeyHint(pqKey, iv, ephPub), keyHint)
        }
        if (matchingCandidates.isEmpty()) return null

        val dhSecret = try {
            Curve25519Engine.computeSharedSecret(recipientX25519.privateKey, ephPub)
        } catch (_: Exception) {
            return null
        }
        val aad = buildAadV2(ephPub, recipientX25519.publicKey, keyHint)
        try {
            for ((candidatePeerId, pqKey) in matchingCandidates) {
                val aesKey = deriveKeyV2(pqKey, dhSecret, ephPub, recipientX25519.publicKey, keyHint)
                val innerPlaintext = decryptAesGcm(aesKey, iv, aad, ciphertext) ?: continue
                val verified = parseAndVerifyInnerPlaintext(
                    innerPlaintext = innerPlaintext,
                    expectedVersion = VERSION_V2,
                    sigDomain = SIG_DOMAIN_V2,
                    expectedPeerAccountId = candidatePeerId,
                    peerEd25519PublicKeyLookup = peerEd25519PublicKeyLookup,
                    nowMs = nowMs
                )
                if (verified != null) return verified
            }
            return null
        } finally {
            SecureZeroizer.zeroize(dhSecret)
        }
    }

    private fun decryptAesGcm(
        aesKey: ByteArray,
        iv: ByteArray,
        aad: ByteArray,
        ciphertext: ByteArray
    ): ByteArray? {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (_: Exception) {
            null
        } finally {
            SecureZeroizer.zeroize(aesKey)
        }
    }

    private fun parseAndVerifyInnerPlaintext(
        innerPlaintext: ByteArray,
        expectedVersion: Byte,
        sigDomain: ByteArray,
        expectedPeerAccountId: String?,
        peerEd25519PublicKeyLookup: (senderAccountId: String) -> ByteArray?,
        nowMs: Long
    ): VerifiedSealedCallInvite? {
        return try {
            if (innerPlaintext.size <= ED25519_SIG_LEN + 8) return null
            val fieldsLen = innerPlaintext.size - ED25519_SIG_LEN
            val fieldsBytes = innerPlaintext.copyOfRange(0, fieldsLen)
            val signature = innerPlaintext.copyOfRange(fieldsLen, innerPlaintext.size)

            val parsed = DataInputStream(ByteArrayInputStream(fieldsBytes)).use { dis ->
                val ver = dis.readByte()
                if (ver != expectedVersion) return null
                val callerId = dis.readUTF().trim()
                val callerName = dis.readUTF().trim()
                val calleeProof = dis.readUTF().trim()
                val issuedAtMs = dis.readLong()
                val isVideo = dis.readBoolean()
                if (dis.available() != 0) return null
                VerifiedSealedCallInvite(
                    callerAccountId = callerId,
                    callerDisplayName = callerName,
                    calleeProof = calleeProof,
                    isVideo = isVideo,
                    issuedAtMs = issuedAtMs
                )
            }

            if (parsed.callerAccountId.isBlank() || parsed.calleeProof.isBlank()) return null
            if (expectedPeerAccountId != null && !parsed.callerAccountId.equals(expectedPeerAccountId.trim(), ignoreCase = true)) {
                return null
            }
            if (abs(nowMs - parsed.issuedAtMs) > MAX_INVITE_SKEW_MS) return null

            val pinnedEd25519Pub = peerEd25519PublicKeyLookup(parsed.callerAccountId)
                ?.takeIf { it.size == 32 } ?: return null

            val sigTranscript = ByteArray(sigDomain.size + fieldsBytes.size)
            System.arraycopy(sigDomain, 0, sigTranscript, 0, sigDomain.size)
            System.arraycopy(fieldsBytes, 0, sigTranscript, sigDomain.size, fieldsBytes.size)
            val valid = try {
                Curve25519Engine.verifyEd25519(sigTranscript, signature, pinnedEd25519Pub)
            } finally {
                SecureZeroizer.wipe(sigTranscript)
                SecureZeroizer.wipe(fieldsBytes)
            }
            if (!valid) return null
            parsed
        } catch (_: Exception) {
            null
        } finally {
            SecureZeroizer.zeroize(innerPlaintext)
        }
    }

    private fun computeKeyHint(
        pqCallPushKey: ByteArray,
        iv: ByteArray,
        ephemPub: ByteArray
    ): ByteArray {
        val digest = SHA3Digest(256)
        digest.update(HINT_DOMAIN_V2, 0, HINT_DOMAIN_V2.size)
        digest.update(pqCallPushKey, 0, pqCallPushKey.size)
        digest.update(iv, 0, iv.size)
        digest.update(ephemPub, 0, ephemPub.size)
        val out = ByteArray(32)
        digest.doFinal(out, 0)
        return try {
            out.copyOfRange(0, KEY_HINT_LEN)
        } finally {
            SecureZeroizer.wipe(out)
        }
    }

    private fun deriveKeyV1(
        dhSecret: ByteArray,
        ephemPub: ByteArray,
        recipientPub: ByteArray
    ): ByteArray {
        val info = ByteBuffer.allocate(HKDF_INFO_V1.size + ephemPub.size + recipientPub.size)
            .put(HKDF_INFO_V1)
            .put(ephemPub)
            .put(recipientPub)
            .array()
        return hkdfSha3_512Key32(ikm = dhSecret, salt = HKDF_SALT_V1, info = info)
    }

    private fun deriveKeyV2(
        pqCallPushKey: ByteArray,
        dhSecret: ByteArray,
        ephemPub: ByteArray,
        recipientPub: ByteArray,
        keyHint: ByteArray
    ): ByteArray {
        val ikm = ByteBuffer.allocate(pqCallPushKey.size + dhSecret.size)
            .put(pqCallPushKey)
            .put(dhSecret)
            .array()
        val info = ByteBuffer.allocate(HKDF_INFO_V2.size + ephemPub.size + recipientPub.size + keyHint.size)
            .put(HKDF_INFO_V2)
            .put(ephemPub)
            .put(recipientPub)
            .put(keyHint)
            .array()
        return try {
            hkdfSha3_512Key32(ikm = ikm, salt = HKDF_SALT_V2, info = info)
        } finally {
            SecureZeroizer.zeroize(ikm)
        }
    }

    private fun hkdfSha3_512Key32(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray
    ): ByteArray {
        val hmac = HMac(SHA3Digest(512))
        hmac.init(KeyParameter(salt))
        hmac.update(ikm, 0, ikm.size)
        val prk = ByteArray(64)
        hmac.doFinal(prk, 0)

        hmac.init(KeyParameter(prk))
        hmac.update(info, 0, info.size)
        hmac.update(0x01.toByte())
        val okm = ByteArray(64)
        hmac.doFinal(okm, 0)
        SecureZeroizer.zeroize(prk)

        val key = okm.copyOfRange(0, 32)
        SecureZeroizer.zeroize(okm)
        return key
    }

    private fun buildAadV1(ephemPub: ByteArray, recipientPub: ByteArray): ByteArray {
        return ByteBuffer.allocate(AAD_PREFIX_V1.size + ephemPub.size + recipientPub.size)
            .put(AAD_PREFIX_V1)
            .put(ephemPub)
            .put(recipientPub)
            .array()
    }

    private fun buildAadV2(ephemPub: ByteArray, recipientPub: ByteArray, keyHint: ByteArray): ByteArray {
        return ByteBuffer.allocate(AAD_PREFIX_V2.size + ephemPub.size + recipientPub.size + keyHint.size)
            .put(AAD_PREFIX_V2)
            .put(ephemPub)
            .put(recipientPub)
            .put(keyHint)
            .array()
    }
}
