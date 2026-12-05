package app.platform.client.core.crypto.ratchet

import java.nio.ByteBuffer
import java.util.Arrays
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Blind Ephemeral Rendezvous Mailbox Manager.
 * Computes single-use 32-byte dead-drop hashes to decouple transport routing
 * from user identities, preventing network observers and servers from linking parties.
 */
object BlindMailboxManager {

    private const val HMAC_ALGO = "HmacSHA256"

    /**
     * Current epoch hour since Unix epoch (timestamp / 3,600,000 ms).
     */
    fun currentEpochHour(): Long {
        return System.currentTimeMillis() / 3_600_000L
    }

    /**
     * Computes a 32-byte Blinded Mailbox Hash:
     * MailboxId = HMAC-SHA256(sharedKey, epochHour || counter)
     */
    fun computeMailboxId(sharedKey: ByteArray, epochHour: Long = currentEpochHour(), counter: Long = 0L): ByteArray {
        require(sharedKey.isNotEmpty()) { "Shared key cannot be empty" }

        val hmac = Mac.getInstance(HMAC_ALGO)
        hmac.init(SecretKeySpec(sharedKey, HMAC_ALGO))

        val buffer = ByteBuffer.allocate(16)
        buffer.putLong(epochHour)
        buffer.putLong(counter)
        val mailboxHash = hmac.doFinal(buffer.array())
        Arrays.fill(buffer.array(), 0.toByte())
        return mailboxHash
    }

    fun toHex(bytes: ByteArray): String {
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * Deterministically derives the 32-byte Blind Mailbox Hash for a TreeKEM group (epoch, messageCounter):
     * MailboxId = HMAC-SHA256(groupRendezvousSeed, "GROUP-DEAD-DROP" || epoch || messageCounter)
     * Matches backend GroupBlindRendezvousService.java.
     */
    fun deriveGroupMailboxIdHex(groupRendezvousSeed: ByteArray, epoch: Long, messageCounter: Long): String {
        require(groupRendezvousSeed.isNotEmpty()) { "Group rendezvous seed cannot be empty" }
        val hmac = Mac.getInstance(HMAC_ALGO)
        hmac.init(SecretKeySpec(groupRendezvousSeed, HMAC_ALGO))

        val label = "GROUP-DEAD-DROP".toByteArray(java.nio.charset.StandardCharsets.UTF_8)
        val buf = ByteBuffer.allocate(label.size + 16)
        buf.put(label)
        buf.putLong(epoch)
        buf.putLong(messageCounter)

        val mailboxBytes = hmac.doFinal(buf.array())
        return toHex(mailboxBytes)
    }

    fun fromHex(hex: String): ByteArray {
        require(hex.length == 64) { "Blinded mailbox hex must be exactly 64 characters (32 bytes)." }
        val result = ByteArray(32)
        for (i in 0 until 32) {
            val high = Character.digit(hex[i * 2], 16)
            val low = Character.digit(hex[i * 2 + 1], 16)
            require(high != -1 && low != -1) { "Invalid hex digit in mailbox: $hex" }
            result[i] = ((high shl 4) or low).toByte()
        }
        return result
    }
}
