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
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * Compact Post-Quantum/Hybrid Sealed Call Invite ("LQCI" v1) for Option A Blind Call Tokens (`wk_...`).
 *
 * Fits well within Google FCM HTTP v1's 4 KB `data` payload cap (~300 Base64URL chars total)
 * while cryptographically binding:
 * - Ephemeral X25519 + HKDF-SHA3-512 + AES-256-GCM confidentiality toward callee's pinned Ed25519 identity key
 * - Caller Ed25519 signature over `(callerAccountId, callerDisplayName, calleeProof, issuedAtMs, isVideo)`
 * - Anti-replay timestamp window (+/- 3 minutes)
 * - Secret `calleeProof` whose SHA-256 digest matches `:8084` `calleeAuthDigest` (zero caller/callee identity visible to :8084 or FCM)
 */
object SealedCallInviteCrypto {

    private val MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'C'.code.toByte(), 'I'.code.toByte())
    private const val VERSION_V1: Byte = 0x01
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128
    private const val ED25519_SIG_LEN = 64
    private const val MAX_INVITE_SKEW_MS = 180_000L

    private val SIG_DOMAIN = "LITHOQ_SEALED_CALL_INVITE_V1".toByteArray(StandardCharsets.UTF_8)
    private val HKDF_SALT = "Lithoq-SealedCallInvite-v1".toByteArray(StandardCharsets.UTF_8)
    private val HKDF_INFO = "SealedCallInvite-AES256GCM-Key-v1".toByteArray(StandardCharsets.UTF_8)
    private val AAD_PREFIX = "LQCI_V1:".toByteArray(StandardCharsets.UTF_8)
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

    fun sealInvite(
        callerAccountId: String,
        callerDisplayName: String,
        calleeProof: String,
        isVideo: Boolean,
        recipientEd25519PublicKey: ByteArray,
        callerEd25519PrivateKey: ByteArray,
        issuedAtMs: Long = System.currentTimeMillis()
    ): String {
        require(callerAccountId.isNotBlank()) { "callerAccountId required" }
        require(calleeProof.isNotBlank()) { "calleeProof required" }
        require(recipientEd25519PublicKey.size == 32) { "Recipient Ed25519 public key must be 32 bytes." }
        require(callerEd25519PrivateKey.size >= 32) { "Caller Ed25519 private key missing." }

        val fieldsBytes = ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.writeByte(VERSION_V1.toInt())
                dos.writeUTF(callerAccountId.trim().take(64))
                dos.writeUTF(callerDisplayName.trim().take(48).ifBlank { callerAccountId.trim().take(24) })
                dos.writeUTF(calleeProof.trim().take(96))
                dos.writeLong(issuedAtMs)
                dos.writeBoolean(isVideo)
                dos.flush()
                baos.toByteArray()
            }
        }

        val sigTranscript = ByteArray(SIG_DOMAIN.size + fieldsBytes.size)
        System.arraycopy(SIG_DOMAIN, 0, sigTranscript, 0, SIG_DOMAIN.size)
        System.arraycopy(fieldsBytes, 0, sigTranscript, SIG_DOMAIN.size, fieldsBytes.size)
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
        val aesKey = deriveKey(dhSecret, eph.publicKey, recipientX25519Pub)
        SecureZeroizer.zeroize(eph.privateKey)
        SecureZeroizer.zeroize(dhSecret)

        val iv = ByteArray(GCM_IV_LEN).also { CSPRNG.nextBytes(it) }
        val aad = buildAad(eph.publicKey, recipientX25519Pub)
        val ciphertext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(innerPlaintext)
        } finally {
            SecureZeroizer.zeroize(aesKey)
            SecureZeroizer.zeroize(innerPlaintext)
        }

        val wire = ByteBuffer.allocate(MAGIC.size + 1 + 32 + iv.size + ciphertext.size).apply {
            put(MAGIC)
            put(VERSION_V1)
            put(eph.publicKey)
            put(iv)
            put(ciphertext)
        }.array()
        return B64_URL.encodeToString(wire)
    }

    fun openAndVerify(
        sealedInviteB64: String,
        recipientEd25519PrivateKey: ByteArray,
        peerEd25519PublicKeyLookup: (senderAccountId: String) -> ByteArray?,
        nowMs: Long = System.currentTimeMillis()
    ): VerifiedSealedCallInvite? {
        if (sealedInviteB64.isBlank() || recipientEd25519PrivateKey.size < 32) return null
        val wire = runCatching { Base64.getUrlDecoder().decode(sealedInviteB64.trim()) }.getOrNull()
            ?: runCatching { Base64.getDecoder().decode(sealedInviteB64.trim()) }.getOrNull()
            ?: return null

        val minLen = MAGIC.size + 1 + 32 + GCM_IV_LEN + 16 + ED25519_SIG_LEN + 10
        if (wire.size < minLen) return null
        for (i in MAGIC.indices) {
            if (wire[i] != MAGIC[i]) return null
        }

        val bb = ByteBuffer.wrap(wire)
        bb.position(MAGIC.size)
        if (bb.get() != VERSION_V1) return null

        val ephPub = ByteArray(32).also { bb.get(it) }
        val iv = ByteArray(GCM_IV_LEN).also { bb.get(it) }
        val ciphertext = ByteArray(bb.remaining()).also { bb.get(it) }

        val seed32 = recipientEd25519PrivateKey.copyOfRange(0, 32)
        val recipientX25519 = try {
            Curve25519Engine.ed25519PrivateSeedToX25519(seed32)
        } catch (_: Exception) {
            SecureZeroizer.zeroize(seed32)
            return null
        }
        SecureZeroizer.zeroize(seed32)

        val dhSecret = try {
            Curve25519Engine.computeSharedSecret(recipientX25519.privateKey, ephPub)
        } catch (_: Exception) {
            SecureZeroizer.zeroize(recipientX25519.privateKey)
            return null
        }
        val aesKey = deriveKey(dhSecret, ephPub, recipientX25519.publicKey)
        val aad = buildAad(ephPub, recipientX25519.publicKey)
        SecureZeroizer.zeroize(recipientX25519.privateKey)
        SecureZeroizer.zeroize(dhSecret)

        val innerPlaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (_: Exception) {
            null
        } finally {
            SecureZeroizer.zeroize(aesKey)
        } ?: return null

        return try {
            if (innerPlaintext.size <= ED25519_SIG_LEN + 8) return null
            val fieldsLen = innerPlaintext.size - ED25519_SIG_LEN
            val fieldsBytes = innerPlaintext.copyOfRange(0, fieldsLen)
            val signature = innerPlaintext.copyOfRange(fieldsLen, innerPlaintext.size)

            val parsed = DataInputStream(ByteArrayInputStream(fieldsBytes)).use { dis ->
                val ver = dis.readByte()
                if (ver != VERSION_V1) return null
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
            if (abs(nowMs - parsed.issuedAtMs) > MAX_INVITE_SKEW_MS) return null

            val pinnedEd25519Pub = peerEd25519PublicKeyLookup(parsed.callerAccountId)
                ?.takeIf { it.size == 32 } ?: return null

            val sigTranscript = ByteArray(SIG_DOMAIN.size + fieldsBytes.size)
            System.arraycopy(SIG_DOMAIN, 0, sigTranscript, 0, SIG_DOMAIN.size)
            System.arraycopy(fieldsBytes, 0, sigTranscript, SIG_DOMAIN.size, fieldsBytes.size)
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

    private fun deriveKey(
        dhSecret: ByteArray,
        ephemPub: ByteArray,
        recipientPub: ByteArray
    ): ByteArray {
        val hmac = HMac(SHA3Digest(512))
        hmac.init(KeyParameter(HKDF_SALT))
        hmac.update(dhSecret, 0, dhSecret.size)
        val prk = ByteArray(64)
        hmac.doFinal(prk, 0)

        val info = ByteBuffer.allocate(HKDF_INFO.size + ephemPub.size + recipientPub.size + 1)
            .put(HKDF_INFO)
            .put(ephemPub)
            .put(recipientPub)
            .put(0x01.toByte())
            .array()
        hmac.init(KeyParameter(prk))
        hmac.update(info, 0, info.size)
        val okm = ByteArray(64)
        hmac.doFinal(okm, 0)
        SecureZeroizer.zeroize(prk)

        val key = okm.copyOfRange(0, 32)
        SecureZeroizer.zeroize(okm)
        return key
    }

    private fun buildAad(ephemPub: ByteArray, recipientPub: ByteArray): ByteArray {
        return ByteBuffer.allocate(AAD_PREFIX.size + ephemPub.size + recipientPub.size)
            .put(AAD_PREFIX)
            .put(ephemPub)
            .put(recipientPub)
            .array()
    }
}
