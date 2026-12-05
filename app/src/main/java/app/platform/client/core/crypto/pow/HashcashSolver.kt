package app.platform.client.core.crypto.pow

import kotlinx.coroutines.*
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * High-Performance Multi-Threaded Hashcash Proof-of-Work (mPoW) Solver.
 *
 * Solves: Find nonce such that SHA-256(challenge + nonce) starts with requiredPrefix (e.g. "0000").
 * Leverages all available CPU cores via Kotlin Coroutines.
 */
object HashcashSolver {

    data class Solution(
        val challengeId: String,
        val nonce: String,
        val hash: String,
        val iterations: Long,
        val timeMs: Long
    )

    /**
     * Solves the Proof-of-Work challenge asynchronously across CPU cores.
     */
    suspend fun solve(
        challengeId: String,
        challenge: String,
        requiredPrefix: String
    ): Solution = withContext(Dispatchers.Default) {
        val startTime = System.currentTimeMillis()
        val numCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val solved = AtomicBoolean(false)
        val resultNonce = AtomicReference<String?>(null)
        val resultHash = AtomicReference<String?>(null)
        val totalIterations = java.util.concurrent.atomic.AtomicLong(0)

        val jobs = (0 until numCores).map { coreIndex ->
            launch {
                val md = MessageDigest.getInstance("SHA-256")
                val challengeBytes = challenge.toByteArray(StandardCharsets.UTF_8)
                var localNonce = coreIndex.toLong()
                val step = numCores.toLong()

                while (!solved.get()) {
                    md.reset()
                    md.update(challengeBytes)
                    val nonceStr = localNonce.toString()
                    md.update(nonceStr.toByteArray(StandardCharsets.UTF_8))
                    val digest = md.digest()

                    // Check leading zeros in hex
                    if (hasLeadingZeros(digest, requiredPrefix.length)) {
                        if (solved.compareAndSet(false, true)) {
                            resultNonce.set(nonceStr)
                            resultHash.set(bytesToHex(digest))
                        }
                        break
                    }

                    localNonce += step
                    if (localNonce % 10000L == 0L) {
                        totalIterations.addAndGet(10000L)
                        yield() // Check cancellation
                    }
                }
            }
        }

        jobs.joinAll()

        val timeMs = System.currentTimeMillis() - startTime
        val nonce = resultNonce.get() ?: throw IllegalStateException("PoW solver terminated without finding solution")
        val hash = resultHash.get() ?: ""

        Solution(
            challengeId = challengeId,
            nonce = nonce,
            hash = hash,
            iterations = totalIterations.get(),
            timeMs = timeMs
        )
    }

    private fun hasLeadingZeros(digest: ByteArray, requiredHexZeros: Int): Boolean {
        var zerosChecked = 0
        for (b in digest) {
            val highNibble = (b.toInt() ushr 4) and 0x0F
            if (highNibble == 0) {
                zerosChecked++
                if (zerosChecked == requiredHexZeros) return true
            } else {
                return false
            }

            val lowNibble = b.toInt() and 0x0F
            if (lowNibble == 0) {
                zerosChecked++
                if (zerosChecked == requiredHexZeros) return true
            } else {
                return false
            }
        }
        return zerosChecked >= requiredHexZeros
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hexChars = "0123456789abcdef"
        val result = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            result[i * 2] = hexChars[v ushr 4]
            result[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(result)
    }
}
