package app.platform.client.core.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.security.SecureRandom

/**
 * Metadata & Traffic Analysis Countermeasure Interceptor.
 *
 * Even across TLS 1.3, an eavesdropper can fingerprint API actions (e.g. sending a brief message
 * vs. uploading a pre-key bundle) by inspecting raw packet byte lengths.
 *
 * This interceptor calculates the difference to the nearest 512-byte quantum boundary
 * and attaches random decoy padding entropy in the 'X-Payload-Padding' header.
 */
class TrafficAnalysisPaddingInterceptor(
    private val blockSize: Int = 512
) : Interceptor {

    private val secureRandom = SecureRandom()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath
        if (path.startsWith("/api/v1/files/") && path.contains("/chunks/")) {
            // Encrypted 524,304-byte N-chunk payloads are already uniform; skip extra HTTP padding headers
            return chain.proceed(request)
        }
        val contentLength = request.body?.contentLength() ?: 0L

        // If body has known length, pad to the nearest blockSize multiple
        val paddingNeeded = if (contentLength > 0) {
            val remainder = (contentLength % blockSize).toInt()
            if (remainder == 0) 0 else blockSize - remainder
        } else {
            // Random decoy noise for empty GET/DELETE calls (0 to 64 bytes)
            secureRandom.nextInt(64) + 16
        }

        // Generate high-entropy hex string for the padding header
        val paddingBytes = ByteArray(paddingNeeded)
        secureRandom.nextBytes(paddingBytes)
        val paddingHex = paddingBytes.joinToString("") { "%02x".format(it) }

        val paddedRequest = request.newBuilder()
            .header("X-Payload-Padding-Length", paddingNeeded.toString())
            .header("X-Payload-Padding", paddingHex)
            .build()
        val response = chain.proceed(paddedRequest)

        return response.newBuilder()
            .header("X-Traffic-Protection", "Block-Padded-512")
            .build()
    }
}