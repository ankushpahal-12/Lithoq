package app.platform.client.core.crypto.ratchet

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
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Signal-style Sealed Sender Ephemeral AEAD Envelope ("LQSE") and Multi-Frame 4KB
 * Fragment Transport ("LQF1").
 *
 * Encrypts sender identity keys, inner FrameType (disguising KEY_EXCHANGE_INIT/GROUP_WELCOME
 * as uniform CHAT_MESSAGE externally), inner ratchet sequence numbers, and optional
 * signed Delivery Certificates under an anonymous single-use X25519 ephemeral ECDH session
 * to the recipient's identity key.
 */
object SealedSenderEnvelope {

    private val ENVELOPE_MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'S'.code.toByte(), 'E'.code.toByte())
    private const val VERSION_V1: Byte = 0x01
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128
    private const val HEADER_PREFIX_LEN = 4 + 1 + 32 + GCM_IV_LEN // 49 bytes before ciphertext

    private val SALT_SEALED = "Lithoq-SealedSender-Envelope-v1".toByteArray(StandardCharsets.UTF_8)
    private val INFO_AEAD_KEY = "SealedSender-AES256GCM-Key-v1".toByteArray(StandardCharsets.UTF_8)
    private val AAD_PREFIX = "LQSE_V1:".toByteArray(StandardCharsets.UTF_8)
    private val CSPRNG = SecureRandom()

    data class OpenedSealedEnvelope(
        val innerFrameType: FrameType,
        val innerSequenceNumber: Long,
        val senderCertificate: ByteArray,
        val innerPayload: ByteArray
    )

    fun isSealedEnvelope(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < HEADER_PREFIX_LEN + 16) return false
        for (i in ENVELOPE_MAGIC.indices) {
            if (bytes[i] != ENVELOPE_MAGIC[i]) return false
        }
        return true
    }

    /**
     * Seals an inner frame payload under an ephemeral X25519 keypair + AES-256-GCM AEAD
     * toward [recipientIdentityPublicKey] (Ed25519 wire key by default, or raw X25519).
     */
    fun seal(
        recipientIdentityPublicKey: ByteArray,
        innerFrameType: FrameType,
        innerSequenceNumber: Long,
        innerPayload: ByteArray,
        senderCertificate: ByteArray = ByteArray(0),
        recipientKeyIsEd25519: Boolean = true
    ): ByteArray {
        val recipientX25519Pub = if (recipientKeyIsEd25519) {
            Curve25519Engine.ed25519PublicToX25519(recipientIdentityPublicKey)
        } else {
            recipientIdentityPublicKey
        }
        require(recipientX25519Pub.size == 32) { "Recipient X25519 public key must be 32 bytes." }

        val ephKeyPair = Curve25519Engine.generateX25519KeyPair(CSPRNG)
        val dhSecret = Curve25519Engine.computeSharedSecret(ephKeyPair.privateKey, recipientX25519Pub)
        val aesKey = deriveSealedAeadKey(dhSecret, ephKeyPair.publicKey, recipientX25519Pub)
        SecureZeroizer.zeroize(ephKeyPair.privateKey)
        SecureZeroizer.zeroize(dhSecret)

        val iv = ByteArray(GCM_IV_LEN).also { CSPRNG.nextBytes(it) }
        val innerContainer = encodeInner(innerFrameType, innerSequenceNumber, senderCertificate, innerPayload)
        val aad = buildAad(ephKeyPair.publicKey, recipientX25519Pub)

        val ciphertext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(innerContainer)
        } finally {
            SecureZeroizer.zeroize(aesKey)
            SecureZeroizer.zeroize(innerContainer)
        }

        return ByteBuffer.allocate(ENVELOPE_MAGIC.size + 1 + 32 + iv.size + ciphertext.size).apply {
            put(ENVELOPE_MAGIC)
            put(VERSION_V1)
            put(ephKeyPair.publicKey)
            put(iv)
            put(ciphertext)
        }.array()
    }

    /**
     * Unseals a Sealed Sender envelope using the local recipient's Ed25519 private key seed (or X25519 keypair).
     */
    fun open(
        recipientIdentityPrivateKey: ByteArray,
        envelopeBytes: ByteArray,
        recipientKeyIsEd25519Seed: Boolean = true
    ): OpenedSealedEnvelope {
        require(isSealedEnvelope(envelopeBytes)) { "Not a valid Sealed Sender envelope." }
        val bb = ByteBuffer.wrap(envelopeBytes)
        bb.position(ENVELOPE_MAGIC.size)

        val version = bb.get()
        if (version != VERSION_V1) {
            throw SecurityException("Unsupported Sealed Sender envelope version: $version")
        }

        val ephPub = ByteArray(32).also { bb.get(it) }
        val iv = ByteArray(GCM_IV_LEN).also { bb.get(it) }
        val ciphertext = ByteArray(bb.remaining()).also { bb.get(it) }

        val recipientX25519 = if (recipientKeyIsEd25519Seed) {
            val seed32 = if (recipientIdentityPrivateKey.size >= 32) {
                recipientIdentityPrivateKey.copyOfRange(0, 32)
            } else {
                ByteArray(32).apply {
                    System.arraycopy(recipientIdentityPrivateKey, 0, this, 0, recipientIdentityPrivateKey.size)
                }
            }
            try {
                Curve25519Engine.ed25519PrivateSeedToX25519(seed32)
            } finally {
                SecureZeroizer.zeroize(seed32)
            }
        } else {
            Curve25519Engine.generateX25519KeyPairFromSeed(recipientIdentityPrivateKey)
        }

        val dhSecret = Curve25519Engine.computeSharedSecret(recipientX25519.privateKey, ephPub)
        val aesKey = deriveSealedAeadKey(dhSecret, ephPub, recipientX25519.publicKey)
        val aad = buildAad(ephPub, recipientX25519.publicKey)
        SecureZeroizer.zeroize(recipientX25519.privateKey)
        SecureZeroizer.zeroize(dhSecret)

        val innerPlaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } finally {
            SecureZeroizer.zeroize(aesKey)
        }

        return try {
            decodeInner(innerPlaintext)
        } finally {
            SecureZeroizer.zeroize(innerPlaintext)
        }
    }

    private fun deriveSealedAeadKey(
        dhSecret: ByteArray,
        ephemPub: ByteArray,
        recipientPub: ByteArray
    ): ByteArray {
        val hmac = HMac(SHA3Digest(512))
        hmac.init(KeyParameter(SALT_SEALED))
        hmac.update(dhSecret, 0, dhSecret.size)
        val prk = ByteArray(64)
        hmac.doFinal(prk, 0)

        val info = ByteBuffer.allocate(INFO_AEAD_KEY.size + 65)
            .put(INFO_AEAD_KEY)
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

    private fun encodeInner(
        innerFrameType: FrameType,
        innerSequenceNumber: Long,
        senderCertificate: ByteArray,
        innerPayload: ByteArray
    ): ByteArray {
        ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.writeByte(innerFrameType.code.toInt())
                dos.writeLong(innerSequenceNumber)
                dos.writeShort(senderCertificate.size)
                if (senderCertificate.isNotEmpty()) {
                    dos.write(senderCertificate)
                }
                dos.writeInt(innerPayload.size)
                if (innerPayload.isNotEmpty()) {
                    dos.write(innerPayload)
                }
                dos.flush()
                return baos.toByteArray()
            }
        }
    }

    private fun decodeInner(innerBytes: ByteArray): OpenedSealedEnvelope {
        ByteArrayInputStream(innerBytes).use { bais ->
            DataInputStream(bais).use { dis ->
                val frameType = FrameType.fromCode(dis.readByte())
                val innerSeq = dis.readLong()
                val certLen = dis.readShort().toInt() and 0xFFFF
                val cert = if (certLen > 0) ByteArray(certLen).also { dis.readFully(it) } else ByteArray(0)
                val payloadLen = dis.readInt()
                require(payloadLen >= 0 && payloadLen <= innerBytes.size) { "Invalid sealed inner payload size." }
                val payload = ByteArray(payloadLen).also { dis.readFully(it) }
                return OpenedSealedEnvelope(
                    innerFrameType = frameType,
                    innerSequenceNumber = innerSeq,
                    senderCertificate = cert,
                    innerPayload = payload
                )
            }
        }
    }
}

