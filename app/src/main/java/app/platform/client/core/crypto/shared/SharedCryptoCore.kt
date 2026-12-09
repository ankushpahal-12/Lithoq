package app.platform.client.core.crypto.shared

import app.platform.client.core.crypto.ratchet.CryptoFramePadder
import app.platform.client.core.crypto.ratchet.FrameType
import app.platform.client.core.crypto.ratchet.PqTreeKemEngine
import app.platform.client.core.security.antiforensic.SecureZeroizer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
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
}
