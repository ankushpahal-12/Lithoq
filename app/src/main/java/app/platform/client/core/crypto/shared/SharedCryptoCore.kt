package app.platform.client.core.crypto.shared

import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.ratchet.CryptoFramePadder
import app.platform.client.core.crypto.ratchet.FrameType
import app.platform.client.core.crypto.ratchet.PqTreeKemEngine
import app.platform.client.core.security.antiforensic.SecureZeroizer
import org.bouncycastle.crypto.digests.SHA3Digest
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Canonical Shared Cryptography Facade on Android.
 *
 * Delegates hot cryptographic operations (HKDF-SHA3-512, 4,096B frame normalization,
 * SFrame per-sender subkey derivation, and `"LQSY"` multi-device sync envelopes) to the
 * compiled Rust `lithoq-crypto-ffi` engine when bundled, falling back transparently to
 * wire-identical JCA/BouncyCastle implementations when running pure JVM/Kotlin builds.
 */
object SharedCryptoCore {

    private val CSPRNG = SecureRandom()
    private val SYNC_MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'S'.code.toByte(), 'Y'.code.toByte())
    private const val SYNC_VERSION: Byte = 1
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_LEN_BYTES = 16
    private const val SYNC_INFO = "LITHOQ-DEVICE-SYNC-ENVELOPE-V1"

    fun activeEngine(): String =
        if (RustCryptoCoreNativeBridge.isAvailable()) "rust-ffi" else "kotlin-jca-bc-parity"

    fun hkdfSha3512(ikm: ByteArray, salt: ByteArray?, info: String, outputLength: Int): ByteArray {
        require(outputLength in 1..16_320) { "HKDF output length must be 1..16320 bytes" }
        val infoBytes = info.toByteArray(StandardCharsets.UTF_8)
        if (RustCryptoCoreNativeBridge.isAvailable()) {
            return RustCryptoCoreNativeBridge.nativeHkdfSha3512(ikm, salt, infoBytes, outputLength)
        }
        return PqTreeKemEngine.hkdfSha3_512(ikm, salt, info, outputLength)
    }

    fun packFrame4096(
        type: FrameType,
        sequenceNumber: Long,
        timestampMillis: Long,
        blindedMailboxId: ByteArray?,
        payload: ByteArray?
    ): ByteArray {
        val mailbox = if (blindedMailboxId != null && blindedMailboxId.size == 32) {
            blindedMailboxId
        } else {
            ByteArray(32)
        }
        val body = payload ?: ByteArray(0)
        if (RustCryptoCoreNativeBridge.isAvailable()) {
            return RustCryptoCoreNativeBridge.nativePackFrame4096(
                type.code,
                sequenceNumber,
                timestampMillis,
                mailbox,
                body
            )
        }
        return CryptoFramePadder.packFrame(type, sequenceNumber, timestampMillis, mailbox, body)
    }

    fun deriveSFrameSenderSubkey(
        callId: String,
        epochNumber: Long,
        participantTag: String,
        mediaRootKey32: ByteArray
    ): ByteArray {
        require(mediaRootKey32.size == 32) { "SFrame mediaRootKey must be 32 bytes" }
        if (RustCryptoCoreNativeBridge.isAvailable()) {
            return RustCryptoCoreNativeBridge.nativeSFrameSenderSubkey(
                callId,
                epochNumber,
                participantTag,
                mediaRootKey32
            )
        }
        val baseTag = participantTag.removeSuffix("-audio").removeSuffix("-video")
        val md = MessageDigest.getInstance("SHA-256")
        md.update("LITHOQ-SFRAME-SENDER-V1|".toByteArray(StandardCharsets.UTF_8))
        md.update(callId.toByteArray(StandardCharsets.UTF_8))
        md.update('|'.code.toByte())
        md.update(epochNumber.toString().toByteArray(StandardCharsets.UTF_8))
        md.update('|'.code.toByte())
        md.update(baseTag.toByteArray(StandardCharsets.UTF_8))
        md.update('|'.code.toByte())
        md.update(mediaRootKey32)
        return md.digest()
    }

    fun deriveDeviceSyncKey(accountSyncSeed32: ByteArray, accountId: String): ByteArray {
        require(accountSyncSeed32.size == 32) { "Account sync seed must be 32 bytes" }
        if (RustCryptoCoreNativeBridge.isAvailable()) {
            return RustCryptoCoreNativeBridge.nativeDeriveSyncKey(accountSyncSeed32, accountId)
        }
        return PqTreeKemEngine.hkdfSha3_512(
            ikm = accountSyncSeed32,
            salt = accountId.toByteArray(StandardCharsets.UTF_8),
            info = SYNC_INFO,
            outputLength = 32
        )
    }

    fun sealSyncEnvelope(
        syncKey32: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        plaintext: ByteArray
    ): ByteArray {
        require(syncKey32.size == 32) { "Sync key must be 32 bytes" }
        if (RustCryptoCoreNativeBridge.isAvailable()) {
            return RustCryptoCoreNativeBridge.nativeSealSyncEnvelope(
                syncKey32,
                accountId,
                senderDeviceId,
                envelopeType,
                syncEpoch,
                plaintext
            )
        }
        val iv = ByteArray(GCM_IV_LEN).also { CSPRNG.nextBytes(it) }
        val aad = "LITHOQ-SYNC-V1|$accountId|$senderDeviceId|$envelopeType|$syncEpoch"
            .toByteArray(StandardCharsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val keySpec = SecretKeySpec(syncKey32, "AES")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)

        val out = ByteArray(5 + GCM_IV_LEN + ciphertext.size)
        System.arraycopy(SYNC_MAGIC, 0, out, 0, 4)
        out[4] = SYNC_VERSION
        System.arraycopy(iv, 0, out, 5, GCM_IV_LEN)
        System.arraycopy(ciphertext, 0, out, 17, ciphertext.size)
        SecureZeroizer.wipe(iv)
        return out
    }

    fun openSyncEnvelope(
        syncKey32: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        wire: ByteArray
    ): ByteArray {
        require(syncKey32.size == 32) { "Sync key must be 32 bytes" }
        if (RustCryptoCoreNativeBridge.isAvailable()) {
            return RustCryptoCoreNativeBridge.nativeOpenSyncEnvelope(
                syncKey32,
                accountId,
                senderDeviceId,
                envelopeType,
                syncEpoch,
                wire
            )
        }
        if (wire.size <= 5 + GCM_IV_LEN + GCM_TAG_LEN_BYTES) {
            throw SecurityException("Truncated companion sync envelope.")
        }
        for (i in 0 until 4) {
            if (wire[i] != SYNC_MAGIC[i]) {
                throw SecurityException("Invalid companion sync envelope magic.")
            }
        }
        if (wire[4] != SYNC_VERSION) {
            throw SecurityException("Unsupported companion sync envelope version: ${wire[4]}")
        }
        val iv = wire.copyOfRange(5, 17)
        val ciphertext = wire.copyOfRange(17, wire.size)
        val aad = "LITHOQ-SYNC-V1|$accountId|$senderDeviceId|$envelopeType|$syncEpoch"
            .toByteArray(StandardCharsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(syncKey32, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    const val SYNC_ENVELOPE_VERSION_V1: Int = 1
    const val SYNC_ENVELOPE_VERSION_V2: Int = 2
    private const val ED25519_PUB_LEN = 32
    private const val ED25519_SIG_LEN = 64

    data class ParsedSyncV2Frame(
        val iv: ByteArray,
        val ciphertextWithTag: ByteArray,
        val ed25519Signature: ByteArray,
        val mldsaSignature: ByteArray
    )

    fun parseSyncEnvelopeVersion(wire: ByteArray): Int {
        if (wire.size < 5 || wire[0] != SYNC_MAGIC[0] || wire[1] != SYNC_MAGIC[1]
            || wire[2] != SYNC_MAGIC[2] || wire[3] != SYNC_MAGIC[3]
        ) {
            throw SecurityException("Encrypted sync payload missing canonical LQSY envelope magic.")
        }
        return wire[4].toInt() and 0xFF
    }

    fun sha3_512Hex(input: ByteArray): String {
        val digest = SHA3Digest(512)
        digest.update(input, 0, input.size)
        val out = ByteArray(64)
        digest.doFinal(out, 0)
        val hexChars = "0123456789abcdef"
        val sb = StringBuilder(out.size * 2)
        for (b in out) {
            val v = b.toInt() and 0xFF
            sb.append(hexChars[v ushr 4])
            sb.append(hexChars[v and 0x0F])
        }
        return sb.toString()
    }

    fun computeCompanionSigningKeyHash(
        mldsaPublicKey: ByteArray,
        ed25519PublicKey: ByteArray
    ): ByteArray {
        require(mldsaPublicKey.isNotEmpty() && ed25519PublicKey.size == ED25519_PUB_LEN) {
            "Valid ML-DSA-44 and 32-byte Ed25519 public keys are required."
        }
        val md = MessageDigest.getInstance("SHA-256")
        md.update(mldsaPublicKey)
        md.update(ed25519PublicKey)
        return md.digest()
    }

    fun buildSyncEnvelopeV2Transcript(
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        iv: ByteArray,
        ciphertextWithTag: ByteArray
    ): ByteArray {
        require(iv.size == GCM_IV_LEN) { "IV must be 12 bytes." }
        val prefix = "LITHOQ_LQSY_SIG_V2|" +
            "${accountId.trim().uppercase(Locale.ROOT)}|" +
            "${senderDeviceId.trim()}|" +
            "${envelopeType.trim().uppercase(Locale.ROOT)}|" +
            "$syncEpoch|"
        return ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.write(prefix.toByteArray(StandardCharsets.UTF_8))
                dos.write(iv)
                dos.writeInt(ciphertextWithTag.size)
                dos.write(ciphertextWithTag)
                dos.flush()
            }
            baos.toByteArray()
        }
    }

    private fun buildSyncV2Aad(
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long
    ): ByteArray {
        return ("LITHOQ-SYNC-V2|" +
            "${accountId.trim().uppercase(Locale.ROOT)}|" +
            "${senderDeviceId.trim()}|" +
            "${envelopeType.trim().uppercase(Locale.ROOT)}|" +
            "$syncEpoch")
            .toByteArray(StandardCharsets.UTF_8)
    }

    fun parseSyncEnvelopeV2Frame(wire: ByteArray): ParsedSyncV2Frame {
        val ver = parseSyncEnvelopeVersion(wire)
        if (ver != SYNC_ENVELOPE_VERSION_V2) {
            throw SecurityException("Expected LQSY version 2 envelope, got version=$ver")
        }
        // Header(5) + IV(12) + ctLen(4) + minCt(tag+1=17) + edSig(64) + mldsaLen(2) + minMldsa(1)
        if (wire.size < 5 + GCM_IV_LEN + 4 + GCM_TAG_LEN_BYTES + 1 + ED25519_SIG_LEN + 2 + 1) {
            throw SecurityException("Truncated LQSY v2 envelope.")
        }
        val buf = ByteBuffer.wrap(wire)
        buf.position(5)
        val iv = ByteArray(GCM_IV_LEN)
        buf.get(iv)
        val ctLen = buf.getInt()
        if (ctLen <= GCM_TAG_LEN_BYTES || ctLen > buf.remaining() - ED25519_SIG_LEN - 2) {
            throw SecurityException("Invalid LQSY v2 ciphertext length field.")
        }
        val ciphertextWithTag = ByteArray(ctLen)
        buf.get(ciphertextWithTag)
        val edSig = ByteArray(ED25519_SIG_LEN)
        buf.get(edSig)
        val mldsaSigLen = buf.getShort().toInt() and 0xFFFF
        if (mldsaSigLen <= 0 || mldsaSigLen != buf.remaining()) {
            throw SecurityException("Invalid LQSY v2 ML-DSA-44 signature length field.")
        }
        val mldsaSig = ByteArray(mldsaSigLen)
        buf.get(mldsaSig)
        return ParsedSyncV2Frame(iv, ciphertextWithTag, edSig, mldsaSig)
    }

    fun sealSyncEnvelopeV2(
        syncKey32: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        plaintext: ByteArray,
        senderEd25519PrivateKey: ByteArray,
        senderMldsaPrivateKey: ByteArray,
        senderMldsaPublicKey: ByteArray? = null
    ): ByteArray {
        require(syncKey32.size == 32) { "Sync key must be strictly 32 bytes" }
        require(senderEd25519PrivateKey.size == ED25519_PUB_LEN) {
            "Sender Ed25519 private key must be strictly 32 bytes"
        }
        require(senderMldsaPrivateKey.isNotEmpty()) {
            "Sender ML-DSA-44 private key is required"
        }
        val iv = ByteArray(GCM_IV_LEN).also { CSPRNG.nextBytes(it) }
        val aad = buildSyncV2Aad(accountId, senderDeviceId, envelopeType, syncEpoch)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(syncKey32, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val ciphertextWithTag = cipher.doFinal(plaintext)

        val transcript = buildSyncEnvelopeV2Transcript(
            accountId = accountId,
            senderDeviceId = senderDeviceId,
            envelopeType = envelopeType,
            syncEpoch = syncEpoch,
            iv = iv,
            ciphertextWithTag = ciphertextWithTag
        )
        val edSig = Curve25519Engine.signEd25519(transcript, senderEd25519PrivateKey)
        require(edSig.size == ED25519_SIG_LEN) { "Expected 64-byte Ed25519 signature." }
        val mldsaSig = MlDsaEngine.sign(transcript, senderMldsaPrivateKey, senderMldsaPublicKey)
        require(mldsaSig.isNotEmpty() && mldsaSig.size <= 0xFFFF) {
            "Invalid ML-DSA-44 signature length: ${mldsaSig.size}"
        }

        return ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.write(SYNC_MAGIC)
                dos.writeByte(SYNC_ENVELOPE_VERSION_V2)
                dos.write(iv)
                dos.writeInt(ciphertextWithTag.size)
                dos.write(ciphertextWithTag)
                dos.write(edSig)
                dos.writeShort(mldsaSig.size)
                dos.write(mldsaSig)
                dos.flush()
            }
            baos.toByteArray()
        }
    }

    fun verifySyncEnvelopeV2Signatures(
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        wire: ByteArray,
        senderEd25519PublicKey: ByteArray,
        senderMldsaPublicKey: ByteArray
    ): ParsedSyncV2Frame {
        if (senderEd25519PublicKey.size != ED25519_PUB_LEN) {
            throw SecurityException("Missing or invalid pinned Ed25519 sync signing key.")
        }
        if (senderMldsaPublicKey.isEmpty()) {
            throw SecurityException("Missing pinned ML-DSA-44 sync signing key.")
        }
        val frame = parseSyncEnvelopeV2Frame(wire)
        val transcript = buildSyncEnvelopeV2Transcript(
            accountId = accountId,
            senderDeviceId = senderDeviceId,
            envelopeType = envelopeType,
            syncEpoch = syncEpoch,
            iv = frame.iv,
            ciphertextWithTag = frame.ciphertextWithTag
        )
        if (!Curve25519Engine.verifyEd25519(transcript, frame.ed25519Signature, senderEd25519PublicKey)) {
            throw SecurityException("Invalid LQSY v2 Ed25519 device signature.")
        }
        if (!MlDsaEngine.verify(transcript, frame.mldsaSignature, senderMldsaPublicKey)) {
            throw SecurityException("Invalid LQSY v2 ML-DSA-44 post-quantum device signature.")
        }
        return frame
    }

    fun verifyAndOpenSyncEnvelopeV2(
        syncKey32: ByteArray,
        accountId: String,
        senderDeviceId: String,
        envelopeType: String,
        syncEpoch: Long,
        wire: ByteArray,
        senderEd25519PublicKey: ByteArray,
        senderMldsaPublicKey: ByteArray
    ): ByteArray {
        require(syncKey32.size == 32) { "Sync key must be strictly 32 bytes" }
        val frame = verifySyncEnvelopeV2Signatures(
            accountId = accountId,
            senderDeviceId = senderDeviceId,
            envelopeType = envelopeType,
            syncEpoch = syncEpoch,
            wire = wire,
            senderEd25519PublicKey = senderEd25519PublicKey,
            senderMldsaPublicKey = senderMldsaPublicKey
        )
        val aad = buildSyncV2Aad(accountId, senderDeviceId, envelopeType, syncEpoch)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(syncKey32, "AES"), GCMParameterSpec(128, frame.iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(frame.ciphertextWithTag)
    }
}
