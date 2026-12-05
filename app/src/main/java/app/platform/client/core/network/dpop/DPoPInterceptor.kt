package app.platform.client.core.network.dpop

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * RFC 9449 DPoP OkHttp Application Interceptor (Fail-Closed).
 *
 * For every outgoing network request (except anonymous file-vault /api/v1/files/ routes):
 * 1. Normalizes the target HTTP method and destination URI (excluding query & fragment).
 * 2. Extracts any Bearer access token so the DPoP proof embeds RFC 9449 "ath".
 * 3. Always mints a fresh single-use DPoP proof (so retries/redirects never replay a jti).
 * 4. Fails closed with [IOException] if hardware proof generation fails.
 */
class DPoPInterceptor(
    private val proofSigner: (method: String, uri: String, accessToken: String?) -> String =
        { method, uri, accessToken -> DPoPProofSigner.generateDPoPProof(method, uri, accessToken) }
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val path = originalRequest.url.encodedPath

        // Skip hardware DPoP key signing on ALL file-vault (:8083) routes so key thumbprints never link uploads/downloads
        if (path.startsWith("/api/v1/files/")) {
            return chain.proceed(originalRequest)
        }

        // Normalize URL without query parameters or fragments as required by RFC 9449 Section 4.2
        val normalizedUri = originalRequest.url.newBuilder()
            .query(null)
            .fragment(null)
            .build()
            .toString()

        val method = originalRequest.method
        val authHeader = originalRequest.header("Authorization")
        val accessToken = if (authHeader != null && authHeader.startsWith("Bearer ", ignoreCase = true)) {
            authHeader.substring(7).trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }

        val dpopProof = try {
            proofSigner(method, normalizedUri, accessToken)
        } catch (ioe: IOException) {
            throw ioe
        } catch (e: Exception) {
            throw IOException("Fail-closed: hardware DPoP proof generation failed for $method $path", e)
        }

        val authenticatedRequest = originalRequest.newBuilder()
            .header("DPoP", dpopProof)
            .build()
        return chain.proceed(authenticatedRequest)
    }
}