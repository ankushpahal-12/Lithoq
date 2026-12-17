package app.platform.client.core.network.interceptor

import app.platform.client.core.network.api.IdentityApiService
import app.platform.client.core.network.api.RefreshTokenRequest
import app.platform.client.core.network.dpop.DPoPProofSigner
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.time.Instant
import java.util.Base64

data class RefreshIntegritySubmission(
    val attestationNonce: String? = null,
    val attestationCertificateChain: List<String>? = null,
    val playIntegrityToken: String? = null,
    val rebootDetected: Boolean = false
)

fun interface RefreshIntegrityProvider {
    fun collectIntegrityProof(
        sessionManager: SessionManager,
        serverChallengeNonce: String?
    ): RefreshIntegritySubmission?
}

sealed class TokenRefreshOutcome {
    data class ValidToken(val accessToken: String) : TokenRefreshOutcome()
    data class TransientFailure(val httpStatus: Int? = null, val detail: String? = null) : TokenRefreshOutcome()
    data class HardRevoked(val reason: String, val isSimViolation: Boolean = false) : TokenRefreshOutcome()
    data object NotLoggedIn : TokenRefreshOutcome()
}

/**
 * Process-wide single-flight refresh coordinator shared across REST, WebSocket, and SSE.
 * Refreshes proactively when remaining TTL is below [PROACTIVE_REFRESH_LEEWAY_SECONDS] (90s)
 * and preserves the 90-day refresh token across IOException, 408, 429, and 5xx faults.
 */
object SessionRefreshCoordinator {
    const val PROACTIVE_REFRESH_LEEWAY_SECONDS = 90L
    private const val DEFAULT_EXPIRED_REASON =
        "Your session has expired or was revoked. Please sign in again."

    internal val globalRefreshLock = Any()

