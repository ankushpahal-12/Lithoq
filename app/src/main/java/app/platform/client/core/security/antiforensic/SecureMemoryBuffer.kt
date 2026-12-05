package app.platform.client.core.security.antiforensic

/**
 * AutoCloseable RAII container for sensitive cryptographic material in RAM.
 *
 * Automatically zeroizes the underlying buffer when exiting a `.use { ... }` block:
 * ```kotlin
 * SecureMemoryBuffer.wrap(masterSeed).use { buffer ->
 *     // perform crypto operation
 * } // masterSeed is automatically zeroized here
 * ```
 */
class SecureMemoryBuffer private constructor(
    private val buffer: ByteArray
) : AutoCloseable {

    private var isWiped = false

    companion object {
        fun wrap(data: ByteArray): SecureMemoryBuffer {
            return SecureMemoryBuffer(data)
        }

        fun create(size: Int): SecureMemoryBuffer {
            return SecureMemoryBuffer(ByteArray(size))
        }
    }

    val data: ByteArray
        get() {
            check(!isWiped) { "SecureMemoryBuffer has already been zeroized and destroyed" }
            return buffer
        }

    val size: Int
        get() = buffer.size

    override fun close() {
        if (!isWiped) {
            SecureZeroizer.wipe(buffer)
            isWiped = true
        }
    }
}