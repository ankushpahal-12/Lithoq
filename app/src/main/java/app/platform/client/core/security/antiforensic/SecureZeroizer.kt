package app.platform.client.core.security.antiforensic

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Arrays

/**
 * Silicon Anti-Forensic RAM Zeroization Utility.
 *
 * Prevents cold-boot attacks, heap inspection, and lingering key material in RAM.
 * Ensures dead-store elimination does not optimize away memory overwriting.
 */
object SecureZeroizer {

    private val secureRandom = SecureRandom()

    /**
     * Alias for wipe() to maintain compatibility with legacy code calling zeroize().
     */
    fun zeroize(data: ByteArray?) = wipe(data)
    fun zeroize(chars: CharArray?) = wipe(chars)
    fun zeroize(buffer: ByteBuffer?) = wipe(buffer)

    /**
     * Securely shreds a byte array by overwriting it first with cryptographic entropy,
     * then zeroing it out completely.
     */
    fun wipe(data: ByteArray?) {
        if (data == null || data.isEmpty()) return

        // Pass 1: Overwrite with random noise
        secureRandom.nextBytes(data)

        // Pass 2: Overwrite with zeros
        Arrays.fill(data, 0.toByte())

        // Pass 3: Memory fence (prevents compiler from treating writes as dead stores)
        preventOptimizationFence(data)
    }

    /**
     * Wipes a character array (e.g. PIN or BIP-39 mnemonic chars).
     */
    fun wipe(chars: CharArray?) {
        if (chars == null || chars.isEmpty()) return
        Arrays.fill(chars, '\u0000')
    }

    /**
     * Wipes a ByteBuffer (both Direct and Heap allocated).
     */
    fun wipe(buffer: ByteBuffer?) {
        if (buffer == null) return
        buffer.clear()
        while (buffer.hasRemaining()) {
            buffer.put(0.toByte())
        }
        buffer.clear()
    }

    @Volatile
    private var dummySink: Byte = 0

    private fun preventOptimizationFence(data: ByteArray) {
        var acc: Byte = 0
        for (b in data) {
            acc = (acc.toInt() xor b.toInt()).toByte()
        }
        dummySink = acc
    }
}