    fun parseJwtExpirationEpochMs(accessToken: String?): Long? {
        val trimmed = accessToken?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith("test_")) return null
        val parts = trimmed.split('.')
        if (parts.size < 2 || parts[1].isBlank()) return null
        return try {
            val payloadBytes = Base64.getUrlDecoder().decode(parts[1])
            val payloadJson = String(payloadBytes, Charsets.UTF_8)
            val expSeconds = Json.parseToJsonElement(payloadJson)
                .jsonObject["exp"]
                ?.jsonPrimitive
                ?.longOrNull
                ?: return null
            expSeconds * 1000L
        } catch (_: Exception) {
            null
        }
    }

    fun isAccessTokenExpiringSoon(
        accessToken: String?,
        fallbackExpiresAtIso: String? = null,
        leewaySeconds: Long = PROACTIVE_REFRESH_LEEWAY_SECONDS,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Boolean {
        val trimmed = accessToken?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        if (trimmed.startsWith("test_")) return false
        val jwtExpMs = parseJwtExpirationEpochMs(trimmed)
        val effectiveExpMs = jwtExpMs ?: parseIsoInstantEpochMs(fallbackExpiresAtIso) ?: return false
        return effectiveExpMs <= nowEpochMs + (leewaySeconds * 1000L)
    }

    fun ensureFreshAccessTokenBlocking(
        sessionManager: SessionManager,
        tokenApiProvider: () -> IdentityApiService,
        forceRefresh: Boolean = false,
        expectedOldToken: String? = null,
        leewaySeconds: Long = PROACTIVE_REFRESH_LEEWAY_SECONDS,
        refreshLock: Any = globalRefreshLock,
        integrityProvider: RefreshIntegrityProvider? = null,
        onSessionRevoked: (reason: String, isSimViolation: Boolean) -> Unit = { reason, isSimViolation ->
            sessionManager.clearSessionDueToExpiration(reason = reason, isSimViolation = isSimViolation)
        }
    ): TokenRefreshOutcome {
        if (sessionManager.isDemoSession()) {
            val demoToken = sessionManager.getAccessToken()
            return if (!demoToken.isNullOrBlank()) {
                TokenRefreshOutcome.ValidToken(demoToken)
            } else {
                TokenRefreshOutcome.NotLoggedIn
            }
        }

        synchronized(refreshLock) {
            val currentToken = sessionManager.getAccessToken()
            val currentAccountId = sessionManager.getAccountId()
            val existingRefresh = sessionManager.getRefreshToken()

            // Abort quietly if an explicit logout / wipe already cleared all credentials
            if (currentToken.isNullOrBlank() && currentAccountId.isNullOrBlank() && existingRefresh.isNullOrBlank()) {
                return TokenRefreshOutcome.NotLoggedIn
            }

            // Single-flight short-circuit: another thread already rotated the token while we waited
            if (!expectedOldToken.isNullOrBlank() &&
                !currentToken.isNullOrBlank() &&
                currentToken != expectedOldToken
            ) {
                return TokenRefreshOutcome.ValidToken(currentToken)
            }

            // Proactive check: reuse current token if still outside expiry leeway (< 90s remaining)
            if (!forceRefresh &&
                !currentToken.isNullOrBlank() &&
                !isAccessTokenExpiringSoon(currentToken, sessionManager.getExpiresAt(), leewaySeconds)
            ) {
                return TokenRefreshOutcome.ValidToken(currentToken)
            }

            val refreshToken = sessionManager.getRefreshToken()
            if (refreshToken.isNullOrBlank()) {
                if (sessionManager.isLoggedIn()) {
                    val reason = "Your session credentials are incomplete. Please sign in again."
                    onSessionRevoked(reason, false)
                    return TokenRefreshOutcome.HardRevoked(reason, isSimViolation = false)
                }
                return TokenRefreshOutcome.NotLoggedIn
            }

            return try {
                val api = tokenApiProvider()
                val proactiveSubmission = integrityProvider?.collectIntegrityProof(sessionManager, null)
                val initialRequest = buildRefreshRequest(refreshToken, proactiveSubmission)
                val refreshResponse = runBlocking {
                    api.refreshSession(request = initialRequest)
                }
                if (refreshResponse.isSuccessful && refreshResponse.body() != null) {
                    val newSession = refreshResponse.body()!!
                    if (newSession.accessToken.isBlank()) {
                        return TokenRefreshOutcome.TransientFailure(
                            httpStatus = refreshResponse.code(),
                            detail = "Empty access token returned by refresh endpoint"
                        )
                    }
                    sessionManager.saveSession(newSession)
                    if (proactiveSubmission != null) {
                        sessionManager.markSessionIntegrityAttested()
                    }
                    return TokenRefreshOutcome.ValidToken(newSession.accessToken)
                }

                if (refreshResponse.code() == 403) {
                    val rawError = try {
                        refreshResponse.errorBody()?.string()
                    } catch (_: Exception) {
                        null
                    }
                    if (isReattestationChallenge(rawError)) {
                        val serverNonce = extractJsonField(rawError, "attestationNonce")
                        val challengeSubmission = integrityProvider?.collectIntegrityProof(sessionManager, serverNonce)
                        if (challengeSubmission != null) {
                            val retryRequest = buildRefreshRequest(
                                refreshToken = refreshToken,
                                submission = challengeSubmission.copy(
                                    attestationNonce = challengeSubmission.attestationNonce ?: serverNonce
                                )
                            )
                            val retryResponse = runBlocking {
                                api.refreshSession(request = retryRequest)
                            }
                            if (retryResponse.isSuccessful && retryResponse.body() != null) {
                                val newSession = retryResponse.body()!!
                                if (newSession.accessToken.isNotBlank()) {
                                    sessionManager.saveSession(newSession)
                                    sessionManager.markSessionIntegrityAttested()
                                    return TokenRefreshOutcome.ValidToken(newSession.accessToken)
                                }
                            } else if (retryResponse.code() == 401 || retryResponse.code() == 403) {
                                val retryError = try {
                                    retryResponse.errorBody()?.string()
                                } catch (_: Exception) {
                                    null
                                }
                                val (reason, isSimViolation) = classifyHardRevocation(retryError)
                                onSessionRevoked(reason, isSimViolation)
                                return TokenRefreshOutcome.HardRevoked(reason, isSimViolation)
                            } else {
                                return TokenRefreshOutcome.TransientFailure(
                                    httpStatus = retryResponse.code(),
                                    detail = "Transient HTTP ${retryResponse.code()} after re-attestation retry"
                                )
                            }
                        }
                        return TokenRefreshOutcome.TransientFailure(
                            httpStatus = 403,
                            detail = "Session re-attestation required before refresh"
                        )
                    }

                    val (reason, isSimViolation) = classifyHardRevocation(rawError)
                    onSessionRevoked(reason, isSimViolation)
                    return TokenRefreshOutcome.HardRevoked(reason, isSimViolation)
                }

                if (refreshResponse.code() == 401) {
                    val rawError = try {
                        refreshResponse.errorBody()?.string()
                    } catch (_: Exception) {
                        null
                    }
                    val (reason, isSimViolation) = classifyHardRevocation(rawError)
                    onSessionRevoked(reason, isSimViolation)
                    return TokenRefreshOutcome.HardRevoked(reason, isSimViolation)
                }

                // Transient failure (408 / 429 / 5xx): keep 90-day refresh token intact
                TokenRefreshOutcome.TransientFailure(
                    httpStatus = refreshResponse.code(),
                    detail = "Transient HTTP ${refreshResponse.code()} from /auth/refresh"
                )
            } catch (e: Exception) {
                // Offline / timeout / IO error: preserve 90-day refresh token intact
                TokenRefreshOutcome.TransientFailure(
                    httpStatus = null,
                    detail = e.message ?: e.javaClass.simpleName
                )
            }
        }
    }

    private fun buildRefreshRequest(
        refreshToken: String,
        submission: RefreshIntegritySubmission?
    ): RefreshTokenRequest {
        return RefreshTokenRequest(
            refreshToken = refreshToken,
            attestationNonce = submission?.attestationNonce,
            attestationCertificateChain = submission?.attestationCertificateChain,
            playIntegrityToken = submission?.playIntegrityToken,
            rebootDetected = if (submission != null) submission.rebootDetected else null
        )
    }

    private fun isReattestationChallenge(rawError: String?): Boolean {
        if (rawError.isNullOrBlank()) return false
        return rawError.contains("SESSION_REATTESTATION_REQUIRED", ignoreCase = true)
    }

    private fun extractJsonField(rawJson: String?, fieldName: String): String? {
        if (rawJson.isNullOrBlank() || !rawJson.trimStart().startsWith("{")) return null
        return try {
            Json.parseToJsonElement(rawJson)
                .jsonObject[fieldName]
                ?.jsonPrimitive
                ?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseIsoInstantEpochMs(iso: String?): Long? {
        val trimmed = iso?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return try {
            Instant.parse(trimmed).toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }

    private fun classifyHardRevocation(rawError: String?): Pair<String, Boolean> {
        val isSimSwap = rawError?.contains("SIM_SWAP_DETECTED", ignoreCase = true) == true
        val isSimEjected = rawError?.contains("SIM_EJECTED", ignoreCase = true) == true
        val isSimViolation = isSimSwap || isSimEjected

        val extractedMessage = try {
            rawError?.takeIf { it.trimStart().startsWith("{") }?.let { jsonText ->
                Json.parseToJsonElement(jsonText)
                    .jsonObject["message"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && it.length <= 220 }
            }
        } catch (_: Exception) {
            null
        }

        val resolvedReason = when {
            extractedMessage != null -> extractedMessage
            isSimSwap -> "Signed out because a different SIM card was detected for this account."
            isSimEjected -> "Signed out because your registered SIM card was ejected from this device."
            else -> DEFAULT_EXPIRED_REASON
        }
        return resolvedReason to isSimViolation
    }
}

/**
 * Thread-Safe Single-Flight Mutex-Guarded Token Authenticator.
 * Delegates token refresh coordination to [SessionRefreshCoordinator].
 */
class SovereignTokenAuthenticator(
    private val sessionManager: SessionManager,
    private val tokenApiProvider: () -> IdentityApiService,
    private val proofSigner: (method: String, uri: String, accessToken: String?) -> String =
        { method, uri, accessToken -> DPoPProofSigner.generateDPoPProof(method, uri, accessToken) },
    private val refreshLock: Any = SessionRefreshCoordinator.globalRefreshLock,
    private val integrityProvider: RefreshIntegrityProvider? = null,
    private val onSessionRevoked: (reason: String, isSimViolation: Boolean) -> Unit = { reason, isSimViolation ->
        sessionManager.clearSessionDueToExpiration(reason = reason, isSimViolation = isSimViolation)
    }
) : Authenticator {

    companion object {
        private const val DEFAULT_EXPIRY_LEEWAY_SECONDS =
            SessionRefreshCoordinator.PROACTIVE_REFRESH_LEEWAY_SECONDS

        fun parseJwtExpirationEpochMs(accessToken: String?): Long? =
            SessionRefreshCoordinator.parseJwtExpirationEpochMs(accessToken)

        fun isAccessTokenExpiringSoon(
            accessToken: String?,
            fallbackExpiresAtIso: String? = null,
            leewaySeconds: Long = DEFAULT_EXPIRY_LEEWAY_SECONDS,
            nowEpochMs: Long = System.currentTimeMillis()
        ): Boolean = SessionRefreshCoordinator.isAccessTokenExpiringSoon(
            accessToken = accessToken,
            fallbackExpiresAtIso = fallbackExpiresAtIso,
            leewaySeconds = leewaySeconds,
            nowEpochMs = nowEpochMs
        )

        fun ensureFreshAccessTokenBlocking(
            sessionManager: SessionManager,
            tokenApiProvider: () -> IdentityApiService,
            forceRefresh: Boolean = false,
            expectedOldToken: String? = null,
            leewaySeconds: Long = DEFAULT_EXPIRY_LEEWAY_SECONDS,
            refreshLock: Any = SessionRefreshCoordinator.globalRefreshLock,
            integrityProvider: RefreshIntegrityProvider? = null,
            onSessionRevoked: (reason: String, isSimViolation: Boolean) -> Unit = { reason, isSimViolation ->
                sessionManager.clearSessionDueToExpiration(reason = reason, isSimViolation = isSimViolation)
            }
        ): TokenRefreshOutcome = SessionRefreshCoordinator.ensureFreshAccessTokenBlocking(
            sessionManager = sessionManager,
            tokenApiProvider = tokenApiProvider,
            forceRefresh = forceRefresh,
            expectedOldToken = expectedOldToken,
            leewaySeconds = leewaySeconds,
            refreshLock = refreshLock,
            integrityProvider = integrityProvider,
            onSessionRevoked = onSessionRevoked
        )

        private fun extractBearerToken(authorizationHeader: String?): String? {
            val trimmed = authorizationHeader?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            return when {
                trimmed.startsWith("Bearer ", ignoreCase = true) -> trimmed.substring(7).trim()
                trimmed.startsWith("DPoP ", ignoreCase = true) -> trimmed.substring(5).trim()
                else -> trimmed
            }.takeIf { it.isNotEmpty() }
        }
    }

    override fun authenticate(route: Route?, response: Response): Request? {
        val path = response.request.url.encodedPath
        // Never intercept public login/recovery/emergency 401s with refresh-token replay
        val hasBearerAuth = response.request.header("Authorization") != null
        val isUnauthenticatedAuthCall = path == "/api/v1/auth/login" ||
            path == "/api/v1/auth/refresh" ||
            path == "/api/v1/auth/sovereign-challenge" ||
            path == "/api/v1/accounts/attestation/challenge" ||
            path == "/api/v1/auth/emergency-revoke" ||
            path == "/api/v1/auth/panic-lock/token" ||
            path == "/api/v1/auth/lockout-account" ||
            (path == "/api/v1/auth/remote-wipe" && !hasBearerAuth) ||
            path.startsWith("/api/v1/auth/recovery/") ||
            path.startsWith("/api/v1/auth/otp/")
        if (isUnauthenticatedAuthCall) {
            return null
        }

        if (sessionManager.isDemoSession()) {
            return null
        }

        // Prevent infinite retry loops without destroying persistent refresh credentials
        if (responseCount(response) >= 2) {
            return null
        }

        val requestToken = extractBearerToken(response.request.header("Authorization"))
        val outcome = SessionRefreshCoordinator.ensureFreshAccessTokenBlocking(
            sessionManager = sessionManager,
            tokenApiProvider = tokenApiProvider,
            forceRefresh = true,
            expectedOldToken = requestToken,
            refreshLock = refreshLock,
            integrityProvider = integrityProvider,
            onSessionRevoked = onSessionRevoked
        )
        return when (outcome) {
            is TokenRefreshOutcome.ValidToken -> rebuildAuthorizedRequest(response.request, outcome.accessToken)
            is TokenRefreshOutcome.TransientFailure,
            is TokenRefreshOutcome.HardRevoked,
            TokenRefreshOutcome.NotLoggedIn -> null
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