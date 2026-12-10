package app.platform.client.core.network.interceptor

import app.platform.client.core.network.api.IdentityApiService
import app.platform.client.core.network.api.RefreshTokenRequest
import app.platform.client.core.network.dpop.DPoPProofSigner
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

/**
 * Thread-Safe Mutex-Guarded Token Authenticator.
 *
 * Intercepts HTTP 401 responses:
 * 1. Guarantees only one thread refreshes the session at a time.
 * 2. Uses stored refresh token to invoke IdentityApiService.refreshSession().
 * 3. Updates SessionManager with the fresh token pair.
 * 4. Re-signs a fresh RFC 9449 DPoP proof bound to the refreshed access token (ath)
 *    before OkHttp replays the failed request past application interceptors.
 */
class SovereignTokenAuthenticator(
    private val sessionManager: SessionManager,
    private val tokenApiProvider: () -> IdentityApiService,
    private val proofSigner: (method: String, uri: String, accessToken: String?) -> String =
        { method, uri, accessToken -> DPoPProofSigner.generateDPoPProof(method, uri, accessToken) }
) : Authenticator {

    private val lock = Any()

    override fun authenticate(route: Route?, response: Response): Request? {
        val path = response.request.url.encodedPath
        // Never intercept public login/recovery 401s with refresh-token replay
        val isUnauthenticatedAuthCall = path == "/api/v1/auth/login" ||
            path == "/api/v1/auth/refresh" ||
            path == "/api/v1/auth/sovereign-challenge" ||
            path.startsWith("/api/v1/auth/recovery/") ||
            path.startsWith("/api/v1/auth/otp/")
        if (isUnauthenticatedAuthCall) {
            return null
        }

        // Prevent infinite loops: fail if already retried twice
        if (responseCount(response) >= 2) {
            sessionManager.clearSession()
            return null
        }

        synchronized(lock) {
            val currentToken = sessionManager.getAccessToken()
            val requestToken = response.request.header("Authorization")?.removePrefix("Bearer ")

            // If another thread already refreshed the token while this one was waiting,
            // retry immediately using the new token and a fresh DPoP proof without hitting /refresh again.
            if (!currentToken.isNullOrBlank() && currentToken != requestToken) {
                return rebuildAuthorizedRequest(response.request, currentToken)
            }

            val refreshToken = sessionManager.getRefreshToken()
            if (refreshToken.isNullOrBlank()) {
                sessionManager.clearSession()
                return null
            }

            return try {
                val api = tokenApiProvider()
                // Synchronously call refreshSession on OkHttp's background thread
                val refreshResponse = runBlocking {
                    api.refreshSession(request = RefreshTokenRequest(refreshToken = refreshToken))
                }

                if (refreshResponse.isSuccessful && refreshResponse.body() != null) {
                    val newSession = refreshResponse.body()!!
                    sessionManager.saveSession(newSession)

                    rebuildAuthorizedRequest(response.request, newSession.accessToken)
                } else if (refreshResponse.code() == 403 &&
                    (try { refreshResponse.errorBody()?.string() } catch (_: Exception) { null })
                        ?.let { it.contains("SIM_SWAP_DETECTED") || it.contains("SIM_EJECTED") } == true
                ) {
                    // Clear auth tokens (while preserving local SQLCipher DB) when SIM is ejected or swapped
                    sessionManager.clearSession()
                    null
                } else {
                    // Refresh token is revoked or expired
                    sessionManager.clearSession()
                    null
                }
            } catch (e: Exception) {
                sessionManager.clearSession()
                null
            }
        }
    }

    private fun rebuildAuthorizedRequest(failedRequest: Request, accessToken: String): Request? {
        val builder = failedRequest.newBuilder()
            .header("Authorization", "Bearer $accessToken")
        if (!failedRequest.url.encodedPath.startsWith("/api/v1/files/")) {
            val normalizedUri = failedRequest.url.newBuilder()
                .query(null)
                .fragment(null)
                .build()
                .toString()
            val freshDpop = try {
                proofSigner(failedRequest.method, normalizedUri, accessToken)
            } catch (_: Exception) {
                return null
            }
            builder.header("DPoP", freshDpop)
        }
        return builder.build()
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}