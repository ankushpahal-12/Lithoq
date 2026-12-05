package app.platform.client.core.crypto.attestation

import android.content.Context
import app.platform.client.R
import app.platform.client.core.network.NetworkEnvironmentConfig
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.IntegrityTokenRequest
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import kotlin.coroutines.resume

data class PlayIntegrityAttestationResult(
    val token: String?,
    val nonceBound: String,
    val fromPlayServices: Boolean,
    val failureReason: String? = null
)

/**
 * Google Play Integrity Client Engine.
 *
 * Acquires hardware-backed runtime binary, Play Store licensing, and Strong Integrity verdicts
 * from Google Play Services bound to the server's ephemeral `attestationNonce`.
 *
 * Fail-Closed Policy:
 * - Release builds (`!NetworkEnvironmentConfig.isDebugBuild`) require a configured
 *   `LITHOQ_PLAY_CLOUD_PROJECT_NUMBER` and a genuine Play Integrity token from Play Services.
 * - Debug builds safely allow local emulator development when Play Services / Project Number are absent.
 */
object PlayIntegrityAttestor {

    private const val TIMEOUT_MS = 12_000L

    fun readConfiguredCloudProjectNumber(context: Context): Long? {
        return try {
            val raw = context.resources.getString(R.string.lithoq_play_cloud_project_number).trim()
            raw.toLongOrNull()?.takeIf { it > 0L }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Normalizes an anti-replay nonce into a Play Integrity URL-safe string (16..500 chars).
     */
    fun normalizePlayIntegrityNonce(serverNonce: String?, fallbackMaterial: String): String {
        val raw = serverNonce?.trim()?.takeIf { it.isNotBlank() } ?: fallbackMaterial.trim()
        if (raw.length in 16..500 && raw.matches(Regex("^[A-Za-z0-9_-]+$"))) {
            return raw
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(StandardCharsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    suspend fun requestIntegrityVerdict(
        context: Context,
        serverNonce: String?,
        fallbackMaterial: String
    ): PlayIntegrityAttestationResult {
        val isDebug = NetworkEnvironmentConfig.isDebugBuild
        val effectiveNonce = normalizePlayIntegrityNonce(serverNonce, fallbackMaterial)
        val cloudProjectNumber = readConfiguredCloudProjectNumber(context)

        if (!isDebug && cloudProjectNumber == null) {
            return PlayIntegrityAttestationResult(
                token = null,
                nonceBound = effectiveNonce,
                fromPlayServices = false,
                failureReason = "FAIL-CLOSED RELEASE POLICY: LITHOQ_PLAY_CLOUD_PROJECT_NUMBER is required for Google Play Integrity."
            )
        }

        val tokenResult = withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine<Result<String>> { cont ->
                try {
                    val manager = IntegrityManagerFactory.create(context.applicationContext)
                    val builder = IntegrityTokenRequest.builder().setNonce(effectiveNonce)
                    if (cloudProjectNumber != null) {
                        builder.setCloudProjectNumber(cloudProjectNumber)
                    }
                    manager.requestIntegrityToken(builder.build())
                        .addOnSuccessListener { response ->
                            if (cont.isActive) {
                                val tok = response.token()?.trim().orEmpty()
                                if (tok.isNotBlank()) {
                                    cont.resume(Result.success(tok))
                                } else {
                                    cont.resume(Result.failure(IllegalStateException("Google Play Integrity returned an empty token.")))
                                }
                            }
                        }
                        .addOnFailureListener { ex ->
                            if (cont.isActive) {
                                cont.resume(Result.failure(ex))
                            }
                        }
                } catch (t: Throwable) {
                    if (cont.isActive) {
                        cont.resume(Result.failure(t))
                    }
                }
            }
        }

        if (tokenResult == null) {
            return if (isDebug) {
                PlayIntegrityAttestationResult(token = null, nonceBound = effectiveNonce, fromPlayServices = false)
            } else {
                PlayIntegrityAttestationResult(
                    token = null,
                    nonceBound = effectiveNonce,
                    fromPlayServices = false,
                    failureReason = "Google Play Integrity request timed out in Release fail-closed build."
                )
            }
        }

        return tokenResult.fold(
            onSuccess = { tok ->
                PlayIntegrityAttestationResult(
                    token = tok,
                    nonceBound = effectiveNonce,
                    fromPlayServices = true
                )
            },
            onFailure = { err ->
                if (isDebug) {
                    PlayIntegrityAttestationResult(
                        token = null,
                        nonceBound = effectiveNonce,
                        fromPlayServices = false,
                        failureReason = err.message
                    )
                } else {
                    PlayIntegrityAttestationResult(
                        token = null,
                        nonceBound = effectiveNonce,
                        fromPlayServices = false,
                        failureReason = "Google Play Integrity rejected or unavailable: ${err.message}"
                    )
                }
            }
        )
    }
}
