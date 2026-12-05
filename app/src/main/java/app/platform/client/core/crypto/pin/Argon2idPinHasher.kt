package app.platform.client.core.crypto.pin

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.nio.charset.StandardCharsets
import java.util.Base64

object Argon2idPinHasher {

    private const val MEMORY_KB = 65536
    private const val ITERATIONS = 3
    private const val PARALLELISM = 4
    private const val HASH_LENGTH = 32

    /**
     * Hashes a sovereign PIN with a 16-byte salt derived from the sovereign seed.
     */
    fun hashPin(pin: String, salt: ByteArray): ByteArray {
        require(salt.size >= 16) { "Salt must be at least 16 bytes" }

        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(ITERATIONS)
            .withMemoryAsKB(MEMORY_KB)
            .withParallelism(PARALLELISM)
            .withSalt(salt)
            .build()

        val generator = Argon2BytesGenerator()
        generator.init(params)

        val result = ByteArray(HASH_LENGTH)
        generator.generateBytes(pin.toByteArray(StandardCharsets.UTF_8), result, 0, HASH_LENGTH)
        return result
    }

    fun hashPinBase64(pin: String, salt: ByteArray): String {
        return Base64.getEncoder().encodeToString(hashPin(pin, salt))
    }
}
