package app.platform.client.core.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.ThreadLocalRandom

/**
 * Intelligent Rate-Limiting & Exponential Backoff Interceptor.
 *
 * 1. Catches HTTP 429 Too Many Requests responses.
 * 2. Parses standard 'Retry-After' header (in seconds).
 * 3. Fallback: Exponential backoff with full jitter to avoid herd stampedes.
 * 4. Transparently retries the request up to maxRetries times.
 */
class RateLimitRetryInterceptor(
    private val maxRetries: Int = 3,
    private val defaultBackoffMs: Long = 1000L,
    private val maxBlockingWaitMs: Long = 2_500L
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        var response = chain.proceed(request)
        var attempt = 0

        while (response.code == 429 && attempt < maxRetries) {
            val retryAfterSeconds = parseRetryAfter(response)
            // Long rate-limit cooldowns (>2.5s) are surfaced directly so UI countdowns
            // and FileTransferRateLimiter handle them cleanly without blocking OkHttp workers.
            if (retryAfterSeconds != null && retryAfterSeconds * 1000L > maxBlockingWaitMs) {
                return response
            }
            attempt++

            val backoffMs = if (retryAfterSeconds != null && retryAfterSeconds > 0L) {
                retryAfterSeconds * 1000L
            } else {
                calculateExponentialBackoff(attempt).coerceAtMost(maxBlockingWaitMs)
            }

            response.close()

            try {
                Thread.sleep(backoffMs)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return response
            }

            response = chain.proceed(request)
        }

        return response
    }

    private fun parseRetryAfter(response: Response): Long? {
        val header = response.header("Retry-After")?.trim()?.toLongOrNull()
        if (header != null && header > 0L) {
            return header
        }
        return try {
            val snippet = response.peekBody(1024L).string()
            Regex("\"retryAfterSeconds\"\\s*:\\s*(\\d+)")
                .find(snippet)
                ?.groupValues
                ?.getOrNull(1)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Calculates exponential backoff with randomized jitter:
     * backoff = defaultBackoff * 2^(attempt - 1) + jitter
     */
    private fun calculateExponentialBackoff(attempt: Int): Long {
        val baseMultiplier = 1L shl (attempt - 1).coerceAtMost(6) // cap at 2^6 = 64
        val rawBackoff = defaultBackoffMs * baseMultiplier
        val jitter = ThreadLocalRandom.current().nextLong(100L, 500L)
        return rawBackoff + jitter
    }
}