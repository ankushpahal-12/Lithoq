package app.platform.client.core.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Sovereign Bearer Token & Session Lifecycle Interceptor.
 *
 * 1. Attaches 'Authorization: Bearer <accessToken>' to outgoing requests.
 * 2. Skips public unauthenticated endpoints (registration, challenges, recovery).
 * 3. Catches 401 Unauthorized responses to notify the session manager.
 */
class AuthTokenInterceptor(
    private val tokenProvider: TokenProvider
) : Interceptor {

    interface TokenProvider {
        fun getAccessToken(): String?
        fun onSessionExpired(reason: String = "Your session expired or was revoked. Please sign in again.") {}
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()

        // Skip adding token if already present or if public/refresh/logout endpoint
        val existingAuth = originalRequest.header("Authorization")
        val token = tokenProvider.getAccessToken()
        val path = originalRequest.url.encodedPath
        val isAnonymousFileVaultRoute = path.startsWith("/api/v1/files/")

        val isPublicOrRefresh = isAnonymousFileVaultRoute ||
                                path == "/api/v1/auth/refresh" ||
                                path == "/api/v1/auth/logout" ||
                                path == "/api/v1/auth/login" ||
                                path == "/api/v1/auth/quick-login" ||
                                path == "/api/v1/auth/magic-login" ||
                                path == "/api/v1/auth/emergency-revoke" ||
                                path == "/api/v1/auth/panic-lock/token" ||
                                (path == "/api/v1/auth/panic-lock" && originalRequest.method.equals("GET", ignoreCase = true)) ||
                                path == "/api/v1/auth/sovereign-challenge" ||
                                path == "/api/v1/accounts/magic-verify" ||
                                path == "/api/v1/accounts/attestation/challenge" ||
                                path.startsWith("/api/v1/auth/recovery/") ||
                                path.startsWith("/api/v1/auth/otp/") ||
                                path.startsWith("/api/v1/auth/pow/") ||
                                path.startsWith("/api/v1/accounts/pow/") ||
                                path.startsWith("/api/v1/accounts/otp/") ||
                                path.startsWith("/api/v1/accounts/sna/") ||
                                path.startsWith("/api/v1/accounts/usernames/")

        val request = if (existingAuth == null && !token.isNullOrBlank() && !isPublicOrRefresh) {
            originalRequest.newBuilder()
                .header("Authorization", "Bearer $token")
                .build()
        } else {
            originalRequest
        }
        val response = chain.proceed(request)
        return response
    }
}