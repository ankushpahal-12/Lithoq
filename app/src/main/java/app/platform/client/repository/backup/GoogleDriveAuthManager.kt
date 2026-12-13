package app.platform.client.repository.backup

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Minimal-privilege Google OAuth authorization bridge using Google Identity Services
 * (`Identity.getAuthorizationClient`) scoped strictly to hidden `drive.appdata`,
 * plus account switching (`Prompt.SELECT_ACCOUNT`), token eviction (`ClearTokenRequest`),
 * and full access revocation (`RevokeAccessRequest`).
 */
object GoogleDriveAuthManager {

    const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"

    sealed class DriveAuthOutcome {
        data class Authorized(val accessToken: String) : DriveAuthOutcome()
        data class ResolutionRequired(val pendingIntent: PendingIntent) : DriveAuthOutcome()
        data class Unavailable(val reason: String) : DriveAuthOutcome()
    }

    suspend fun authorizeDriveAppData(
        context: Context,
        forceAccountPicker: Boolean = false
    ): DriveAuthOutcome {
        val builder = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_APPDATA_SCOPE)))
        if (forceAccountPicker) {
            builder.setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
        }
        val request = builder.build()
        return suspendCancellableCoroutine { cont ->
            Identity.getAuthorizationClient(context)
                .authorize(request)
                .addOnSuccessListener { result ->
                    if (!cont.isActive) return@addOnSuccessListener
                    val token = result.accessToken
                    if (result.hasResolution() && result.pendingIntent != null) {
                        cont.resume(DriveAuthOutcome.ResolutionRequired(result.pendingIntent!!))
                    } else if (!token.isNullOrBlank()) {
                        cont.resume(DriveAuthOutcome.Authorized(token))
                    } else {
                        cont.resume(
                            DriveAuthOutcome.Unavailable(
                                "Google Drive access token was unavailable; retry or choose another backup target."
                            )
                        )
                    }
                }
                .addOnFailureListener { e ->
                    if (!cont.isActive) return@addOnFailureListener
                    cont.resume(
                        DriveAuthOutcome.Unavailable(
                            e.message ?: "Google Play Services Drive authorization failed."
                        )
                    )
                }
        }
    }

    /**
     * Silent-only token acquisition used for background zero-friction backups and silent
     * best-effort Duress cleanup (never launches any OS consent UI under coercion).
     */
    suspend fun trySilentTokenOnly(context: Context): String? {
        return when (val res = authorizeDriveAppData(context, forceAccountPicker = false)) {
            is DriveAuthOutcome.Authorized -> res.accessToken
            is DriveAuthOutcome.ResolutionRequired, is DriveAuthOutcome.Unavailable -> null
        }
    }

    fun parseResolutionResult(context: Context, intent: Intent?): Result<String> {
        if (intent == null) {
            return Result.failure(IllegalStateException("Google Drive authorization cancelled."))
        }
        return try {
            val auth = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(intent)
            val token = auth.accessToken
            if (!token.isNullOrBlank()) {
                Result.success(token)
            } else {
                Result.failure(IllegalStateException("Google Drive consent did not return an access token."))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun clearCachedAccessToken(context: Context, accessToken: String) {
        if (accessToken.isBlank()) return
        try {
            val req = ClearTokenRequest.builder()
                .setToken(accessToken)
                .build()
            suspendCancellableCoroutine { cont ->
                Identity.getAuthorizationClient(context)
                    .clearToken(req)
                    .addOnCompleteListener {
                        if (cont.isActive) cont.resume(Unit)
                    }
            }
        } catch (_: Exception) {
        }
        withContext(Dispatchers.IO) {
            try {
                GoogleAuthUtil.clearToken(context, accessToken)
            } catch (_: Exception) {
            }
        }
    }

    suspend fun revokeDriveAccess(context: Context): Boolean {
        return try {
            val req = RevokeAccessRequest.builder()
                .setScopes(listOf(Scope(DRIVE_APPDATA_SCOPE)))
                .build()
            suspendCancellableCoroutine { cont ->
                Identity.getAuthorizationClient(context)
                    .revokeAccess(req)
                    .addOnSuccessListener {
                        if (cont.isActive) cont.resume(true)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(false)
                    }
            }
        } catch (_: Exception) {
            false
        }
    }
}
