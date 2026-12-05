package app.platform.client.core.crypto.ratchet

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Arrays

enum class FrameType(val code: Byte) {
    CHAFF_DUMMY(0x00),
    CHAT_MESSAGE(0x01),
    DELIVERY_ACK(0x02),
    TYPING_INDICATOR(0x03),
    KEY_EXCHANGE_INIT(0x04),
    GROUP_WELCOME(0x05),
    PROFILE_KEY_SYNC(0x06),
    GROUP_META_UPDATE(0x07),
    POISON_PILL_SELF_DESTRUCT(0xFF.toByte());

    companion object {
        fun fromCode(code: Byte): FrameType {
            return entries.firstOrNull { it.code == code } ?: CHAFF_DUMMY
        }
    }
}

data class NormalizedCryptoFrame(
    val frameType: FrameType,
    val sequenceNumber: Long,
    val timestampMillis: Long,
    val blindedMailboxId: ByteArray,
    val payload: ByteArray
) {
    val isDummy: Boolean get() = frameType == FrameType.CHAFF_DUMMY
    val isPoisonPill: Boolean get() = frameType == FrameType.POISON_PILL_SELF_DESTRUCT

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NormalizedCryptoFrame) return false
        return frameType == other.frameType &&
                sequenceNumber == other.sequenceNumber &&
                timestampMillis == other.timestampMillis &&
                blindedMailboxId.contentEquals(other.blindedMailboxId) &&
                payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = frameType.hashCode()
        result = 31 * result + sequenceNumber.hashCode()
        result = 31 * result + timestampMillis.hashCode()
        result = 31 * result + blindedMailboxId.contentHashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

/**
 * Client-Side Anti-Traffic Analysis Cryptographic Frame Padder.
 * Normalizes all outbound and inbound communication into fixed-size 4,096-byte frames
 * padded with high-entropy CSPRNG chaff to eliminate packet length and timing leakage.
 */
object CryptoFramePadder {

    const val EXACT_FRAME_SIZE = 4096
    const val HEADER_SIZE = 51 // 1 (type) + 2 (len) + 8 (seq) + 8 (time) + 32 (mailbox)
    const val MAX_PAYLOAD_SIZE = EXACT_FRAME_SIZE - HEADER_SIZE // 4045 bytes

    private val CSPRNG = SecureRandom()

    /**
     * Packs arbitrary payload into a fixed 4,096-byte frame padded with CSPRNG chaff.
     */
    fun packFrame(
        type: FrameType,
        sequenceNumber: Long,
        timestampMillis: Long,
        blindedMailboxId: ByteArray?,
        payload: ByteArray?
    ): ByteArray {
        val payloadLen = payload?.size ?: 0
        require(payloadLen <= MAX_PAYLOAD_SIZE) {
            "Payload exceeds maximum frame capacity ($payloadLen > $MAX_PAYLOAD_SIZE bytes)."
        }

        val mailbox = if (blindedMailboxId != null && blindedMailboxId.size == 32) {
            blindedMailboxId
        } else {
            ByteArray(32)
        }

        val frame = ByteArray(EXACT_FRAME_SIZE)
        val buffer = ByteBuffer.wrap(frame)

        // Header: 51 bytes
        buffer.put(type.code)
        buffer.putShort(payloadLen.toShort())
        buffer.putLong(sequenceNumber)
        buffer.putLong(timestampMillis)
        buffer.put(mailbox)

        // Actual payload
        if (payload != null && payloadLen > 0) {
            buffer.put(payload)
        }

        // Chaff padding: fill remainder of the 4,096 bytes with CSPRNG noise
        val chaffLen = EXACT_FRAME_SIZE - buffer.position()
        if (chaffLen > 0) {
            val chaff = ByteArray(chaffLen)
            CSPRNG.nextBytes(chaff)
            buffer.put(chaff)
        }

        return frame
    }

    /**
     * Unpacks a 4,096-byte frame, validates structure, and strips chaff to extract payload.
     */
    fun unpackFrame(rawFrame: ByteArray): NormalizedCryptoFrame {
        require(rawFrame.size == EXACT_FRAME_SIZE) {
            "Anti-Traffic Analysis Violation: Frame must be exactly $EXACT_FRAME_SIZE bytes."
        }

        val buffer = ByteBuffer.wrap(rawFrame)

        val typeCode = buffer.get()
        val type = FrameType.fromCode(typeCode)

        val payloadLen = buffer.short.toInt() and 0xFFFF
        require(payloadLen <= MAX_PAYLOAD_SIZE) {
            "Corrupted frame: payload length exceeds frame boundary ($payloadLen)"
        }

        val sequenceNumber = buffer.long
        val timestampMillis = buffer.long

        val mailboxId = ByteArray(32)
        buffer.get(mailboxId)

        val payload = ByteArray(payloadLen)
        if (payloadLen > 0) {
            buffer.get(payload)
        }

        return NormalizedCryptoFrame(type, sequenceNumber, timestampMillis, mailboxId, payload)
    }

    /**
     * Generates a chaff dummy frame filled completely with random noise to defeat traffic analysis.
     */
    fun generateChaffDummyFrame(blindedMailboxId: ByteArray?, sequenceNumber: Long): ByteArray {
        return packFrame(FrameType.CHAFF_DUMMY, sequenceNumber, System.currentTimeMillis(), blindedMailboxId, ByteArray(0))
    }
}