/**
 * Splits oversized Sealed Sender / PQXDH payloads (> 3,900 bytes) cleanly into fixed 4,096-byte
 * CryptoFramePadder + Sphinx-compatible fragments ("LQF1") and reassembles them with bounded state.
 */
object SealedFrameFragmenter {

    private val FRAG_MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte(), 'F'.code.toByte(), '1'.code.toByte())
    private const val FRAG_HEADER_BYTES = 4 + 16 + 1 + 1 + 2 // 24 bytes
    const val DEFAULT_MAX_CHUNK_TOTAL_BYTES = 3900
    private const val MAX_CHUNKS_PER_TRANSFER = 16
    private const val MAX_PENDING_TRANSFERS = 64
    private const val FRAGMENT_TTL_MS = 5 * 60 * 1000L
    private val CSPRNG = SecureRandom()

    private data class PendingAssembly(
        val totalChunks: Int,
        val chunks: Array<ByteArray?>,
        val createdAtMs: Long
    )

    private val pendingAssemblies = ConcurrentHashMap<String, PendingAssembly>()

    fun isFragment(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < FRAG_HEADER_BYTES) return false
        for (i in FRAG_MAGIC.indices) {
            if (bytes[i] != FRAG_MAGIC[i]) return false
        }
        return true
    }

    fun splitIfNeeded(
        payload: ByteArray,
        maxTotalFramePayloadBytes: Int = DEFAULT_MAX_CHUNK_TOTAL_BYTES
    ): List<ByteArray> {
        if (payload.size <= maxTotalFramePayloadBytes) {
            return listOf(payload)
        }
        val sliceCapacity = maxTotalFramePayloadBytes - FRAG_HEADER_BYTES
        require(sliceCapacity > 0) { "Fragment slice capacity must be positive." }

        val totalChunks = (payload.size + sliceCapacity - 1) / sliceCapacity
        require(totalChunks in 2..MAX_CHUNKS_PER_TRANSFER) {
            "Payload too large to fragment into $MAX_CHUNKS_PER_TRANSFER frames (${payload.size} bytes)."
        }

        val transferId = ByteArray(16).also { CSPRNG.nextBytes(it) }
        val fragments = ArrayList<ByteArray>(totalChunks)
        for (index in 0 until totalChunks) {
            val start = index * sliceCapacity
            val end = minOf(start + sliceCapacity, payload.size)
            val dataLen = end - start
            val fragment = ByteBuffer.allocate(FRAG_HEADER_BYTES + dataLen).apply {
                put(FRAG_MAGIC)
                put(transferId)
                put(index.toByte())
                put(totalChunks.toByte())
                putShort(dataLen.toShort())
                put(payload, start, dataLen)
            }.array()
            fragments.add(fragment)
        }
        return fragments
    }

    @Synchronized
    fun onChunkReceived(fragmentBytes: ByteArray): ByteArray? {
        if (!isFragment(fragmentBytes)) return null

        val now = System.currentTimeMillis()
        pendingAssemblies.entries.removeIf { (_, value) -> now - value.createdAtMs > FRAGMENT_TTL_MS }

        val bb = ByteBuffer.wrap(fragmentBytes)
        bb.position(FRAG_MAGIC.size)

        val transferId = ByteArray(16).also { bb.get(it) }
        val chunkIndex = bb.get().toInt() and 0xFF
        val totalChunks = bb.get().toInt() and 0xFF
        val dataLen = bb.short.toInt() and 0xFFFF

        if (totalChunks !in 2..MAX_CHUNKS_PER_TRANSFER || chunkIndex >= totalChunks || dataLen != bb.remaining()) {
            return null
        }

        val chunkData = ByteArray(dataLen).also { bb.get(it) }
        val key = transferId.joinToString("") { "%02x".format(it) }
        val assembly = pendingAssemblies[key] ?: run {
            if (pendingAssemblies.size >= MAX_PENDING_TRANSFERS) {
                val oldestKey = pendingAssemblies.entries.minByOrNull { it.value.createdAtMs }?.key
                if (oldestKey != null) pendingAssemblies.remove(oldestKey)
            }
            PendingAssembly(totalChunks, arrayOfNulls(totalChunks), now).also {
                pendingAssemblies[key] = it
            }
        }
        if (assembly.totalChunks != totalChunks) {
            pendingAssemblies.remove(key)
            return null
        }

        assembly.chunks[chunkIndex] = chunkData
        if (assembly.chunks.any { it == null }) {
            return null
        }

        pendingAssemblies.remove(key)
        val totalSize = assembly.chunks.sumOf { it!!.size }
        val combined = ByteArray(totalSize)
        var offset = 0
        for (part in assembly.chunks) {
            val bytes = part!!
            System.arraycopy(bytes, 0, combined, offset, bytes.size)
            SecureZeroizer.zeroize(bytes)
            offset += bytes.size
        }
        return combined
    }

    fun clearPendingForTests() {
        pendingAssemblies.clear()
    }
}
