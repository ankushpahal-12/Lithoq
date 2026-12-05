package app.platform.client.core.network.interceptor

import app.platform.client.core.diagnostics.GlobalFaultHandler
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Attaches an ephemeral per-request X-Correlation-Id header so any client fault can be correlated
 * directly with Spring Boot MDC logs and GlobalExceptionHandler error payloads without leaking
 * persistent device or user identifiers.
 */
class CorrelationInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val path = originalRequest.url.encodedPath

        // Preserve strict unlinkability on anonymous file relay routes (:8083).
        if (path.startsWith("/api/v1/files/")) {
            return chain.proceed(originalRequest)
        }

        val existing = originalRequest.header("X-Correlation-Id")?.takeIf { it.isNotBlank() }
        val correlationId = existing ?: GlobalFaultHandler.generateCorrelationId()

        val requestWithCorrelation = originalRequest.newBuilder()
            .header("X-Correlation-Id", correlationId)
            .build()

        return chain.proceed(requestWithCorrelation)
    }
}
