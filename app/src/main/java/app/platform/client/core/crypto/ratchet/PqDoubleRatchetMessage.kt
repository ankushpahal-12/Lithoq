package app.platform.client.core.crypto.ratchet

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Encrypted wire envelope produced and consumed by PqDoubleRatchet.
 *
 * Wire Format:
 * [headerLength (4 bytes) | headerBytes |
 *  ivLength (1 byte) | ivBytes |
 *  ciphertextLength (4 bytes) | ciphertextBytes]
 */
data class PqDoubleRatchetMessage(
    val header: PqDoubleRatchetHeader,
    val iv: ByteArray,
    val ciphertext: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PqDoubleRatchetMessage) return false
        if (header != other.header) return false
        if (!iv.contentEquals(other.iv)) return false
        if (!ciphertext.contentEquals(other.ciphertext)) return false
        return true
    }

    override fun hashCode(): Int {
        var result = header.hashCode()
        result = 31 * result + iv.contentHashCode()
        result = 31 * result + ciphertext.contentHashCode()
        return result
    }

    fun serialize(): ByteArray {
        ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                val headerBytes = header.serialize()
                dos.writeInt(headerBytes.size)
                dos.write(headerBytes)

                dos.writeByte(iv.size)
                dos.write(iv)

                dos.writeInt(ciphertext.size)
                dos.write(ciphertext)

                dos.flush()
                return baos.toByteArray()
            }
        }
    }

    companion object {
        fun deserialize(wireBytes: ByteArray): PqDoubleRatchetMessage {
            ByteArrayInputStream(wireBytes).use { bais ->
                DataInputStream(bais).use { dis ->
                    val headerLen = dis.readInt()
                    val headerBytes = ByteArray(headerLen).also { dis.readFully(it) }
                    val header = PqDoubleRatchetHeader.deserialize(headerBytes)

                    val ivLen = dis.readByte().toInt() and 0xFF
                    val iv = ByteArray(ivLen).also { dis.readFully(it) }

                    val cipherLen = dis.readInt()
                    val ciphertext = ByteArray(cipherLen).also { dis.readFully(it) }

                    return PqDoubleRatchetMessage(header, iv, ciphertext)
                }
            }
        }
    }
}
