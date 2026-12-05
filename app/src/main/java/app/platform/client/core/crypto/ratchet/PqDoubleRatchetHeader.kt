package app.platform.client.core.crypto.ratchet

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * Header metadata accompanying every Post-Quantum Double Ratchet encrypted packet.
 *
 * Wire Format (Version 0x01):
 * [0x01 (1 byte) | sequenceNumber (4 bytes) | previousChainLength (4 bytes) |
 *  dhRatchetKeyLen (2 bytes) | dhRatchetKey |
 *  kemEncapsulationLen (2 bytes) | kemEncapsulation |
 *  kemRatchetKeyLen (2 bytes) | kemRatchetKey]
 */
data class PqDoubleRatchetHeader(
    val dhRatchetPublicKey: ByteArray?,
    val kemEncapsulation: ByteArray?,
    val kemRatchetPublicKey: ByteArray?,
    val sequenceNumber: Int,
    val previousChainLength: Int
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PqDoubleRatchetHeader) return false
        if (sequenceNumber != other.sequenceNumber) return false
        if (previousChainLength != other.previousChainLength) return false
        if (!dhRatchetPublicKey.contentEquals(other.dhRatchetPublicKey)) return false
        if (!kemEncapsulation.contentEquals(other.kemEncapsulation)) return false
        if (!kemRatchetPublicKey.contentEquals(other.kemRatchetPublicKey)) return false
        return true
    }

    override fun hashCode(): Int {
        var result = sequenceNumber
        result = 31 * result + previousChainLength
        result = 31 * result + (dhRatchetPublicKey?.contentHashCode() ?: 0)
        result = 31 * result + (kemEncapsulation?.contentHashCode() ?: 0)
        result = 31 * result + (kemRatchetPublicKey?.contentHashCode() ?: 0)
        return result
    }

    fun serialize(): ByteArray {
        ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.writeByte(0x01) // Version
                dos.writeInt(sequenceNumber)
                dos.writeInt(previousChainLength)

                // DH Ratchet Public Key (X25519)
                if (dhRatchetPublicKey != null && dhRatchetPublicKey.isNotEmpty()) {
                    dos.writeShort(dhRatchetPublicKey.size)
                    dos.write(dhRatchetPublicKey)
                } else {
                    dos.writeShort(0)
                }

                // KEM Encapsulation (Kyber-1024 ciphertext)
                if (kemEncapsulation != null && kemEncapsulation.isNotEmpty()) {
                    dos.writeShort(kemEncapsulation.size)
                    dos.write(kemEncapsulation)
                } else {
                    dos.writeShort(0)
                }

                // KEM Ratchet Public Key (Kyber-1024 public key)
                if (kemRatchetPublicKey != null && kemRatchetPublicKey.isNotEmpty()) {
                    dos.writeShort(kemRatchetPublicKey.size)
                    dos.write(kemRatchetPublicKey)
                } else {
                    dos.writeShort(0)
                }

                dos.flush()
                return baos.toByteArray()
            }
        }
    }

    companion object {
        fun deserialize(bytes: ByteArray): PqDoubleRatchetHeader {
            ByteArrayInputStream(bytes).use { bais ->
                DataInputStream(bais).use { dis ->
                    val version = dis.readByte()
                    if (version != 0x01.toByte()) {
                        throw IllegalArgumentException("Unsupported PQ-Ratchet header version: $version")
                    }
                    val seq = dis.readInt()
                    val prevChain = dis.readInt()

                    val dhLen = dis.readShort().toInt() and 0xFFFF
                    val dhPub = if (dhLen > 0) {
                        ByteArray(dhLen).also { dis.readFully(it) }
                    } else null

                    val kemEncLen = dis.readShort().toInt() and 0xFFFF
                    val kemEnc = if (kemEncLen > 0) {
                        ByteArray(kemEncLen).also { dis.readFully(it) }
                    } else null

                    val kemPubLen = dis.readShort().toInt() and 0xFFFF
                    val kemPub = if (kemPubLen > 0) {
                        ByteArray(kemPubLen).also { dis.readFully(it) }
                    } else null

                    return PqDoubleRatchetHeader(dhPub, kemEnc, kemPub, seq, prevChain)
                }
            }
        }
    }
}
