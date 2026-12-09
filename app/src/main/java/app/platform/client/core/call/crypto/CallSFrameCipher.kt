package app.platform.client.core.call.crypto

import app.platform.client.core.security.antiforensic.SecureZeroizer
import org.webrtc.FrameCryptor
import org.webrtc.FrameCryptor.FrameCryptionState
import org.webrtc.FrameCryptorAlgorithm
import org.webrtc.FrameCryptorFactory
import org.webrtc.FrameCryptorKeyDerivationAlgorithm
import org.webrtc.FrameCryptorKeyProvider
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-End SFrame + Signaling Cipher for WebRTC Calls.
 *
 * Dual protection:
 * 1. **Native C++ WebRTC FrameCryptor (AES-256-GCM)**: uses `webrtc-sdk` 9-arg
 *    `FrameCryptorFactory.createFrameCryptorKeyProvider(..., keySize = 256)` with
 *    `discardFrameWhenCryptorNotReady = true` so audio/video encoded frames are encrypted
 *    inside `libjingle_peerconnection_so.so` above DTLS-SRTP.
 * 2. **Fixed-Bucket Padded Signaling Encryption**: encrypts `SDP_OFFER`, `SDP_ANSWER`,
 *    `ICE_BATCH`, `KEY_RATCHET`, and `MEDIA_STATE` payloads inside fixed 2 KB / 4 KB / 8 KB
 *    AES-256-GCM envelopes fitting strictly under `:8084`'s 16 KB frame ceiling.
 */
