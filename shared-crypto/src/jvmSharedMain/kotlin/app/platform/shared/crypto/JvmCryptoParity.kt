package app.platform.shared.crypto

import org.bouncycastle.crypto.digests.SHA3Digest
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.KeyParameter
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object JvmCryptoParity {
    private const val EXACT_FRAME_SIZE = 4096
    private const val HEADER_SIZE = 51
    private const val MAX_PAYLOAD_SIZE = EXACT_FRAME_SIZE - HEADER_SIZE
    private val SYNC_MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'S'.code.toByte(), 'Y'.code.toByte())
    private const val SYNC_VERSION: Byte = 1
    private val CSPRNG = SecureRandom()

    fun hkdfSha3512(ikm: ByteArray, salt: ByteArray?, info: ByteArray, outputLength: Int): ByteArray {
        require(outputLength in 1..16_320) { "HKDF output length must be 1..16320 bytes" }
        val hashLen = 64
        val actualSalt = if (salt == null || salt.isEmpty()) ByteArray(hashLen) else salt

        val prkMac = HMac(SHA3Digest(512))
        prkMac.init(KeyParameter(actualSalt))
        prkMac.update(ikm, 0, ikm.size)
        val prk = ByteArray(hashLen)
        prkMac.doFinal(prk, 0)

        val okm = ByteArray(outputLength)
        var prev = ByteArray(0)
        try {
            var offset = 0
            var counter = 1
            val expandMac = HMac(SHA3Digest(512))
            while (offset < outputLength) {
                expandMac.init(KeyParameter(prk))
                if (prev.isNotEmpty()) {
                    expandMac.update(prev, 0, prev.size)
                }
                expandMac.update(info, 0, info.size)
                expandMac.update(counter.toByte())
                val nextPrev = ByteArray(hashLen)
                expandMac.doFinal(nextPrev, 0)
                prev.fill(0)
                prev = nextPrev

                val copyLen = minOf(hashLen, outputLength - offset)
                System.arraycopy(prev, 0, okm, offset, copyLen)
                offset += copyLen
                counter++
            }
            return okm
        } finally {
            prk.fill(0)
            prev.fill(0)
        }
    }

    fun packFrame4096(
        frameType: Byte,
        sequenceNumber: Long,
        timestampMillis: Long,
        blindedMailboxId32: ByteArray,
        payload: ByteArray
    ): ByteArray {
        require(blindedMailboxId32.size == 32) { "mailboxId must be 32 bytes" }
        require(payload.size <= MAX_PAYLOAD_SIZE) { "payload exceeds 4045 bytes" }

        val frame = ByteArray(EXACT_FRAME_SIZE)
        val buf = ByteBuffer.wrap(frame)
        buf.put(frameType)
        buf.putShort(payload.size.toShort())
        buf.putLong(sequenceNumber)
        buf.putLong(timestampMillis)
        buf.put(blindedMailboxId32)
        if (payload.isNotEmpty()) {
            buf.put(payload)
        }
        val remaining = EXACT_FRAME_SIZE - buf.position()
        if (remaining > 0) {
            val chaff = ByteArray(remaining)
            CSPRNG.nextBytes(chaff)
            buf.put(chaff)
        }
        return frame
    }

    fun deriveSFrameSenderSubkey(
        callId: String,
        epochNumber: Long,
        participantTag: String,
        mediaRootKey32: ByteArray
    ): ByteArray {
        require(mediaRootKey32.size == 32) { "mediaRootKey must be 32 bytes" }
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

    fun deriveSyncKey(accountSyncSeed32: ByteArray, accountId: String): ByteArray {
        require(accountSyncSeed32.size == 32) { "sync seed must be 32 bytes" }
        return hkdfSha3512(
            ikm = accountSyncSeed32,
            salt = accountId.toByteArray(StandardCharsets.UTF_8),
            info = "LITHOQ-DEVICE-SYNC-ENVELOPE-V1".toByteArray(StandardCharsets.UTF_8),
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
        require(syncKey32.size == 32) { "sync key must be 32 bytes" }
        val iv = ByteArray(12).also { CSPRNG.nextBytes(it) }
        val aad = "LITHOQ-SYNC-V1|$accountId|$senderDeviceId|$envelopeType|$syncEpoch"
            .toByteArray(StandardCharsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(syncKey32, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)

        val out = ByteArray(5 + iv.size + ciphertext.size)
        System.arraycopy(SYNC_MAGIC, 0, out, 0, 4)
        out[4] = SYNC_VERSION
        System.arraycopy(iv, 0, out, 5, iv.size)
        System.arraycopy(ciphertext, 0, out, 17, ciphertext.size)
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
        require(syncKey32.size == 32) { "sync key must be 32 bytes" }
        require(wire.size > 5 + 12 + 16) { "truncated sync envelope" }
        require(wire[0] == SYNC_MAGIC[0] && wire[1] == SYNC_MAGIC[1] && wire[2] == SYNC_MAGIC[2] && wire[3] == SYNC_MAGIC[3] && wire[4] == SYNC_VERSION) {
            "unsupported sync envelope header"
        }
        val iv = wire.copyOfRange(5, 17)
        val ct = wire.copyOfRange(17, wire.size)
        val aad = "LITHOQ-SYNC-V1|$accountId|$senderDeviceId|$envelopeType|$syncEpoch"
            .toByteArray(StandardCharsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(syncKey32, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ct)
    }
}