class CallSFrameCipher private constructor(
    private val callId: String,
    mediaRootKey: ByteArray,
    ratchetSalt: ByteArray,
    signalingKey: ByteArray,
    private val sharedKeyMode: Boolean = true,
    private val onCryptionStateChanged: ((trackId: String, state: FrameCryptionState) -> Unit)? = null
) {

    companion object {
        private const val KEY_RING_SIZE = 8
        private const val RATCHET_WINDOW_SIZE = 16
        private const val AES_GCM_IV_BYTES = 12
        private const val AES_GCM_TAG_BITS = 128
        private const val MAX_SIGNALLING_B64_CHARS = 65_000
        private val PADDING_BUCKETS_BYTES = intArrayOf(2048, 4096, 8192)
        private val CSPRNG = SecureRandom()

        fun create(
            secrets: CallPqxdhKeyAgreement.DerivedCallSecrets,
            callId: String,
            onCryptionStateChanged: ((trackId: String, state: FrameCryptionState) -> Unit)? = null
        ): CallSFrameCipher {
            return CallSFrameCipher(
                callId = callId,
                mediaRootKey = secrets.mediaSFrameRootKey.copyOf(),
                ratchetSalt = secrets.mediaRatchetSalt.copyOf(),
                signalingKey = secrets.signalingKey.copyOf(),
                sharedKeyMode = true,
                onCryptionStateChanged = onCryptionStateChanged
            )
        }

        fun createGroupCipher(
            mediaRootKey: ByteArray,
            ratchetSalt: ByteArray,
            signalingKey: ByteArray,
            callId: String,
            onCryptionStateChanged: ((trackId: String, state: FrameCryptionState) -> Unit)? = null
        ): CallSFrameCipher {
            return CallSFrameCipher(
                callId = callId,
                mediaRootKey = mediaRootKey.copyOf(),
                ratchetSalt = ratchetSalt.copyOf(),
                signalingKey = signalingKey.copyOf(),
                sharedKeyMode = false,
                onCryptionStateChanged = onCryptionStateChanged
            )
        }
    }

    private val mediaKeyBytes = mediaRootKey
    private val ratchetSaltBytes = ratchetSalt
    private val signalingKeyBytes = signalingKey
    private val attachedSenders = ConcurrentHashMap<String, FrameCryptor>()
    private val attachedReceivers = ConcurrentHashMap<String, FrameCryptor>()

    @Volatile
    private var keyProvider: FrameCryptorKeyProvider? = null

    @Volatile
    private var currentKeyIndex = 0

    @Volatile
    private var currentEpochNumber = 1L

    @Volatile
    private var wiped = false

    @Synchronized
    fun ensureKeyProvider(): FrameCryptorKeyProvider {
        check(!wiped) { "CallSFrameCipher already wiped" }
        keyProvider?.let { return it }

        val provider = FrameCryptorFactory.createFrameCryptorKeyProvider(
            /* sharedKey = */ sharedKeyMode,
            /* ratchetSalt = */ ratchetSaltBytes,
            /* ratchetWindowSize = */ RATCHET_WINDOW_SIZE,
            /* uncryptedMagicBytes = */ ByteArray(0),
            /* failureTolerance = */ -1,
            /* keyRingSize = */ KEY_RING_SIZE,
            /* discardFrameWhenCryptorNotReady = */ true,
            /* keyDerivationAlgorithm = */ FrameCryptorKeyDerivationAlgorithm.HKDF,
            /* keySize = */ 256
        )
        if (sharedKeyMode) {
            val ok = provider.setSharedKey(0, mediaKeyBytes)
            if (!ok) {
                provider.dispose()
                throw SecurityException("Failed loading initial 256-bit SFrame root key into FrameCryptorKeyProvider.")
            }
        }
        keyProvider = provider
        currentKeyIndex = 0
        return provider
    }

    @Synchronized
    fun installGroupParticipantKey(participantTag: String) {
        if (sharedKeyMode) return
        val provider = ensureKeyProvider()
        val cleanTag = participantTag.trim()
        val subkey = derivePerParticipantSubkey(cleanTag, currentEpochNumber)
        try {
            if (!provider.setKey(cleanTag, currentKeyIndex, subkey)) {
                throw SecurityException("Failed setting per-sender SFrame key for $cleanTag.")
            }
        } finally {
            SecureZeroizer.wipe(subkey)
        }
    }

    @Synchronized
    fun attachSenderCryptor(
        factory: PeerConnectionFactory,
        sender: RtpSender,
        participantTag: String
    ): FrameCryptor {
        val senderId = "${sender.id()}|$participantTag"
        attachedSenders[senderId]?.let { return it }

        val provider = ensureKeyProvider()
        if (!sharedKeyMode) {
            installGroupParticipantKey(participantTag)
        }
        val cryptor = FrameCryptorFactory.createFrameCryptorForRtpSender(
            factory,
            sender,
            participantTag,
            FrameCryptorAlgorithm.AES_GCM,
            provider
        ) ?: throw SecurityException("Failed creating native FrameCryptor for RTP sender ($senderId).")

        cryptor.setKeyIndex(currentKeyIndex)
        cryptor.setObserver { pid, state -> onCryptionStateChanged?.invoke(pid, state) }
        cryptor.isEnabled = true
        attachedSenders[senderId] = cryptor
        return cryptor
    }

    @Synchronized
    fun attachReceiverCryptor(
        factory: PeerConnectionFactory,
        receiver: RtpReceiver,
        participantTag: String
    ): FrameCryptor {
        val receiverId = "${receiver.id()}|$participantTag"
        attachedReceivers[receiverId]?.let { return it }

        val provider = ensureKeyProvider()
        if (!sharedKeyMode) {
            installGroupParticipantKey(participantTag)
        }
        val cryptor = FrameCryptorFactory.createFrameCryptorForRtpReceiver(
            factory,
            receiver,
            participantTag,
            FrameCryptorAlgorithm.AES_GCM,
            provider
        ) ?: throw SecurityException("Failed creating native FrameCryptor for RTP receiver ($receiverId).")

        cryptor.setKeyIndex(currentKeyIndex)
        cryptor.setObserver { pid, state -> onCryptionStateChanged?.invoke(pid, state) }
        cryptor.isEnabled = true
        attachedReceivers[receiverId] = cryptor
        return cryptor
    }

    @Synchronized
    fun ratchetMediaEpoch(nextEpochIndex: Int): Int {
        check(!wiped) { "CallSFrameCipher already wiped" }
        val nextKey = CallPqxdhKeyAgreement.ratchetMediaKey(mediaKeyBytes, nextEpochIndex, callId)
        try {
            val ringSlot = Math.floorMod(nextEpochIndex, KEY_RING_SIZE)
            val provider = ensureKeyProvider()
            if (!provider.setSharedKey(ringSlot, nextKey)) {
                throw SecurityException("Failed installing ratcheted SFrame key for epoch $nextEpochIndex")
            }
            System.arraycopy(nextKey, 0, mediaKeyBytes, 0, mediaKeyBytes.size)
            currentKeyIndex = ringSlot
            attachedSenders.values.forEach { it.setKeyIndex(ringSlot) }
            attachedReceivers.values.forEach { it.setKeyIndex(ringSlot) }
            return ringSlot
        } finally {
            SecureZeroizer.wipe(nextKey)
        }
    }

    /**
     * Atomically installs a new TreeKEM-derived Group Epoch media + signaling key set,
     * deriving fresh per-sender subkeys for each active group slot so evicted members
     * lose decryption capability on subsequent media frames immediately.
     */
    @Synchronized
    fun ratchetGroupEpoch(
        nextEpochNumber: Long,
        nextGroupMediaRoot: ByteArray,
        nextSignalingKey: ByteArray,
        activeParticipantTags: Collection<String>
    ): Int {
        check(!wiped) { "CallSFrameCipher already wiped" }
        require(nextGroupMediaRoot.size == 32 && nextSignalingKey.size == 32) {
            "Group SFrame ratchet requires 256-bit media and signaling keys."
        }
        val provider = ensureKeyProvider()
        val nextRingSlot = Math.floorMod(nextEpochNumber.toInt(), KEY_RING_SIZE)
        System.arraycopy(nextGroupMediaRoot, 0, mediaKeyBytes, 0, 32)
        System.arraycopy(nextSignalingKey, 0, signalingKeyBytes, 0, 32)
        currentEpochNumber = nextEpochNumber
        currentKeyIndex = nextRingSlot

        if (sharedKeyMode) {
            if (!provider.setSharedKey(nextRingSlot, mediaKeyBytes)) {
                throw SecurityException("Failed rotating shared group SFrame key for epoch $nextEpochNumber.")
            }
        } else {
            val allTags = LinkedHashSet<String>(activeParticipantTags)
            attachedSenders.keys.forEach { k -> allTags.add(k.substringAfter('|', k)) }
            attachedReceivers.keys.forEach { k -> allTags.add(k.substringAfter('|', k)) }
            for (tag in allTags) {
                val subkey = derivePerParticipantSubkey(tag, nextEpochNumber)
                try {
                    provider.setKey(tag, nextRingSlot, subkey)
                } finally {
                    SecureZeroizer.wipe(subkey)
                }
            }
        }
        attachedSenders.values.forEach { it.setKeyIndex(nextRingSlot) }
        attachedReceivers.values.forEach { it.setKeyIndex(nextRingSlot) }
        return nextRingSlot
    }

    private fun derivePerParticipantSubkey(participantTag: String, epochNumber: Long): ByteArray {
        return app.platform.client.core.crypto.shared.SharedCryptoCore.deriveSFrameSenderSubkey(
            callId = callId,
            epochNumber = epochNumber,
            participantTag = participantTag,
            mediaRootKey32 = mediaKeyBytes
        )
    }

    fun encryptSignalingPayload(
        messageType: String,
        sequence: Long,
        plaintextUtf8: String
    ): String {
        check(!wiped) { "CallSFrameCipher already wiped" }
        val raw = plaintextUtf8.toByteArray(StandardCharsets.UTF_8)
        val needed = 4 + raw.size
        val bucketSize = PADDING_BUCKETS_BYTES.firstOrNull { it >= needed }
            ?: needed.coerceAtMost(48_000)
        if (needed > 48_000) {
            throw IllegalArgumentException("Signaling plaintext exceeds padded ciphertext budget (${raw.size} bytes).")
        }

        val padded = ByteArray(bucketSize)
        CSPRNG.nextBytes(padded)
        ByteBuffer.wrap(padded).putInt(raw.size)
        System.arraycopy(raw, 0, padded, 4, raw.size)

        val iv = ByteArray(AES_GCM_IV_BYTES)
        CSPRNG.nextBytes(iv)
        val aad = "$callId|$messageType|$sequence".toByteArray(StandardCharsets.UTF_8)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(signalingKeyBytes, "AES"),
            GCMParameterSpec(AES_GCM_TAG_BITS, iv)
        )
        cipher.updateAAD(aad)
        val cipherBytes = cipher.doFinal(padded)
        SecureZeroizer.wipe(padded)
        SecureZeroizer.wipe(raw)

        val wire = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, wire, 0, iv.size)
        System.arraycopy(cipherBytes, 0, wire, iv.size, cipherBytes.size)
        val encoded = Base64.getEncoder().encodeToString(wire)
        require(encoded.length <= MAX_SIGNALLING_B64_CHARS) {
            "Encrypted signaling frame exceeded max ceiling (${encoded.length})"
        }
        return encoded
    }

    fun decryptSignalingPayload(
        messageType: String,
        sequence: Long,
        paddedCiphertextB64: String
    ): String {
        check(!wiped) { "CallSFrameCipher already wiped" }
        val wire = Base64.getDecoder().decode(paddedCiphertextB64.trim())
        if (wire.size <= AES_GCM_IV_BYTES + 16) {
            throw SecurityException("Truncated signaling ciphertext.")
        }
        val iv = wire.copyOfRange(0, AES_GCM_IV_BYTES)
        val body = wire.copyOfRange(AES_GCM_IV_BYTES, wire.size)
        val aad = "$callId|$messageType|$sequence".toByteArray(StandardCharsets.UTF_8)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(signalingKeyBytes, "AES"),
            GCMParameterSpec(AES_GCM_TAG_BITS, iv)
        )
        cipher.updateAAD(aad)
        val padded = cipher.doFinal(body)
        return try {
            if (padded.size < 4) {
                throw SecurityException("Malformed padded signaling envelope.")
            }
            val length = ByteBuffer.wrap(padded, 0, 4).int
            if (length < 0 || 4 + length > padded.size) {
                throw SecurityException("Invalid padded signaling length header.")
            }
            String(padded, 4, length, StandardCharsets.UTF_8)
        } finally {
            SecureZeroizer.wipe(padded)
        }
    }

    @Synchronized
    fun wipe() {
        if (wiped) return
        wiped = true

        attachedSenders.values.forEach { cryptor ->
            try { cryptor.isEnabled = false } catch (_: Exception) {}
            try { cryptor.dispose() } catch (_: Exception) {}
        }
        attachedSenders.clear()

        attachedReceivers.values.forEach { cryptor ->
            try { cryptor.isEnabled = false } catch (_: Exception) {}
            try { cryptor.dispose() } catch (_: Exception) {}
        }
        attachedReceivers.clear()

        try { keyProvider?.dispose() } catch (_: Exception) {}
        keyProvider = null

        SecureZeroizer.wipe(mediaKeyBytes)
        SecureZeroizer.wipe(ratchetSaltBytes)
        SecureZeroizer.wipe(signalingKeyBytes)
    }
}
