package app.platform.client.repository

import android.content.Context
import android.os.Build
import app.platform.client.core.crypto.mnemonic.Bip39EnglishWordList
import app.platform.client.core.crypto.mnemonic.Bip39Mnemonic
import app.platform.client.core.crypto.mnemonic.SovereignKeyDeriver
import app.platform.client.core.crypto.attestation.StrongBoxAttestor
import app.platform.client.core.crypto.pow.HashcashSolver
import app.platform.client.core.crypto.pqc.Curve25519Engine
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.prekey.PrekeyBundleGenerator
import app.platform.client.core.crypto.prekey.PrekeyReplenishmentManager
import app.platform.client.core.crypto.transparency.ContinuityAndGossipCodec
import app.platform.client.core.crypto.vault.BackupEnclaveOprfClient
import app.platform.client.core.crypto.vault.BackupVaultCrypto
import app.platform.client.core.crypto.vault.HardwareSplitShareCustodyManager
import app.platform.client.core.database.dao.AccountDao
import app.platform.client.core.database.dao.AccountRecord
import app.platform.client.core.database.dao.IdentityKeyDao
import app.platform.client.core.database.dao.IdentityKeyRecord
import app.platform.client.core.database.dao.PrekeyDao
import app.platform.client.core.database.dao.PrekeyRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.security.HardwareBiometricUnlocker
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.*
import app.platform.client.core.network.dpop.DPoPProofSigner
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.network.model.extractHttpErrorMessage
import app.platform.client.core.network.model.extractTokenFromUrlOrRaw
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.privacy.SenderFileAliasStore
import app.platform.client.core.security.sim.LiveSimSnapshot
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.core.security.suicide.SuicideWiper
import app.platform.client.core.session.HardRevokeCause
import app.platform.client.core.session.QuickAuthKeyManager
import app.platform.client.core.session.SavedAccountSummary
import app.platform.client.core.session.SessionManager
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Base64

data class OtpRecoveryVerifyOutcome(
    val session: AuthSessionResponse,
    val hasBackupVault: Boolean
)

data class PreparedQuickAuthChallenge(
    val accountId: String,
    val username: String,
    val deviceId: String,
    val dpopJkt: String,
    val challengeId: String,
    val challengeNonce: String,
    val transcript: String,
    val simSnapshot: LiveSimSnapshot
)

class SimPermissionRequiredForQuickAuthException(message: String) : SecurityException(message)

class QuickReauthRevokedException(message: String) : SecurityException(message)

/**
 * Sovereign Account & Local Identity Repository.
 *
 * Interfaces with SQLCipher encrypted tables 'accounts' and 'identity_keys',
 * manages local account session state, and coordinates remote linked devices
 * and emergency panic lockdown operations through NetworkModule.
 */
class AccountRepository(
    private val apiService: IdentityApiService? = null
) {

    companion object {
        fun purgeLocalDataIfAccountChanged(context: Context, newAccountId: String?) {
            val cleanNewId = newAccountId?.trim().orEmpty()
            if (cleanNewId.isEmpty()) return
            try {
                val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                val existingAccount = AccountDao(db).getAccount() ?: return
                if (existingAccount.accountId.equals(cleanNewId, ignoreCase = true)) {
                    return
                }
                val tables = listOf(
                    "poll_votes",
                    "poll_options",
                    "polls",
                    "scheduled_messages",
                    "message_reminders",
                    "messages",
                    "conversations",
                    "contacts",
                    "blocked_users",
                    "ratchet_sessions",
                    "group_policies",
                    "group_members",
                    "groups",
                    "group_treekem_epochs",
                    "group_message_receipts",
                    "peer_call_wakeup_tokens",
                    "call_logs",
                    "kt_gossip_history",
                    "peer_identity_trust",
                    "transparency_audits",
                    "prekeys",
                    "identity_keys",
                    "accounts"
                )
                for (table in tables) {
                    runCatching { db.execSQL("DELETE FROM $table") }
                }
                runCatching {
                    app.platform.client.core.database.remainders.ReminderAlarmScheduler.cancelAllAlarms(context)
                }
                runCatching {
                    app.platform.client.core.database.scheduled.ScheduledSendScheduler.cancelAndWipeAll(context)
                }
                runCatching { SenderFileAliasStore.clearAll(context) }
                runCatching { ChatFileHelper.purgeDecryptedMediaCache(context) }
                runCatching { PrekeyRepository.clearWatermarks(context) }
                runCatching { PrekeyReplenishmentManager.onSessionCleared(context) }
            } catch (_: Throwable) {}
        }
    }

    private fun getService(context: Context): IdentityApiService {
        return apiService ?: NetworkModule.getIdentityApiService(context)
    }

    suspend fun getAccount(context: Context): AccountRecord? = withContext(Dispatchers.IO) {
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            AccountDao(db).getAccount()
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun getIdentityKeys(context: Context): IdentityKeyRecord? = withContext(Dispatchers.IO) {
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            IdentityKeyDao(db).getIdentityKeys()
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun setPanicLock(context: Context, accountId: String, isLocked: Boolean) = withContext(Dispatchers.IO) {
        if (isLocked) {
            try {
                ChatFileHelper.wipeAvatarCache(context)
            } catch (_: Throwable) {}
        }
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val dao = AccountDao(db)
            dao.setPanicLock(accountId, isLocked)
            if (isLocked) {
                dao.clearLocalAvatarVisualOnly()
            }
        } catch (_: Throwable) {}
    }

    suspend fun logout(
        context: Context,
        preserveSavedAccount: Boolean = true
    ) = withContext(Dispatchers.IO) {
        try {
            PushNotificationCoordinator.onLogout(context)
        } catch (_: Throwable) {}

        val sessionManager = SessionManager.getInstance(context)
        val activeAccountId = sessionManager.getAccountId()
        val activeUsername = sessionManager.getUsername()
        val isDemo = sessionManager.isDemoSession()
        val refreshToken = sessionManager.getRefreshToken()

        // 1. Server-Side Revocation: Invalidate refresh token and add session ID to Redis denylist
        if (!refreshToken.isNullOrBlank()) {
            try {
                NetworkModule.execute(context) { api ->
                    api.logout(
                        request = RefreshTokenRequest(
                            refreshToken = refreshToken,
                            revokeQuickReauth = !preserveSavedAccount
                        )
                    )
                }
            } catch (_: Throwable) {
                // Fail-safe: Network failure should never prevent local cryptographic wipe
            }
        }

        // 2. Local Cryptographic Purge: Wipe session credentials, SIM cache, prekeys, watermarks, aliases, and SQLCipher tables
        SimBindingManager.clearSessionState(context, activeAccountId)
        clearLocalIdentityAndMediaState(context, wipePrekeys = true)
        sessionManager.clearSessionDueToExpiration(
            reason = "You have been signed out of Lithoq.",
            isSimViolation = false,
            cause = HardRevokeCause.USER_LOGOUT,
            titleOverride = "Signed Out",
            showNoticeDialog = false
        )

        if (preserveSavedAccount && !isDemo && !activeAccountId.isNullOrBlank() && !activeUsername.isNullOrBlank()) {
            val hasQuickKey = QuickAuthKeyManager.isEnrolledForAccount(
                context = context,
                accountId = activeAccountId,
                deviceId = sessionManager.getDeviceId()
            )
            sessionManager.saveSavedAccountSummary(
                accountId = activeAccountId,
                username = activeUsername,
                quickReauthEnrolled = hasQuickKey
            )
        } else {
            sessionManager.clearSavedAccountSummary()
            QuickAuthKeyManager.clearAll(context)
        }
    }

    suspend fun forgetSavedAccount(context: Context) = withContext(Dispatchers.IO) {
        SessionManager.getInstance(context).clearSavedAccountSummary()
        QuickAuthKeyManager.clearAll(context)
    }

    /**
     * Best-effort provisioning & server binding of a hardware-biometric-gated ML-DSA-44
     * quick re-authentication key after any verified interactive login, signup, or recovery.
     * Never stores PINs, passwords, or bearer tokens, and never blocks login on ineligible devices.
     */
    suspend fun enrollQuickReauthIfEligible(
        context: Context,
        rotateIfAlreadyEnrolled: Boolean = false,
        syncWithServer: Boolean = true,
        isDuressSession: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val sessionManager = SessionManager.getInstance(context)
        if (isDuressSession) {
            sessionManager.clearSavedAccountSummary()
            QuickAuthKeyManager.clearAll(context)
            return@withContext false
        }
        if (!sessionManager.isLoggedIn() || sessionManager.isDemoSession()) {
            return@withContext false
        }
        val accountId = sessionManager.getAccountId()?.trim()?.takeIf { it.isNotBlank() } ?: return@withContext false
        val username = sessionManager.getUsername()?.trim()?.takeIf { it.isNotBlank() } ?: return@withContext false
        val deviceId = sessionManager.getDeviceId()

        val wasAlreadyEnrolled = !rotateIfAlreadyEnrolled &&
            QuickAuthKeyManager.isEnrolledForAccount(
                context = context,
                accountId = accountId,
                deviceId = deviceId
            )

        val pubB64 = if (wasAlreadyEnrolled) {
            QuickAuthKeyManager.getEnrolledPublicKeyBase64(context, accountId, deviceId)
                ?: QuickAuthKeyManager.generateAndSealKeyPair(
                    context = context,
                    accountId = accountId,
                    deviceId = deviceId
                )
        } else {
            QuickAuthKeyManager.generateAndSealKeyPair(
                context = context,
                accountId = accountId,
                deviceId = deviceId
            )
        }
        if (pubB64.isNullOrBlank()) {
            QuickAuthKeyManager.clearAll(context)
            sessionManager.saveSavedAccountSummary(accountId, username, quickReauthEnrolled = false)
            return@withContext false
        }

        if (!syncWithServer) {
            sessionManager.saveSavedAccountSummary(accountId, username, quickReauthEnrolled = true)
            return@withContext true
        }

        val enrollRes = NetworkModule.execute(context) { api ->
            api.enrollQuickReauth(QuickReauthEnrollRequest(pqcPublicKeyBase64 = pubB64))
        }
        val enrolled = when (enrollRes) {
            is NetworkResult.Success -> true
            is NetworkResult.Failure.HttpError -> {
                if (!wasAlreadyEnrolled || enrollRes.code in setOf(400, 401, 403)) {
                    QuickAuthKeyManager.clearAll(context)
                    false
                } else {
                    true
                }
            }
            is NetworkResult.Failure.SecurityViolation,
            is NetworkResult.Failure.SessionExpired -> {
                QuickAuthKeyManager.clearAll(context)
                false
            }
            is NetworkResult.Failure.NoConnection,
            is NetworkResult.Failure.NetworkError,
            is NetworkResult.Failure.RateLimited -> {
                if (!wasAlreadyEnrolled) {
                    QuickAuthKeyManager.clearAll(context)
                    false
                } else {
                    true
                }
            }
        }
        sessionManager.saveSavedAccountSummary(accountId, username, quickReauthEnrolled = enrolled)
        enrolled
    }

    suspend fun prepareQuickBiometricChallenge(
        context: Context,
        savedAccount: SavedAccountSummary
    ): Result<PreparedQuickAuthChallenge> = withContext(Dispatchers.IO) {
        try {
            if (!NetworkModule.isOnline(context)) {
                return@withContext Result.failure(
                    IllegalStateException("No internet connection. Connect to the internet to sign back in.")
                )
            }
            SimBindingManager.invalidateCache()
            val simSnapshot = SimBindingManager.getSnapshot(context, forceRefresh = true)
            if (!simSnapshot.permissionGranted) {
                return@withContext Result.failure(
                    SimPermissionRequiredForQuickAuthException(
                        "Phone state permission is required to verify your registered SIM card."
                    )
                )
            }
            if (!simSnapshot.simPresent || simSnapshot.simState == "ABSENT") {
                return@withContext Result.failure(
                    SecurityException("Insert your registered SIM card into this phone to continue.")
                )
            }
            val sessionManager = SessionManager.getInstance(context)
            val deviceId = sessionManager.getDeviceId()
            if (!QuickAuthKeyManager.isEnrolledForAccount(context, savedAccount.accountId, deviceId)) {
                sessionManager.saveSavedAccountSummary(
                    accountId = savedAccount.accountId,
                    username = savedAccount.username,
                    quickReauthEnrolled = false
                )
                return@withContext Result.failure(
                    QuickReauthRevokedException(
                        "Hardware quick sign-in key is no longer available on this phone. Sign in once with your full credentials."
                    )
                )
            }
            val dpopJkt = runCatching { DPoPProofSigner.getJwkThumbprint() }.getOrNull().orEmpty()
            val service = getService(context)
            val challengeRes = service.requestSovereignChallenge(
                request = SovereignChallengeRequest(identifier = savedAccount.accountId)
            )
            if (!challengeRes.isSuccessful || challengeRes.body() == null) {
                return@withContext Result.failure(
                    extractRepositoryErrorException(challengeRes, "Unable to request quick sign-in challenge")
                )
            }
            val challenge = challengeRes.body()!!
            val transcript = QuickAuthKeyManager.buildQuickReauthTranscript(
                accountId = savedAccount.accountId,
                deviceId = deviceId,
                dpopJkt = dpopJkt,
                challengeNonce = challenge.challengeNonce
            )
            Result.success(
                PreparedQuickAuthChallenge(
                    accountId = savedAccount.accountId,
                    username = savedAccount.username,
                    deviceId = deviceId,
                    dpopJkt = dpopJkt,
                    challengeId = challenge.challengeId,
                    challengeNonce = challenge.challengeNonce,
                    transcript = transcript,
                    simSnapshot = simSnapshot
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun completeQuickBiometricLogin(
        context: Context,
        prepared: PreparedQuickAuthChallenge,
        pqcSignatureBase64: String
    ): Result<AuthSessionResponse> = withContext(Dispatchers.IO) {
        try {
            val service = getService(context)
            val sessionManager = SessionManager.getInstance(context)
            val hexNonceBytes = StrongBoxAttestor.decodeHexNonceOrNull(prepared.challengeNonce)
            if (!NetworkEnvironmentConfig.isDebugBuild && hexNonceBytes == null) {
                return@withContext Result.failure(
                    SecurityException("Malformed ephemeral quick sign-in challengeNonce received from server.")
                )
            }
            val attestationBundle = StrongBoxAttestor.collectPostSignupAttestation(
                context = context,
                bindingMaterial = prepared.deviceId,
                fallbackIntegrityMaterial = "quick-login:${prepared.accountId}:${prepared.deviceId}",
                serverNonce = prepared.challengeNonce,
                explicitChallengeBytes = hexNonceBytes ?: prepared.challengeNonce.trim().toByteArray(Charsets.UTF_8)
            )
            val loginRes = service.quickLogin(
                QuickLoginRequest(
                    identifier = prepared.accountId,
                    challengeId = prepared.challengeId,
                    pqcSignature = pqcSignatureBase64,
                    challengeNonce = prepared.challengeNonce,
                    hardwareAttestationStatement = attestationBundle.attestationStatementCsv,
                    attestationCertificateChain = attestationBundle.certificateChainBase64.takeIf { it.isNotEmpty() },
                    playIntegrityToken = attestationBundle.playIntegrityToken,
                    simBinding = prepared.simSnapshot.toApiPayload()
                )
            )
            if (!loginRes.isSuccessful || loginRes.body() == null) {
                val errEx = extractRepositoryErrorException(loginRes, "Quick sign-in was rejected")
                val code = loginRes.code()
                val msg = errEx.message.orEmpty()
                if ((code == 401 || code == 403) && (
                        msg.contains("revoked", ignoreCase = true) ||
                            msg.contains("not enrolled", ignoreCase = true) ||
                            msg.contains("mismatch", ignoreCase = true) ||
                            msg.contains("SIM", ignoreCase = true) ||
                            msg.contains("not active", ignoreCase = true) ||
                            msg.contains("locked", ignoreCase = true) ||
                            msg.contains("unavailable", ignoreCase = true) ||
                            msg.contains("closed", ignoreCase = true) ||
                            msg.contains("blocked", ignoreCase = true)
                        )
                ) {
                    sessionManager.clearSavedAccountSummary()
                    QuickAuthKeyManager.clearAll(context)
                    return@withContext Result.failure(QuickReauthRevokedException(msg))
                }
                return@withContext Result.failure(errEx)
            }

            val session = loginRes.body()!!
            sessionManager.saveSession(session)
            SimBindingManager.pinCurrentSimLocally(
                context = context,
                accountId = session.accountId,
                snapshot = prepared.simSnapshot
            )
            val postLoginRes = handlePostLoginReactivationAndKeys(
                context = context,
                session = session,
                syncQuickReauth = false
            )
            postLoginRes.getOrElse { return@withContext Result.failure(it) }
            Result.success(session)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Auto-logout triggered by SIM ejection or SIM mismatch:
     * Revokes tokens / tears down push & session state while PRESERVING the encrypted Local SQLCipher DB
     * so returning with the same bound SIM preserves chats & E2EE identity keys.
     */
    suspend fun logoutOnSimViolation(
        context: Context,
        noticeTitle: String? = null,
        noticeMessage: String? = null
    ) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val sessionManager = SessionManager.getInstance(appCtx)
        val activeAccountId = sessionManager.getAccountId()
        val refreshToken = sessionManager.getRefreshToken()

        try {
            PushNotificationCoordinator.onLogout(appCtx)
        } catch (_: Throwable) {}

        var serverRevoked = false
        if (!refreshToken.isNullOrBlank()) {
            try {
                val res = NetworkModule.execute(appCtx) { api ->
                    api.logout(request = RefreshTokenRequest(refreshToken = refreshToken))
                }
                serverRevoked = res is NetworkResult.Success
            } catch (_: Throwable) {
                serverRevoked = false
            }
            if (!serverRevoked) {
                sessionManager.savePendingServerRevokeToken(refreshToken)
            }
        }

        if (!noticeTitle.isNullOrBlank() && !noticeMessage.isNullOrBlank()) {
            sessionManager.saveSimLogoutNotice(noticeTitle, noticeMessage)
        }
        sessionManager.setLoggedOutBySimViolation(true)

        SimBindingManager.clearSessionState(appCtx, activeAccountId)
        sessionManager.clearSavedAccountSummary()
        QuickAuthKeyManager.clearAll(appCtx)
        val resolvedTitle = noticeTitle?.takeIf { it.isNotBlank() } ?: "SIM Security Alert"
        val resolvedMsg = noticeMessage?.takeIf { it.isNotBlank() }
            ?: "Signed out because your registered SIM card is missing or changed."
        sessionManager.clearSessionDueToExpiration(
            reason = resolvedMsg,
            isSimViolation = true,
            cause = HardRevokeCause.SIM_SWAP_OR_EJECTED,
            titleOverride = resolvedTitle,
            showNoticeDialog = true
        )
    }

    suspend fun flushPendingServerRevokeIfAny(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        if (!NetworkModule.isOnline(appCtx)) return@withContext
        val pendingToken = SessionManager.getInstance(appCtx).consumePendingServerRevokeToken() ?: return@withContext
        try {
            val res = NetworkModule.execute(appCtx) { api ->
                api.logout(request = RefreshTokenRequest(refreshToken = pendingToken))
            }
            if (res !is NetworkResult.Success) {
                SessionManager.getInstance(appCtx).savePendingServerRevokeToken(pendingToken)
            }
        } catch (_: Throwable) {
            SessionManager.getInstance(appCtx).savePendingServerRevokeToken(pendingToken)
        }
    }

    private fun clearLocalIdentityAndMediaState(context: Context, wipePrekeys: Boolean) {
        SessionManager.getInstance(context).clearSession()
        runCatching {
            HardwareSplitShareCustodyManager.clearRecoveryEntropy(context)
        }
        runCatching {
            app.platform.client.core.database.remainders.ReminderAlarmScheduler.cancelAllAlarms(context)
        }
        runCatching {
            app.platform.client.core.database.scheduled.ScheduledSendScheduler.cancelAndWipeAll(context)
        }
        SenderFileAliasStore.clearAll(context)
        ChatFileHelper.purgeDecryptedMediaCache(context)
        if (wipePrekeys) {
            PrekeyRepository.clearWatermarks(context)
            PrekeyReplenishmentManager.onSessionCleared(context)
        }
        try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            AccountDao(db).deleteAccount()
            IdentityKeyDao(db).deleteIdentityKeys()
            runCatching {
                app.platform.client.core.database.dao.MessageReminderDao(db).deleteAll()
                app.platform.client.core.database.dao.ScheduledMessageDao(db).deleteAll()
                app.platform.client.core.database.dao.PollDao(db).deleteAll()
            }
            if (wipePrekeys) {
                PrekeyDao(db).deleteAllPrekeys()
            }
        } catch (_: Throwable) {}
    }

    /**
     * Proactively rotates the session tokens (RTR) before expiration.
     */
    suspend fun refreshSession(context: Context): NetworkResult<AuthSessionResponse> {
        val sessionManager = SessionManager.getInstance(context)
        val refreshToken = sessionManager.getRefreshToken()
            ?: return NetworkResult.Failure.NetworkError(IllegalStateException("No refresh token available."))

        val result = NetworkModule.execute(context) { api ->
            api.refreshSession(request = RefreshTokenRequest(refreshToken = refreshToken))
        }

        if (result is NetworkResult.Success) {
            sessionManager.saveSession(result.data)
        }
        return result
    }

    fun isLoggedIn(context: Context): Boolean {
        return SessionManager.getInstance(context).isLoggedIn()
    }

    fun getActiveAccountId(context: Context): String? {
        return SessionManager.getInstance(context).getAccountId()
    }

    fun getActiveUsername(context: Context): String? {
        return SessionManager.getInstance(context).getUsername()
    }

    // =========================================================================
    // Linked Devices & Remote Revocation (Component 2)
    // =========================================================================

    suspend fun getActiveSessions(context: Context): NetworkResult<List<ActiveSessionResponse>> {
        return NetworkModule.execute(context) { api ->
            api.getLinkedDevices()
        }
    }

    // =========================================================================
    // Hardware & Carrier SIM Binding / Anti-SIM-Swap Shield
    // =========================================================================

    suspend fun getSimBindingStatus(context: Context): NetworkResult<SimBindingStatusResponse> {
        val snap = withContext(Dispatchers.IO) {
            SimBindingManager.getSnapshot(context, forceRefresh = true)
        }
        val res = NetworkModule.execute(context) { api ->
            api.getSimBindingStatus()
        }
        if (res is NetworkResult.Success) {
            val accountId = getActiveAccountId(context)
            if (!accountId.isNullOrBlank()) {
                SimBindingManager.syncFromServerStatus(context, accountId, res.data, snap)
            }
        }
        return res
    }

    suspend fun verifySimBindingWithServer(context: Context): NetworkResult<SimBindingStatusResponse> {
        val snap = withContext(Dispatchers.IO) {
            SimBindingManager.getSnapshot(context, forceRefresh = true)
        }
        val res = NetworkModule.execute(context) { api ->
            api.verifySimBinding(snap.toApiPayload())
        }
        if (res is NetworkResult.Success) {
            val accountId = getActiveAccountId(context)
            if (!accountId.isNullOrBlank()) {
                SimBindingManager.syncFromServerStatus(context, accountId, res.data, snap)
            }
        }
        return res
    }

    suspend fun revokeLinkedDevice(context: Context, sessionId: String): NetworkResult<Map<String, String>> {
        return NetworkModule.execute(context) { api ->
            api.revokeLinkedDevice(sessionId = sessionId)
        }
    }

    // =========================================================================
    // Emergency Account Panic Lockdown (Component 1)
    // =========================================================================

    private data class SignedSovereignChallengeProof(
        val canonicalAccountId: String,
        val challengeId: String,
        val challengeNonce: String,
        val pqcSignatureB64: String
    )

    private sealed class SovereignChallengeSigningOutcome {
        data class Signed(val proof: SignedSovereignChallengeProof) : SovereignChallengeSigningOutcome()
        data class Failed(val failure: NetworkResult.Failure) : SovereignChallengeSigningOutcome()
    }

    private suspend fun obtainEmergencyPlayIntegrityToken(
        context: Context,
        serverNonce: String?,
        fallbackMaterial: String
    ): Result<String?> {
        val result = app.platform.client.core.crypto.attestation.PlayIntegrityAttestor.requestIntegrityVerdict(
            context = context,
            serverNonce = serverNonce,
            fallbackMaterial = fallbackMaterial
        )
        if (!app.platform.client.core.network.NetworkEnvironmentConfig.isDebugBuild && result.token.isNullOrBlank()) {
            return Result.failure(
                SecurityException(
                    result.failureReason
                        ?: "Google Play Strong Integrity verification is unavailable on this device."
                )
            )
        }
        return Result.success(result.token)
    }

    private suspend fun signSovereignActionWithDeviceKey(
        context: Context,
        identifier: String?,
        actionLabel: String,
        preferAuthenticatedSession: Boolean = false,
        transcriptBuilder: (canonicalAccountId: String, challengeNonce: String) -> String
    ): SovereignChallengeSigningOutcome {
        val rawId = identifier ?: getActiveAccountId(context)
        val cleanIdentifier = rawId?.trim()?.uppercase()?.removePrefix("AC-")
        if (cleanIdentifier.isNullOrBlank()) {
            return SovereignChallengeSigningOutcome.Failed(
                NetworkResult.Failure.HttpError(
                    code = 400,
                    rawError = null,
                    message = "Account identifier is unavailable for $actionLabel challenge."
                )
            )
        }

        val identityKeys = try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            IdentityKeyDao(db).getIdentityKeys()
        } catch (sec: SecurityException) {
            return SovereignChallengeSigningOutcome.Failed(
                NetworkResult.Failure.HttpError(
                    code = 403,
                    rawError = null,
                    message = sec.message ?: "Hardware database integrity check failed before signing $actionLabel."
                )
            )
        } catch (_: Exception) {
            null
        }
        val mldsaPriv = identityKeys?.mldsaPrivateKey
        val mldsaPub = identityKeys?.mldsaPublicKey
        if (mldsaPriv == null || mldsaPriv.isEmpty() || mldsaPub == null || mldsaPub.isEmpty()) {
            return SovereignChallengeSigningOutcome.Failed(
                NetworkResult.Failure.HttpError(
                    code = 403,
                    rawError = null,
                    message = "Device ML-DSA-44 signing key is missing. Initialize or sync device keys before $actionLabel."
                )
            )
        }

        return try {
            val authHeader = if (preferAuthenticatedSession) {
                SessionManager.getInstance(context).getAccessToken()?.trim()?.takeIf { it.isNotBlank() }?.let { "Bearer $it" }
            } else {
                null
            }
            val challengeResult = NetworkModule.execute(context) { api ->
                api.requestSovereignChallenge(
                    request = SovereignChallengeRequest(identifier = cleanIdentifier),
                    authHeader = authHeader
                )
            }
            val challenge = when (challengeResult) {
                is NetworkResult.Success -> challengeResult.data
                is NetworkResult.Failure -> return SovereignChallengeSigningOutcome.Failed(challengeResult)
            }

            val canonicalAccountId = challenge.accountId?.trim()?.takeIf { it.isNotBlank() } ?: cleanIdentifier
            val transcript = transcriptBuilder(canonicalAccountId, challenge.challengeNonce)
            val sigBytes = MlDsaEngine.sign(
                message = transcript.toByteArray(Charsets.UTF_8),
                privateKeyBytes = mldsaPriv,
                publicKeyBytes = mldsaPub
            )
            val sigB64 = Base64.getEncoder().encodeToString(sigBytes)
            SovereignChallengeSigningOutcome.Signed(
                SignedSovereignChallengeProof(
                    canonicalAccountId = canonicalAccountId,
                    challengeId = challenge.challengeId,
                    challengeNonce = challenge.challengeNonce,
                    pqcSignatureB64 = sigB64
                )
            )
        } finally {
            SecureZeroizer.wipe(mldsaPriv)
        }
    }

    suspend fun triggerPanicLock(
        context: Context,
        sovereignPin: String? = null,
        wipeLocalData: Boolean = false
    ): NetworkResult<Map<String, String>> = withContext(Dispatchers.IO) {
        val activeAccountId = getActiveAccountId(context)
        val deviceId = SessionManager.getInstance(context).getDeviceId().trim().ifBlank { "UNKNOWN_DEVICE" }
        val cleanReason = "USER_INITIATED_PANIC_LOCK"

        val signedOutcome = signSovereignActionWithDeviceKey(
            context = context,
            identifier = activeAccountId,
            actionLabel = "panic lock",
            preferAuthenticatedSession = true
        ) { canonicalAccountId, nonce ->
            "LITHOQ_PANIC_LOCK_V1|$canonicalAccountId|$nonce|$deviceId|$cleanReason"
        }
        val proof = when (signedOutcome) {
            is SovereignChallengeSigningOutcome.Signed -> signedOutcome.proof
            is SovereignChallengeSigningOutcome.Failed -> return@withContext signedOutcome.failure
        }
        val integrityToken = obtainEmergencyPlayIntegrityToken(
            context = context,
            serverNonce = proof.challengeNonce,
            fallbackMaterial = "panic-lock:${proof.canonicalAccountId}"
        ).getOrElse { err ->
            return@withContext NetworkResult.Failure.HttpError(
                code = 403,
                rawError = null,
                message = err.message ?: "Google Play Strong Integrity check failed."
            )
        }

        val request = PanicLockRequest(
            identifier = proof.canonicalAccountId,
            recoveryPin = sovereignPin?.trim(),
            reason = cleanReason,
            challengeId = proof.challengeId,
            pqcSignature = proof.pqcSignatureB64,
            playIntegrityToken = integrityToken
        )

        val result = NetworkModule.execute(context) { api ->
            api.triggerPanicLock(body = request)
        }

        if (result is NetworkResult.Success) {
            val resolvedAccount = activeAccountId ?: proof.canonicalAccountId
            setPanicLock(context, resolvedAccount, true)
            runCatching { PushNotificationCoordinator.onLogout(context) }
            SimBindingManager.clearSessionState(context, resolvedAccount)
            runCatching { app.platform.client.core.database.remainders.ReminderAlarmScheduler.cancelAllAlarms(context) }
            runCatching { app.platform.client.core.database.scheduled.ScheduledSendScheduler.cancelAndWipeAll(context) }
            if (wipeLocalData) {
                SuicideWiper.wipeStorageWithoutExit(context)
            }
            val panicMsg = result.data["message"]?.takeIf { it.isNotBlank() }
                ?: "Emergency Panic Lock activated. All sessions were terminated until Sovereign Recovery."
            SessionManager.getInstance(context).clearSessionDueToExpiration(
                reason = panicMsg,
                isSimViolation = false,
                cause = HardRevokeCause.PANIC_LOCK,
                titleOverride = "Panic Lock Activated",
                showNoticeDialog = true
            )
        }

        result
    }

    suspend fun emergencyLockoutAccount(
        context: Context,
        identifier: String,
        pin: String,
        wipeAllDevices: Boolean
    ): NetworkResult<EmergencyLockoutResponse> {
        val trimmedIdentifier = identifier.trim()
        val integrityToken = obtainEmergencyPlayIntegrityToken(
            context = context,
            serverNonce = null,
            fallbackMaterial = "lockout:${trimmedIdentifier.uppercase()}"
        ).getOrElse { err ->
            return NetworkResult.Failure.HttpError(
                code = 403,
                rawError = null,
                message = err.message ?: "Google Play Strong Integrity check failed."
            )
        }
        val request = EmergencyLockoutRequest(
            identifier = trimmedIdentifier,
            pin = pin.trim(),
            wipeAllDevices = wipeAllDevices,
            playIntegrityToken = integrityToken
        )

        val result = NetworkModule.execute(context) { api ->
            api.emergencyLockoutAccount(request)
        }

        if (result is NetworkResult.Success) {
            val lockedAccountId = result.data.accountId?.trim()?.takeIf { it.isNotBlank() }
            val activeAccountId = getActiveAccountId(context)?.trim()?.takeIf { it.isNotBlank() }
            if (lockedAccountId != null && activeAccountId != null &&
                lockedAccountId.equals(activeAccountId, ignoreCase = true)
            ) {
                withContext(Dispatchers.IO) {
                    setPanicLock(context, lockedAccountId, true)
                    SimBindingManager.clearSessionState(context, lockedAccountId)
                    if (wipeAllDevices) {
                        SuicideWiper.wipeStorageWithoutExit(context)
                    }
                    val lockoutMsg = result.data.message?.takeIf { it.isNotBlank() }
                        ?: "Emergency account lockout activated. Please recover access via Sovereign Recovery."
                    SessionManager.getInstance(context).clearSessionDueToExpiration(
                        reason = lockoutMsg,
                        isSimViolation = false,
                        cause = HardRevokeCause.PANIC_LOCK,
                        titleOverride = "Account Locked",
                        showNoticeDialog = true
                    )
                }
            }
        }

        return result
    }

    suspend fun executeRemoteWipe(
        context: Context,
        targetDeviceId: String? = null,
        recoveryPin: String? = null,
        reason: String = "USER_INITIATED_EMERGENCY_WIPE",
        identifier: String? = null
    ): NetworkResult<Map<String, String>> = withContext(Dispatchers.IO) {
        val cleanTarget = targetDeviceId?.trim()?.takeIf { it.isNotEmpty() } ?: "ALL_PRIOR"
        val cleanReason = reason.trim().ifBlank { "PHYSICAL_DEVICE_SEIZURE_EMERGENCY_WIPE" }

        val hasSession = !SessionManager.getInstance(context).getAccessToken().isNullOrBlank()
        val signedOutcome = signSovereignActionWithDeviceKey(
            context = context,
            identifier = identifier,
            actionLabel = "remote wipe",
            preferAuthenticatedSession = identifier.isNullOrBlank() || hasSession
        ) { canonicalAccountId, nonce ->
            "LITHOQ_REMOTE_WIPE_V1|$canonicalAccountId|$nonce|$cleanTarget|$cleanReason"
        }
        val proof = when (signedOutcome) {
            is SovereignChallengeSigningOutcome.Signed -> signedOutcome.proof
            is SovereignChallengeSigningOutcome.Failed -> return@withContext signedOutcome.failure
        }
        val integrityToken = obtainEmergencyPlayIntegrityToken(
            context = context,
            serverNonce = proof.challengeNonce,
            fallbackMaterial = "remote-wipe:${proof.canonicalAccountId}"
        ).getOrElse { err ->
            return@withContext NetworkResult.Failure.HttpError(
                code = 403,
                rawError = null,
                message = err.message ?: "Google Play Strong Integrity check failed."
            )
        }

        val request = RemoteWipeRequest(
            identifier = proof.canonicalAccountId,
            recoveryPin = recoveryPin?.trim(),
            targetDeviceId = targetDeviceId?.trim(),
            reason = cleanReason,
            challengeId = proof.challengeId,
            pqcSignature = proof.pqcSignatureB64,
            playIntegrityToken = integrityToken
        )

        NetworkModule.execute(context) { api ->
            api.executeRemoteWipe(request = request)
        }
    }

    // =========================================================================
    // Account Profile Sync & Management
    // =========================================================================

    suspend fun syncProfileWithServer(context: Context): NetworkResult<UserProfileResponse> {
        val result = NetworkModule.execute(context) { api ->
            api.getProfile()
        }

        if (result is NetworkResult.Success) {
            persistSyncedProfileLocally(context, result.data)
        }

        return result
    }

    suspend fun updateDisplayName(context: Context, newDisplayName: String): NetworkResult<UserProfileResponse> {
        val request = UpdateProfileRequest(displayName = newDisplayName.trim())
        val result = NetworkModule.execute(context) { api ->
            api.updateDisplayName(request = request)
        }

        if (result is NetworkResult.Success) {
            val serverProfile = result.data
            SessionManager.getInstance(context).saveDisplayName(serverProfile.displayName)
            withContext(Dispatchers.IO) {
                try {
                    val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                    AccountDao(db).updateProfile(
                        accountId = serverProfile.accountId,
                        displayName = serverProfile.displayName,
                        recoveryEmail = serverProfile.maskedRecoveryEmail
                    )
                } catch (_: Throwable) {}
            }
        }

        return result
    }

    suspend fun updatePrivacyDiscovery(
        context: Context,
        phoneDiscoveryEnabled: Boolean? = null,
        chatPinRequired: Boolean? = null
    ): NetworkResult<UserProfileResponse> {
        val result = NetworkModule.execute(context) { api ->
            api.updatePrivacyDiscovery(
                request = UpdatePrivacyDiscoveryRequest(
                    phoneDiscoveryEnabled = phoneDiscoveryEnabled,
                    chatPinRequired = chatPinRequired
                )
            )
        }
        if (result is NetworkResult.Success) {
            persistSyncedProfileLocally(context, result.data)
        }
        return result
    }

    suspend fun setOrChangeChatPin(
        context: Context,
        oldPin: String? = null,
        newPin: String
    ): NetworkResult<UserProfileResponse> {
        val cleanNewPin = newPin.trim()
        val result = NetworkModule.execute(context) { api ->
            api.setOrChangeChatPin(
                request = SetChatPinRequest(
                    oldPin = oldPin?.trim()?.takeIf { it.isNotEmpty() },
                    newPin = cleanNewPin
                )
            )
        }
        if (result is NetworkResult.Success) {
            persistSyncedProfileLocally(context, result.data, updatedLocalChatPin = cleanNewPin)
        }
        return result
    }

    suspend fun resetQrInvite(
        context: Context,
        resetToken: Boolean? = true,
        autoExpireHours: Int? = null
    ): NetworkResult<UserProfileResponse> {
        val result = NetworkModule.execute(context) { api ->
            api.resetQrInvite(
                request = ResetQrInviteRequest(
                    resetToken = resetToken,
                    autoExpireHours = autoExpireHours
                )
            )
        }
        if (result is NetworkResult.Success) {
            persistSyncedProfileLocally(context, result.data)
        }
        return result
    }

    suspend fun updateAvatarPointer(
        context: Context,
        avatarBlobId: String?,
        avatarVersion: Long,
        avatarVisibility: String
    ): NetworkResult<UserProfileResponse> {
        val normalizedVisibility = avatarVisibility.trim().uppercase()
        val wireBlobId = if (normalizedVisibility == "EVERYONE") avatarBlobId else null
        val request = UpdateAvatarRequest(
            avatarBlobId = wireBlobId,
            avatarVersion = avatarVersion,
            avatarVisibility = normalizedVisibility
        )
        return NetworkModule.execute(context) { api ->
            api.updateAvatarPointer(request = request)
        }.also { res ->
            recordAvatarRateLimitIfNeeded("avatar_upload", res)
        }
    }

    suspend fun clearAvatarPointer(context: Context): NetworkResult<UserProfileResponse> {
        return NetworkModule.execute(context) { api ->
            api.clearAvatarPointer()
        }.also { res ->
            recordAvatarRateLimitIfNeeded("avatar_upload", res)
        }
    }

    suspend fun lookupContactAvatar(
        context: Context,
        targetAccountId: String
    ): NetworkResult<AvatarLookupResponse> {
        return NetworkModule.execute(context) { api ->
            api.lookupContactAvatar(targetAccountId = targetAccountId.trim().uppercase())
        }.also { res ->
            recordAvatarRateLimitIfNeeded("avatar_fetch", res)
        }
    }

    private fun recordAvatarRateLimitIfNeeded(scope: String, result: NetworkResult<*>) {
        when (result) {
            is NetworkResult.Failure.RateLimited -> {
                FileTransferRateLimiter.recordServerRateLimit(scope, result.retryAfterSeconds?.toInt())
            }
            is NetworkResult.Failure.HttpError -> {
                if (result.code == 429) {
                    val parsed = SphinxFileTunnelClient.parseRetryAfterSeconds(
                        null,
                        result.rawError?.toByteArray(java.nio.charset.StandardCharsets.UTF_8)
                    )
                    FileTransferRateLimiter.recordServerRateLimit(scope, parsed)
                }
            }
            else -> {}
        }
    }

    // =========================================================================
    // Emergency Recovery Email
    // =========================================================================

    suspend fun sendRecoveryEmailOtp(context: Context, email: String): NetworkResult<SendRecoveryEmailResponse> {
        val request = SendRecoveryEmailRequest(email = email.trim())
        return NetworkModule.execute(context) { api ->
            api.sendRecoveryEmailOtp(request = request)
        }
    }

    suspend fun confirmRecoveryEmail(context: Context, challengeId: String, otp: String): NetworkResult<UserProfileResponse> {
        val request = ConfirmRecoveryEmailRequest(challengeId = challengeId, otp = otp.trim())
        val result = NetworkModule.execute(context) { api ->
            api.confirmRecoveryEmail(request = request)
        }

        if (result is NetworkResult.Success) {
            val serverProfile = result.data
            SessionManager.getInstance(context).saveRecoveryEmail(serverProfile.maskedRecoveryEmail)
            withContext(Dispatchers.IO) {
                try {
                    val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                    AccountDao(db).updateProfile(
                        accountId = serverProfile.accountId,
                        displayName = serverProfile.displayName,
                        recoveryEmail = serverProfile.maskedRecoveryEmail
                    )
                } catch (_: Throwable) {}
            }
        }
        return result
    }

    suspend fun removeRecoveryEmail(context: Context): NetworkResult<UserProfileResponse> {
        val result = NetworkModule.execute(context) { api ->
            api.removeRecoveryEmail()
        }

        if (result is NetworkResult.Success) {
            val serverProfile = result.data
            SessionManager.getInstance(context).saveRecoveryEmail(null)
            withContext(Dispatchers.IO) {
                try {
                    val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                    AccountDao(db).updateProfile(
                        accountId = serverProfile.accountId,
                        displayName = serverProfile.displayName,
                        recoveryEmail = null
                    )
                } catch (_: Throwable) {}
            }
        }
        return result
    }

    // =========================================================================
    // Contact Number Migration
    // =========================================================================

    fun verifyBiometricAndSovereignPin(
        context: Context,
        scope: CoroutineScope,
        title: String,
        subtitle: String,
        enteredPin: String,
        bypassBiometricIfDemo: Boolean = false,
        onVerified: () -> Unit,
        onError: (String) -> Unit
    ) {
        val cleanPin = enteredPin.trim()
        if (!cleanPin.matches(Regex("^[0-9]{6,8}$"))) {
            onError("Enter your 8-digit Sovereign PIN to confirm.")
            return
        }
        val runServerPinCheck = {
            scope.launch {
                verifySovereignPinForSensitiveAction(context, cleanPin).fold(
                    onSuccess = { onVerified() },
                    onFailure = { err -> onError(err.message ?: "PIN verification failed.") }
                )
            }
            Unit
        }
        if (bypassBiometricIfDemo) {
            runServerPinCheck()
            return
        }
        HardwareBiometricUnlocker.verifySensitiveAction(
            context = context,
            title = title,
            subtitle = subtitle,
            onVerified = runServerPinCheck,
            onDenied = onError
        )
    }

    suspend fun verifyPinForContactMigration(
        context: Context,
        sovereignPin: String
    ): NetworkResult<NumberChangePermitResponse> {
        val result = NetworkModule.execute(context) { api ->
            api.verifyPinForContactMigration(
                request = VerifyContactMigrationPinRequest(recoveryPin = sovereignPin.trim())
            )
        }
        if (result is NetworkResult.Success) {
            val accountId = getActiveAccountId(context).orEmpty()
            if (accountId.isNotBlank() && result.data.permitToken.isNotBlank()) {
                SimBindingManager.beginNumberChangeWindow(
                    accountId = accountId,
                    permitToken = result.data.permitToken,
                    expiresInSeconds = result.data.expiresInSeconds,
                    context = context
                )
            }
        }
        return result
    }

    suspend fun verifySovereignPinForSensitiveAction(
        context: Context,
        enteredPin: String
    ): Result<VerifySovereignPinResponse> = withContext(Dispatchers.IO) {
        val cleanPin = enteredPin.trim()
        val sessionManager = SessionManager.getInstance(context)
        if (NetworkEnvironmentConfig.isDebugBuild &&
            (sessionManager.getAccountId() == "TEST-8842-DEM9" || sessionManager.getAccessToken()?.startsWith("test_") == true)
        ) {
            if (DuressSecurityManager.isAppLockEnabled(context) &&
                !DuressSecurityManager.verifyCurrentAppLockPin(context, cleanPin)
            ) {
                return@withContext Result.failure(SecurityException("Incorrect App Lock PIN."))
            }
            if (!cleanPin.matches(Regex("^[0-9]{6,8}$"))) {
                return@withContext Result.failure(IllegalArgumentException("Enter your 6–8 digit PIN to continue."))
            }
            return@withContext Result.success(VerifySovereignPinResponse(verified = true, hasRecoveryPin = true))
        }

        when (
            val res = NetworkModule.execute(context) { api ->
                api.verifySovereignPin(
                    request = VerifySovereignPinRequest(recoveryPin = cleanPin.takeIf { it.isNotEmpty() })
                )
            }
        ) {
            is NetworkResult.Success -> {
                val payload = res.data
                if (payload.hasRecoveryPin) {
                    if (payload.verified) {
                        Result.success(payload)
                    } else {
                        Result.failure(SecurityException("Sovereign PIN verification failed."))
                    }
                } else {
                    if (DuressSecurityManager.isAppLockEnabled(context) &&
                        !DuressSecurityManager.verifyCurrentAppLockPin(context, cleanPin)
                    ) {
                        Result.failure(SecurityException("Incorrect App Lock PIN."))
                    } else {
                        Result.success(VerifySovereignPinResponse(verified = true, hasRecoveryPin = false))
                    }
                }
            }
            is NetworkResult.Failure -> {
                Result.failure(SecurityException(res.message))
            }
        }
    }

    fun hasLocalSealedRecoveryPhrase(context: Context): Boolean {
        val accountId = SessionManager.getInstance(context).getAccountId() ?: return false
        return HardwareSplitShareCustodyManager.isRecoveryEntropySealedLocally(context, accountId)
    }

    suspend fun unsealRecoveryPhraseWords(context: Context): Result<List<String>> = withContext(Dispatchers.Default) {
        val accountId = SessionManager.getInstance(context).getAccountId()?.trim()?.takeIf { it.isNotBlank() }
            ?: return@withContext Result.failure(IllegalStateException("Not authenticated."))
        val words = HardwareSplitShareCustodyManager.unsealRecoveryMnemonicWords(context, accountId)
            ?: return@withContext Result.failure(
                IllegalStateException(
                    "Your 24-word recovery phrase is not yet sealed on this phone. Enter your 24 words inside Recovery Key Backup to verify and seal them in hardware storage."
                )
            )
        Result.success(words)
    }

    suspend fun sendContactMigrationOtp(
        context: Context,
        newContact: String,
        permitToken: String? = SimBindingManager.getActiveNumberChangePermit()
    ): Result<SendOtpResponse> {
        return RegistrationRepository(apiService).sendVerificationCode(context, newContact, permitToken)
    }

    suspend fun verifyPhoneViaSnaForContactMigration(
        context: Context,
        newPhone: String,
        permitToken: String? = SimBindingManager.getActiveNumberChangePermit()
    ): Result<VerifyOtpResponse> {
        return RegistrationRepository(apiService).verifyPhoneViaSna(context, newPhone, permitToken)
    }

    suspend fun verifyAndMigrateContact(
        context: Context,
        challengeId: String?,
        otp: String,
        newContact: String,
        permitToken: String? = SimBindingManager.getActiveNumberChangePermit()
    ): NetworkResult<UserProfileResponse> {
        val verifyRes = RegistrationRepository(apiService).verifyOtp(
            context = context,
            challengeId = challengeId,
            otp = otp,
            contact = newContact
        )

        val verificationToken = verifyRes.getOrElse { err ->
            return NetworkResult.Failure.NetworkError(err)
        }.registrationToken

        return migrateContact(
            context = context,
            verificationToken = verificationToken,
            permitToken = permitToken,
            newNormalizedPhoneHint = newContact
        )
    }

    suspend fun migrateContact(
        context: Context,
        verificationToken: String,
        permitToken: String? = SimBindingManager.getActiveNumberChangePermit(),
        newNormalizedPhoneHint: String? = null
    ): NetworkResult<UserProfileResponse> {
        SimBindingManager.invalidateCache()
        val snap = withContext(Dispatchers.IO) {
            SimBindingManager.getSnapshot(context, forceRefresh = true)
        }
        val request = ChangeContactRequest(
            verificationToken = verificationToken,
            permitToken = permitToken,
            simBinding = snap.toApiPayload()
        )
        val result = NetworkModule.execute(context) { api ->
            api.migrateContact(request = request)
        }

        if (result is NetworkResult.Success) {
            val serverProfile = result.data
            serverProfile.maskedContact?.let { SessionManager.getInstance(context).savePrimaryContact(it) }
            withContext(Dispatchers.IO) {
                try {
                    val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                    AccountDao(db).updateProfile(
                        accountId = serverProfile.accountId,
                        displayName = serverProfile.displayName,
                        recoveryEmail = serverProfile.maskedRecoveryEmail
                    )
                } catch (_: Throwable) {}
            }
            when (serverProfile.simBindingAction) {
                "AUTO_BOUND" -> {
                    SimBindingManager.pinCurrentSimLocally(
                        context = context,
                        accountId = serverProfile.accountId,
                        snapshot = snap,
                        registeredPhone = newNormalizedPhoneHint
                    )
                    SimBindingManager.endNumberChangeWindow(context, recheckSim = false)
                }
                "AWAITING_NEW_SIM" -> {
                    val noticeTitle = "Mobile Number Updated"
                    val noticeMessage =
                        "Your number changed to ${serverProfile.maskedContact ?: "your new number"}. Insert your new SIM card and sign in to activate."
                    SimBindingManager.endNumberChangeWindow(context, recheckSim = false)
                    logoutOnSimViolation(
                        context = context,
                        noticeTitle = noticeTitle,
                        noticeMessage = noticeMessage
                    )
                    SimBindingManager.notifyExternalSimLogout(
                        title = noticeTitle,
                        message = noticeMessage
                    )
                }
                else -> {
                    SimBindingManager.endNumberChangeWindow(context, recheckSim = true)
                }
            }
        }
        return result
    }

    // =========================================================================
    // Dead-Man's Inactivity Watchdog Policy
    // =========================================================================

    suspend fun updateWatchdogPolicy(context: Context, hours: Int): NetworkResult<WatchdogPolicyResponse> {
        val request = WatchdogPolicyRequest(deadManInactivityHours = hours)
        val result = NetworkModule.execute(context) { api ->
            api.updateWatchdogPolicy(request = request)
        }
        if (result is NetworkResult.Success) {
            SessionManager.getInstance(context).saveWatchdogHours(hours)
        }
        return result
    }

    // =========================================================================
    // Account Lifecycle: Deactivation & Reactivation
    // =========================================================================

    suspend fun deactivateAccount(context: Context): NetworkResult<DeactivateAccountResponse> {
        val result = NetworkModule.execute(context) { api ->
            api.deactivateAccount()
        }

        if (result is NetworkResult.Success) {
            withContext(Dispatchers.IO) {
                try {
                    PushNotificationCoordinator.onLogout(context)
                } catch (_: Throwable) {}
                clearLocalIdentityAndMediaState(context, wipePrekeys = false)
                SessionManager.getInstance(context).clearSessionDueToExpiration(
                    reason = "Your account has been deactivated and signed out.",
                    isSimViolation = false,
                    cause = HardRevokeCause.USER_LOGOUT,
                    titleOverride = "Account Deactivated",
                    showNoticeDialog = true
                )
            }
        }
        return result
    }

    suspend fun reactivateAccount(context: Context): NetworkResult<UserProfileResponse> {
        val result = NetworkModule.execute(context) { api ->
            api.reactivateAccount()
        }
        if (result is NetworkResult.Success) {
            persistSyncedProfileLocally(context, result.data)
            SessionManager.getInstance(context).setReactivatedNotice(true)
        }
        return result
    }

    /**
     * Instagram-style auto-reactivation and local E2EE key bootstrap upon login.
     *
     * When a user deactivates their account (30-day hold) and signs back in within
     * the grace window, this transparently calls POST /api/v1/accounts/me/reactivate,
     * restores local AccountDao profile state, and re-initializes device E2EE keys
     * if deactivation/logout had cleared SQLCipher identity keys.
     */
    suspend fun handlePostLoginReactivationAndKeys(
        context: Context,
        session: AuthSessionResponse,
        otpAccountStatusHint: String? = null,
        syncQuickReauth: Boolean = true
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val statusFromAuth = session.accountStatus ?: otpAccountStatusHint
            var wasReactivated = false
            var latestProfile: UserProfileResponse? = null

            if (statusFromAuth.equals("DEACTIVATED", ignoreCase = true)) {
                when (val reactivateRes = reactivateAccount(context)) {
                    is NetworkResult.Success -> {
                        wasReactivated = true
                        latestProfile = reactivateRes.data
                    }
                    is NetworkResult.Failure -> {
                        SessionManager.getInstance(context).clearSession()
                        return@withContext Result.failure(Exception(reactivateRes.message))
                    }
                }
            } else {
                when (val profileRes = syncProfileWithServer(context)) {
                    is NetworkResult.Success -> {
                        latestProfile = profileRes.data
                        if (profileRes.data.status.equals("DEACTIVATED", ignoreCase = true)) {
                            when (val reactivateRes = reactivateAccount(context)) {
                                is NetworkResult.Success -> {
                                    wasReactivated = true
                                    latestProfile = reactivateRes.data
                                }
                                is NetworkResult.Failure -> {
                                    SessionManager.getInstance(context).clearSession()
                                    return@withContext Result.failure(Exception(reactivateRes.message))
                                }
                            }
                        }
                    }
                    is NetworkResult.Failure -> {
                        // Proceed if already ACTIVE; keep login resilient to transient profile sync hiccups
                    }
                }
            }

            ensureLocalAccountAndDeviceKeys(
                context = context,
                service = getService(context),
                session = session,
                profile = latestProfile
            )
            try {
                verifySimBindingWithServer(context)
            } catch (_: Throwable) {}
            PushNotificationCoordinator.onSessionEstablished(context)
            runCatching {
                enrollQuickReauthIfEligible(
                    context = context,
                    rotateIfAlreadyEnrolled = false,
                    syncWithServer = syncQuickReauth,
                    isDuressSession = session.duressTriggered
                )
            }

            Result.success(wasReactivated)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // =========================================================================
    // 6-Digit Zero-Knowledge Backup Key Vault Escrow
    // =========================================================================

    suspend fun getBackupVaultStatus(context: Context): NetworkResult<BackupVaultStatusResponse> {
        return NetworkModule.execute(context) { api ->
            api.getBackupVaultStatus()
        }
    }

    suspend fun registerBackupVault(
        context: Context,
        mnemonicWords: List<String>,
        sixDigitPin: String
    ): NetworkResult<BackupVaultStatusResponse> = withContext(Dispatchers.Default) {
        val cleanPin = sixDigitPin.trim()
        if (!cleanPin.matches(Regex("^[0-9]{6}$"))) {
            return@withContext NetworkResult.Failure.NetworkError(
                IllegalArgumentException("Backup Vault PIN must be strictly 6 numeric digits.")
            )
        }

        val cleanedWords = mnemonicWords.map { it.trim().lowercase() }.filter { it.isNotBlank() }
        if (cleanedWords.size != 24) {
            return@withContext NetworkResult.Failure.NetworkError(
                IllegalArgumentException("Please enter all 24 BIP-39 recovery words (${cleanedWords.size}/24 entered).")
            )
        }
        val invalidWords = cleanedWords.filter { it !in Bip39EnglishWordList.WORDS }
        if (invalidWords.isNotEmpty()) {
            return@withContext NetworkResult.Failure.NetworkError(
                IllegalArgumentException("Invalid recovery word(s): ${invalidWords.take(3).joinToString(", ")}")
            )
        }

        var seed: ByteArray? = null
        var mlDsaPriv: ByteArray? = null
        var curvePriv: ByteArray? = null
        var pqBackupPriv: ByteArray? = null
        try {
            seed = Bip39Mnemonic.toSeed(cleanedWords)
            val derivedKeys = SovereignKeyDeriver.deriveAll(seed)
            mlDsaPriv = derivedKeys.mlDsaMasterKeyPair.privateKey
            curvePriv = derivedKeys.curve25519IdentityKeyPair.privateKey
            pqBackupPriv = derivedKeys.backupMlKemKeyPair?.privateKey

            val localAccount = getAccount(context)
            val storedMasterPubKey = localAccount?.masterRecoveryPublicKey
            if (storedMasterPubKey != null && storedMasterPubKey.isNotEmpty() &&
                !derivedKeys.mlDsaMasterKeyPair.publicKey.contentEquals(storedMasterPubKey)
            ) {
                return@withContext NetworkResult.Failure.NetworkError(
                    IllegalArgumentException("Those 24 recovery words do not match the sovereign account signed in on this device.")
                )
            }

            val resolvedAccountId = localAccount?.accountId ?: SessionManager.getInstance(context).getAccountId().orEmpty()
            val result = registerVaultWithDerivedSeed(context, resolvedAccountId, seed, cleanPin)
            if (result is NetworkResult.Success) {
                val sealAccountId = localAccount?.accountId ?: SessionManager.getInstance(context).getAccountId()
                if (!sealAccountId.isNullOrBlank()) {
                    derivedKeys.backupMlKemKeyPair?.let { kp ->
                        runCatching { HardwareSplitShareCustodyManager.sealPqBackupIdentity(context, sealAccountId, kp) }
                    }
                    runCatching {
                        HardwareSplitShareCustodyManager.sealRecoveryEntropyFromMnemonic(
                            context = context,
                            accountId = sealAccountId,
                            mnemonicWords = cleanedWords
                        )
                    }
                }
                // Opportunistically sign local device continuity proof while master keypair is in RAM
                try {
                    val sessionManager = SessionManager.getInstance(context)
                    val accountId = localAccount?.accountId ?: sessionManager.getAccountId()
                    val deviceId = sessionManager.getDeviceId()
                    val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                    val ikDao = IdentityKeyDao(db)
                    val ikRecord = ikDao.getIdentityKeys()
                    if (!accountId.isNullOrBlank() && ikRecord != null && ikRecord.continuitySignature == null) {
                        val b64 = Base64.getEncoder()
                        val sigB64 = ContinuityAndGossipCodec.signDeviceContinuity(
                            accountId = accountId,
                            deviceId = deviceId,
                            identityKeyPublic = ikRecord.ed25519PublicKey,
                            kyberIdentityKeyPublic = ikRecord.kyberPublicKey,
                            mlDsaPrivateKey = mlDsaPriv,
                            mlDsaPublicKey = derivedKeys.mlDsaMasterKeyPair.publicKey,
                            pqcIdentityKeyPublic = ikRecord.mldsaPublicKey
                        )
                        ikDao.updateContinuitySignature(Base64.getDecoder().decode(sigB64))
                        sessionManager.setPendingContinuityUpload(true)
                        val attachRes = NetworkModule.execute(context) { api ->
                            api.attachContinuityProof(
                                deviceId = deviceId,
                                request = ContinuityProofRequest(
                                    deviceId = deviceId,
                                    identityKeyPublicBase64 = b64.encodeToString(ikRecord.ed25519PublicKey),
                                    kyberIdentityKeyPublicBase64 = b64.encodeToString(ikRecord.kyberPublicKey),
                                    continuitySignatureBase64 = sigB64,
                                    pqcIdentityKeyPublicBase64 = ikRecord.mldsaPublicKey?.let { b64.encodeToString(it) }
                                )
                            )
                        }
                        if (attachRes is NetworkResult.Success) {
                            sessionManager.setPendingContinuityUpload(false)
                        }
                    }
                } catch (_: Exception) {}
            }
            result
        } catch (e: Exception) {
            NetworkResult.Failure.NetworkError(e)
        } finally {
            seed?.let { SecureZeroizer.wipe(it) }
            mlDsaPriv?.let { SecureZeroizer.wipe(it) }
            curvePriv?.let { SecureZeroizer.wipe(it) }
            pqBackupPriv?.let { SecureZeroizer.wipe(it) }
        }
    }

    sealed class VaultPinSyncResult {
        data object NotConfigured : VaultPinSyncResult()
        data object Shredded : VaultPinSyncResult()
        data class Synced(val status: BackupVaultStatusResponse) : VaultPinSyncResult()
        data object DuressTriggered : VaultPinSyncResult()
        data class MismatchedOrFailed(val message: String) : VaultPinSyncResult()
    }

    /**
     * Rotates the Recovery Vault 6-digit PIN in lockstep with Chat Backup using the existing PIN
     * (via `/api/v1/backup/vault/recover`) so the user never has to re-enter 24 words.
     */
    suspend fun rotateBackupVaultPinIfConfigured(
        context: Context,
        currentPin6: String,
        newPin6: String
    ): VaultPinSyncResult = withContext(Dispatchers.Default) {
        val cleanCurrent = currentPin6.trim()
        val cleanNew = newPin6.trim()
        if (!cleanCurrent.matches(Regex("^[0-9]{6}$")) || !cleanNew.matches(Regex("^[0-9]{6}$"))) {
            return@withContext VaultPinSyncResult.MismatchedOrFailed("Recovery Vault PIN must be 6 digits.")
        }
        val statusRes = getBackupVaultStatus(context)
        val status = (statusRes as? NetworkResult.Success)?.data
            ?: return@withContext VaultPinSyncResult.NotConfigured
        if (!status.configured) return@withContext VaultPinSyncResult.NotConfigured
        if (status.shredded) return@withContext VaultPinSyncResult.Shredded

        val accountId = SessionManager.getInstance(context).getAccountId().orEmpty()
        if (accountId.isBlank()) {
            return@withContext VaultPinSyncResult.MismatchedOrFailed("Not authenticated.")
        }

        var seed: ByteArray? = null
        return@withContext try {
            val service = getService(context)
            seed = recoverVaultSeedWithEnclaveOprf(context, service, accountId, cleanCurrent)
            if (seed == null) {
                VaultPinSyncResult.DuressTriggered
            } else {
                when (val regRes = registerVaultWithDerivedSeed(context, accountId, seed, cleanNew)) {
                    is NetworkResult.Success -> VaultPinSyncResult.Synced(regRes.data)
                    is NetworkResult.Failure -> VaultPinSyncResult.MismatchedOrFailed(regRes.message)
                }
            }
        } catch (e: Exception) {
            VaultPinSyncResult.MismatchedOrFailed(
                e.message ?: "Recovery Vault uses a different PIN or could not be updated."
            )
        } finally {
            seed?.let { SecureZeroizer.wipe(it) }
        }
    }

    private suspend fun registerVaultWithDerivedSeed(
        context: Context,
        resolvedAccountId: String,
        seed: ByteArray,
        cleanPin: String
    ): NetworkResult<BackupVaultStatusResponse> {
        var oprfMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        return try {
            val request = if (resolvedAccountId.isNotBlank()) {
                val blinded = BackupEnclaveOprfClient.blindPin(BackupEnclaveOprfClient.SCOPE_VAULT, resolvedAccountId, cleanPin)
                val evalRes = NetworkModule.execute(context) { api ->
                    BackupEnclaveOprfClient.evaluateWithPqcEnvelope(
                        context = context,
                        service = api,
                        accountId = resolvedAccountId,
                        scope = BackupEnclaveOprfClient.SCOPE_VAULT,
                        purpose = "REGISTER",
                        blindedPointBase64 = blinded.blindedPointBase64
                    )
                }
                if (evalRes is NetworkResult.Failure) {
                    return evalRes
                }
                val evalBody = (evalRes as NetworkResult.Success).data
                oprfMaterial = BackupEnclaveOprfClient.unblindPinChallenge(blinded, evalBody.evaluatedPointBase64)
                val wrappedV2 = BackupVaultCrypto.wrapMasterSeedV2(seed, cleanPin, oprfMaterial.keyWrapSecret)
                RegisterBackupVaultRequest(
                    pin = null,
                    wrappedBackupKeyBase64 = wrappedV2.wrappedBackupKeyBase64,
                    backupSaltBase64 = wrappedV2.backupSaltBase64,
                    vaultAuthProofBase64 = oprfMaterial.authProofBase64,
                    registrationScalarTicket = evalBody.registrationScalarTicket
                )
            } else {
                val wrapped = BackupVaultCrypto.wrapMasterSeed(seed, cleanPin)
                RegisterBackupVaultRequest(
                    pin = cleanPin,
                    wrappedBackupKeyBase64 = wrapped.wrappedBackupKeyBase64,
                    backupSaltBase64 = wrapped.backupSaltBase64
                )
            }
            NetworkModule.execute(context) { api ->
                api.registerBackupVault(request)
            }
        } finally {
            oprfMaterial?.wipe()
        }
    }

    suspend fun shredBackupVault(
        context: Context,
        reason: String? = null
    ): NetworkResult<ShredBackupVaultResponse> {
        val cleanReason = reason?.trim()?.takeIf { it.isNotBlank() }
            ?: "User requested manual vault shredding"
        return NetworkModule.execute(context) { api ->
            api.shredBackupVault(reason = cleanReason)
        }
    }

    // =========================================================================
    // One-Click Magic Login & Tokenized Emergency Actions (GET Links)
    // =========================================================================

    suspend fun verifyMagicLoginToken(
        context: Context,
        rawTokenOrUrl: String
    ): NetworkResult<VerifyLoginOtpResponse> {
        val token = extractTokenFromUrlOrRaw(rawTokenOrUrl)
        if (token.isBlank()) {
            return NetworkResult.Failure.NetworkError(
                IllegalArgumentException("Magic login link or token is required.")
            )
        }
        return NetworkModule.execute(context) { api ->
            api.magicLogin(body = mapOf("token" to token))
        }
    }

    suspend fun executeEmergencyRevokeToken(
        context: Context,
        rawTokenOrUrl: String
    ): NetworkResult<EmergencyTokenActionResponse> {
        val token = extractTokenFromUrlOrRaw(rawTokenOrUrl)
        if (token.isBlank()) {
            return NetworkResult.Failure.NetworkError(
                IllegalArgumentException("Emergency revoke link or token is required.")
            )
        }
        return NetworkModule.execute(context) { api ->
            api.emergencyRevoke(body = mapOf("token" to token))
        }
    }

    suspend fun executeEmergencyPanicLockToken(
        context: Context,
        rawTokenOrUrl: String
    ): NetworkResult<EmergencyTokenActionResponse> {
        val token = extractTokenFromUrlOrRaw(rawTokenOrUrl)
        if (token.isBlank()) {
            return NetworkResult.Failure.NetworkError(
                IllegalArgumentException("Emergency panic lock link or token is required.")
            )
        }
        val result = NetworkModule.execute(context) { api ->
            api.emergencyPanicLockViaToken(body = mapOf("token" to token))
        }
        if (result is NetworkResult.Success) {
            withContext(Dispatchers.IO) {
                try {
                    PushNotificationCoordinator.onLogout(context)
                } catch (_: Throwable) {}
                clearLocalIdentityAndMediaState(context, wipePrekeys = false)
                val tokenMsg = result.data.message.takeIf { it.isNotBlank() }
                    ?: "Emergency Panic Lock activated on your account."
                SessionManager.getInstance(context).clearSessionDueToExpiration(
                    reason = tokenMsg,
                    isSimViolation = false,
                    cause = HardRevokeCause.PANIC_LOCK,
                    titleOverride = "Emergency Panic Lock Activated",
                    showNoticeDialog = true
                )
            }
        }
        return result
    }

    private suspend fun persistSyncedProfileLocally(
        context: Context,
        serverProfile: UserProfileResponse,
        updatedLocalChatPin: String? = null
    ) {
        SessionManager.getInstance(context).apply {
            saveDisplayName(serverProfile.displayName)
            serverProfile.maskedContact?.let { savePrimaryContact(it) }
            saveRecoveryEmail(serverProfile.maskedRecoveryEmail)
            serverProfile.deadManInactivityHours?.let { saveWatchdogHours(it) }
            savePrivacyDiscovery(
                phoneDiscoveryEnabled = serverProfile.phoneDiscoveryEnabled,
                chatPinSet = serverProfile.chatPinSet,
                chatPinRequired = serverProfile.chatPinRequired,
                qrInviteToken = serverProfile.qrInviteToken,
                qrAutoExpireHours = serverProfile.qrAutoExpireHours,
                qrExpiresAt = serverProfile.qrExpiresAt,
                localChatPinPreview = updatedLocalChatPin,
                clearPinPreview = !serverProfile.chatPinSet
            )
        }
        withContext(Dispatchers.IO) {
            try {
                val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                val dao = AccountDao(db)
                if (dao.getAccount() != null) {
                    dao.updateProfile(
                        accountId = serverProfile.accountId,
                        displayName = serverProfile.displayName,
                        recoveryEmail = serverProfile.maskedRecoveryEmail
                    )
                } else {
                    dao.saveAccount(
                        AccountRecord(
                            accountId = serverProfile.accountId,
                            username = serverProfile.username,
                            displayName = serverProfile.displayName,
                            recoveryEmail = serverProfile.maskedRecoveryEmail,
                            masterRecoveryPublicKey = ByteArray(0),
                            argon2PinSalt = ByteArray(0),
                            createdAt = System.currentTimeMillis(),
                            isPanicLocked = false
                        )
                    )
                }
            } catch (_: Throwable) {}
        }
    }

    private suspend fun ensureLocalAccountAndDeviceKeys(
        context: Context,
        service: IdentityApiService,
        session: AuthSessionResponse,
        profile: UserProfileResponse?
    ) {
        purgeLocalDataIfAccountChanged(context, session.accountId)

        val freshDb = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val hasIdentityKeys = try {
            IdentityKeyDao(freshDb).getIdentityKeys() != null
        } catch (_: Throwable) {
            false
        }

        if (!hasIdentityKeys) {
            val freshCurveKp = Curve25519Engine.generateEd25519KeyPair()
            persistRecoveredDeviceAndInitPrekeys(
                context = context,
                service = service,
                session = session,
                displayName = profile?.displayName ?: session.username,
                recoveryEmail = profile?.maskedRecoveryEmail,
                curveIdentityKeyPair = freshCurveKp,
                masterPublicKey = ByteArray(0),
                argon2Salt = ByteArray(0),
                uploadInitPrekeys = true
            )
            return
        }

        val hasAccountRow = try {
            AccountDao(freshDb).getAccount() != null
        } catch (_: Throwable) {
            false
        }
        if (!hasAccountRow) {
            AccountDao(freshDb).saveAccount(
                AccountRecord(
                    accountId = session.accountId,
                    username = session.username,
                    displayName = profile?.displayName ?: session.username,
                    recoveryEmail = profile?.maskedRecoveryEmail,
                    masterRecoveryPublicKey = ByteArray(0),
                    argon2PinSalt = ByteArray(0),
                    createdAt = System.currentTimeMillis(),
                    isPanicLocked = false
                )
            )
        }
    }

    // =========================================================================
    // Account Recovery: Phone/Email OTP & Sovereign Triple-Lock Recovery
    // =========================================================================

    suspend fun initiateOtpRecovery(
        context: Context,
        contactOrIdentifier: String,
        accountId: String? = null
    ): Result<RecoveryInitiateResponse> = withContext(Dispatchers.IO) {
        try {
            if (!NetworkModule.getNetworkMonitor(context).isCurrentlyOnline()) {
                return@withContext Result.failure(Exception("No internet connection. Please check your network and try again."))
            }

            val service = getService(context)
            val cleanedContact = contactOrIdentifier.trim()
            val cleanedAccountId = accountId?.trim()?.takeIf { it.isNotBlank() }

            val (powChallengeId, powNonce) = try {
                val powRes = service.requestPowChallenge(difficulty = 4)
                if (powRes.isSuccessful && powRes.body() != null) {
                    val pow = powRes.body()!!
                    val solution = HashcashSolver.solve(
                        challengeId = pow.challengeId,
                        challenge = pow.challenge,
                        requiredPrefix = pow.prefix
                    )
                    solution.challengeId to solution.nonce
                } else {
                    null to null
                }
            } catch (_: Exception) {
                null to null
            }

            val request = RecoveryInitiateRequest(
                contact = cleanedContact.takeIf { it.isNotBlank() },
                phone = cleanedContact.takeIf { it.isNotBlank() && !it.contains("@") },
                email = cleanedContact.takeIf { it.contains("@") },
                identifier = cleanedContact.ifBlank { cleanedAccountId },
                accountId = cleanedAccountId
            )

            val response = service.initiateRecovery(
                powChallengeId = powChallengeId,
                powNonce = powNonce,
                request = request
            )

            if (response.isSuccessful && response.body() != null) {
                Result.success(response.body()!!)
            } else {
                Result.failure(extractRepositoryErrorException(response, "Unable to initiate account recovery"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun verifyOtpRecovery(
        context: Context,
        challengeId: String,
        otp: String
    ): Result<OtpRecoveryVerifyOutcome> = withContext(Dispatchers.IO) {
        try {
            if (!NetworkModule.getNetworkMonitor(context).isCurrentlyOnline()) {
                return@withContext Result.failure(Exception("No internet connection. Please check your network and try again."))
            }

            val service = getService(context)
            val response = service.verifyRecovery(
                RecoveryVerifyRequest(
                    challengeId = challengeId.trim(),
                    otp = otp.trim()
                )
            )

            if (!response.isSuccessful || response.body() == null) {
                return@withContext Result.failure(
                    extractRepositoryErrorException(response, "Verification code is invalid or expired")
                )
            }

            val session = response.body()!!
            SessionManager.getInstance(context).saveSession(session)

            var profileResult = syncProfileWithServer(context)
            var profile = (profileResult as? NetworkResult.Success)?.data
            if (session.accountStatus.equals("DEACTIVATED", ignoreCase = true) ||
                profile?.status.equals("DEACTIVATED", ignoreCase = true)
            ) {
                when (val reactivateRes = reactivateAccount(context)) {
                    is NetworkResult.Success -> {
                        profile = reactivateRes.data
                    }
                    is NetworkResult.Failure -> {
                        SessionManager.getInstance(context).clearSession()
                        return@withContext Result.failure(Exception(reactivateRes.message))
                    }
                }
            }

            // Check whether user has an active 6-digit Backup Key Vault to unwrap their original Sovereign keys
            val hasBackupVault = try {
                val vaultRes = service.getBackupVaultStatus()
                val body = if (vaultRes.isSuccessful) vaultRes.body() else null
                body != null && body.configured && !body.shredded
            } catch (_: Exception) {
                false
            }

            if (!hasBackupVault) {
                // Enroll fresh Curve25519 + ML-KEM-1024 device keys for this recovered device
                val recoveryCurveKp = Curve25519Engine.generateEd25519KeyPair()
                persistRecoveredDeviceAndInitPrekeys(
                    context = context,
                    service = service,
                    session = session,
                    displayName = profile?.displayName ?: session.username,
                    recoveryEmail = profile?.maskedRecoveryEmail,
                    curveIdentityKeyPair = recoveryCurveKp,
                    masterPublicKey = ByteArray(0),
                    argon2Salt = ByteArray(0),
                    uploadInitPrekeys = true
                )
            }
            runCatching { enrollQuickReauthIfEligible(context) }

            Result.success(OtpRecoveryVerifyOutcome(session = session, hasBackupVault = hasBackupVault))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun unlockBackupVaultAfterRecovery(
        context: Context,
        sixDigitPin: String
    ): Result<Unit> = withContext(Dispatchers.Default) {
        var unwrappedSeed: ByteArray? = null
        var pqBackupPriv: ByteArray? = null
        try {
            val service = getService(context)
            val sessionManager = SessionManager.getInstance(context)
            val accountId = sessionManager.getAccountId()
                ?: return@withContext Result.failure(IllegalStateException("Recovery session expired. Please verify OTP again."))
            val username = sessionManager.getUsername() ?: accountId

            val outcome = recoverVaultSeedWithEnclaveOprf(context, service, accountId, sixDigitPin.trim())
                ?: return@withContext run {
                    sessionManager.clearSavedAccountSummary()
                    QuickAuthKeyManager.clearAll(context)
                    DuressSecurityManager.populateDecoyAfterRemoteDuress(context)
                    Result.success(Unit)
                }
            unwrappedSeed = outcome
            val sovereignKeys = SovereignKeyDeriver.deriveAll(unwrappedSeed)
            pqBackupPriv = sovereignKeys.backupMlKemKeyPair?.privateKey

            val profile = (syncProfileWithServer(context) as? NetworkResult.Success)?.data
            val recoveredSession = AuthSessionResponse(
                sessionId = sessionManager.getSessionId() ?: "",
                accountId = accountId,
                username = username,
                deviceType = "ANDROID",
                accessToken = sessionManager.getAccessToken() ?: "",
                tokenType = "Bearer",
                refreshToken = sessionManager.getRefreshToken() ?: "",
                expiresAt = sessionManager.getExpiresAt() ?: ""
            )

            persistRecoveredDeviceAndInitPrekeys(
                context = context,
                service = service,
                session = recoveredSession,
                displayName = profile?.displayName ?: username,
                recoveryEmail = profile?.maskedRecoveryEmail,
                curveIdentityKeyPair = sovereignKeys.curve25519IdentityKeyPair,
                masterPublicKey = sovereignKeys.mlDsaMasterKeyPair.publicKey,
                argon2Salt = sovereignKeys.argon2Salt,
                masterKeyPair = sovereignKeys.mlDsaMasterKeyPair,
                uploadInitPrekeys = true
            )
            sovereignKeys.backupMlKemKeyPair?.let { kp ->
                runCatching { HardwareSplitShareCustodyManager.sealPqBackupIdentity(context, accountId, kp) }
            }
            runCatching { enrollQuickReauthIfEligible(context) }

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            unwrappedSeed?.let { SecureZeroizer.wipe(it) }
            pqBackupPriv?.let { SecureZeroizer.wipe(it) }
        }
    }

    /**
     * Authorizes the currently active device keys under the account's ML-DSA-44 master recovery key
     * using either 24-word mnemonic or 6-digit Backup Vault PIN, publishing a signed continuity proof
     * so peers seamlessly preserve verification instead of triggering a Trust Reset warning.
     */
    suspend fun authorizeDeviceContinuity(
        context: Context,
        mnemonicWords: List<String>? = null,
        backupVaultPin: String? = null
    ): Result<Unit> = withContext(Dispatchers.Default) {
        var seed: ByteArray? = null
        var mlDsaPriv: ByteArray? = null
        var pqBackupPriv: ByteArray? = null
        try {
            val service = getService(context)
            val sessionManager = SessionManager.getInstance(context)
            val accountId = sessionManager.getAccountId()
                ?: return@withContext Result.failure(IllegalStateException("Not authenticated."))
            val deviceId = sessionManager.getDeviceId()

            seed = when {
                !mnemonicWords.isNullOrEmpty() -> {
                    val cleaned = mnemonicWords.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                    if (cleaned.size != 24) {
                        return@withContext Result.failure(IllegalArgumentException("Enter all 24 recovery words."))
                    }
                    Bip39Mnemonic.toSeed(cleaned)
                }
                !backupVaultPin.isNullOrBlank() -> {
                    recoverVaultSeedWithEnclaveOprf(context, service, accountId, backupVaultPin.trim())
                        ?: return@withContext Result.failure(IllegalStateException("Backup vault decoy triggered."))
                }
                else -> return@withContext Result.failure(IllegalArgumentException("Provide 24 words or Backup Vault PIN."))
            }

            val derived = SovereignKeyDeriver.deriveAll(seed)
            mlDsaPriv = derived.mlDsaMasterKeyPair.privateKey
            pqBackupPriv = derived.backupMlKemKeyPair?.privateKey
            derived.backupMlKemKeyPair?.let { kp ->
                runCatching { HardwareSplitShareCustodyManager.sealPqBackupIdentity(context, accountId, kp) }
            }

            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val ikDao = IdentityKeyDao(db)
            val ikRecord = ikDao.getIdentityKeys()
                ?: return@withContext Result.failure(IllegalStateException("Local device identity keys not initialized."))

            val b64 = Base64.getEncoder()
            val continuitySigB64 = ContinuityAndGossipCodec.signDeviceContinuity(
                accountId = accountId,
                deviceId = deviceId,
                identityKeyPublic = ikRecord.ed25519PublicKey,
                kyberIdentityKeyPublic = ikRecord.kyberPublicKey,
                mlDsaPrivateKey = mlDsaPriv,
                mlDsaPublicKey = derived.mlDsaMasterKeyPair.publicKey,
                pqcIdentityKeyPublic = ikRecord.mldsaPublicKey
            )
            ikDao.updateContinuitySignature(Base64.getDecoder().decode(continuitySigB64))
            sessionManager.setPendingContinuityUpload(true)

            val attachRes = service.attachContinuityProof(
                deviceId = deviceId,
                request = ContinuityProofRequest(
                    deviceId = deviceId,
                    identityKeyPublicBase64 = b64.encodeToString(ikRecord.ed25519PublicKey),
                    kyberIdentityKeyPublicBase64 = b64.encodeToString(ikRecord.kyberPublicKey),
                    continuitySignatureBase64 = continuitySigB64,
                    pqcIdentityKeyPublicBase64 = ikRecord.mldsaPublicKey?.let { b64.encodeToString(it) }
                )
            )
            if (!attachRes.isSuccessful) {
                return@withContext Result.failure(
                    Exception(extractHttpErrorMessage(attachRes, "Failed to verify continuity proof with server"))
                )
            }

            sessionManager.setPendingContinuityUpload(false)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            seed?.let { SecureZeroizer.wipe(it) }
            mlDsaPriv?.let { SecureZeroizer.wipe(it) }
            pqBackupPriv?.let { SecureZeroizer.wipe(it) }
        }
    }

    /**
     * Evaluates Enclave OPRF challenge (`v2` non-bruteforceable vault) or falls back cleanly to `v1`
     * legacy PIN recovery, returning `null` when Duress PIN decoy mode was triggered.
     */
    private suspend fun recoverVaultSeedWithEnclaveOprf(
        context: Context,
        service: IdentityApiService,
        accountId: String,
        rawPin: String
    ): ByteArray? {
        val cleanPin = rawPin.trim()
        val blindedVault = BackupEnclaveOprfClient.blindPin(BackupEnclaveOprfClient.SCOPE_VAULT, accountId, cleanPin)
        val blindedDuress = BackupEnclaveOprfClient.blindPin(BackupEnclaveOprfClient.SCOPE_DURESS, accountId, cleanPin)

        val evalRes = BackupEnclaveOprfClient.evaluateWithPqcEnvelope(
            context = context,
            service = service,
            accountId = accountId,
            scope = BackupEnclaveOprfClient.SCOPE_VAULT,
            purpose = "RECOVER",
            blindedPointBase64 = blindedVault.blindedPointBase64,
            duressBlindedPointBase64 = blindedDuress.blindedPointBase64
        )
        if (!evalRes.isSuccessful || evalRes.body() == null) {
            throw Exception(extractHttpErrorMessage(evalRes, "Unable to unlock Backup Key Vault"))
        }
        val evalBody = evalRes.body()!!
        var oprfMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null
        var duressMaterial: BackupEnclaveOprfClient.OprfDerivedMaterials? = null

        return try {
            val recoverRequest = if (evalBody.oprfVersion >= 2 && evalBody.evaluatedPointBase64.isNotBlank()) {
                oprfMaterial = BackupEnclaveOprfClient.unblindPinChallenge(blindedVault, evalBody.evaluatedPointBase64)
                val duressProof = evalBody.duressEvaluatedPointBase64
                    ?.takeIf { it.isNotBlank() }
                    ?.let { evalPt ->
                        BackupEnclaveOprfClient.unblindPinChallenge(blindedDuress, evalPt)
                            .also { duressMaterial = it }
                            .authProofBase64
                    }
                RecoverBackupVaultRequest(
                    pin = null,
                    challengeId = evalBody.challengeId,
                    vaultAuthProofBase64 = oprfMaterial!!.authProofBase64,
                    duressAuthProofBase64 = duressProof
                )
            } else {
                RecoverBackupVaultRequest(pin = cleanPin)
            }

            val recoverRes = service.recoverBackupVault(recoverRequest)
            if (!recoverRes.isSuccessful || recoverRes.body() == null) {
                throw Exception(extractHttpErrorMessage(recoverRes, "Incorrect 6-digit Backup Vault PIN"))
            }
            val body = recoverRes.body()!!
            if (body.status == "DECOY_EMPTY") {
                return null
            }
            val wrapped = body.wrappedBackupKeyBase64
            val salt = body.backupSaltBase64
            if (wrapped.isNullOrBlank() || salt.isNullOrBlank()) {
                throw Exception(body.message.ifBlank { "Backup vault payload is empty." })
            }
            if (oprfMaterial != null) {
                BackupVaultCrypto.unwrapMasterSeedV2(wrapped, salt, cleanPin, oprfMaterial!!.keyWrapSecret)
            } else {
                BackupVaultCrypto.unwrapMasterSeed(wrapped, salt, cleanPin)
            }
        } finally {
            oprfMaterial?.wipe()
            duressMaterial?.wipe()
        }
    }

    suspend fun recoverWithSovereignTripleLock(
        context: Context,
        accountIdInput: String,
        mnemonicWords: List<String>,
        sovereignPin: String
    ): Result<AuthSessionResponse> = withContext(Dispatchers.Default) {
        var seed: ByteArray? = null
        var mlDsaPriv: ByteArray? = null
        var pqBackupPriv: ByteArray? = null
        try {
            if (!NetworkModule.getNetworkMonitor(context).isCurrentlyOnline()) {
                return@withContext Result.failure(Exception("No internet connection. Please check your network and try again."))
            }

            val service = getService(context)
            val sessionManager = SessionManager.getInstance(context)
            val deviceId = sessionManager.getDeviceId()
            val trimmedInput = accountIdInput.trim()
            val strippedUpper = trimmedInput.uppercase().removePrefix("AC-").removePrefix("AC ").trim()
            val looksLikeAccountId = strippedUpper.replace("-", "").matches(Regex("^[A-HJ-NP-Z2-9]{12}$"))
            val requestIdentifier = if (looksLikeAccountId) strippedUpper else trimmedInput

            val chalRes = service.requestSovereignChallenge(SovereignChallengeRequest(identifier = requestIdentifier))
            if (!chalRes.isSuccessful || chalRes.body() == null) {
                return@withContext Result.failure(
                    extractRepositoryErrorException(chalRes, "Unable to initiate recovery challenge")
                )
            }
            val challenge = chalRes.body()!!
            val canonicalAccountId = challenge.accountId?.trim()?.takeIf { it.isNotBlank() } ?: requestIdentifier

            seed = Bip39Mnemonic.toSeed(mnemonicWords.map { it.trim().lowercase() })
            val sovereignKeys = SovereignKeyDeriver.deriveAll(seed)
            mlDsaPriv = sovereignKeys.mlDsaMasterKeyPair.privateKey
            pqBackupPriv = sovereignKeys.backupMlKemKeyPair?.privateKey

            val kyberIdentityKp = MlKemEngine.generateKeyPair()
            val spkId = ((System.currentTimeMillis() / 1000L) % 100_000L).toInt().coerceAtLeast(2)
            val prekeyBundle = PrekeyBundleGenerator.generateInitialBundle(
                identityKeyPair = sovereignKeys.curve25519IdentityKeyPair,
                kyberIdentityKeyPair = kyberIdentityKp,
                signedPrekeyId = spkId,
                otpkCount = 100
            )
            val b64Bundle = PrekeyBundleGenerator.toBase64Bundle(prekeyBundle)
            val networkPrekeys = PrekeyBundleGenerator.toNetworkPrekeys(prekeyBundle)

            val hasCanonicalAccountId =
                canonicalAccountId.matches(Regex("^[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$"))
            val signedPayload = "${canonicalAccountId}:${challenge.challengeNonce}"
            val sigBytes = MlDsaEngine.sign(
                message = signedPayload.toByteArray(Charsets.UTF_8),
                privateKeyBytes = mlDsaPriv,
                publicKeyBytes = sovereignKeys.mlDsaMasterKeyPair.publicKey
            )
            // When challenge.accountId was intentionally redacted (phone lookup), defer device continuity proof
            // until authenticateSovereign returns session.accountId so verification binds to the real Account ID.
            val continuitySigB64 = if (hasCanonicalAccountId) {
                ContinuityAndGossipCodec.signDeviceContinuity(
                    accountId = canonicalAccountId,
                    deviceId = deviceId,
                    identityKeyPublic = sovereignKeys.curve25519IdentityKeyPair.publicKey,
                    kyberIdentityKeyPublic = kyberIdentityKp.publicKey,
                    mlDsaPrivateKey = mlDsaPriv,
                    mlDsaPublicKey = sovereignKeys.mlDsaMasterKeyPair.publicKey,
                    pqcIdentityKeyPublic = prekeyBundle.pqcIdentityKeyPair.publicKey
                )
            } else {
                null
            }
            val b64 = Base64.getEncoder()
            val simSnapshot = SimBindingManager.getSnapshot(context, forceRefresh = true)
            val recoveryChallengeBytes = app.platform.client.core.crypto.attestation.StrongBoxAttestor
                .decodeHexNonceOrNull(challenge.challengeNonce)
            if (!app.platform.client.core.network.NetworkEnvironmentConfig.isDebugBuild && recoveryChallengeBytes == null) {
                return@withContext Result.failure(
                    SecurityException("Malformed ephemeral recovery challengeNonce received from server.")
                )
            }
            val attestationBundle = app.platform.client.core.crypto.attestation.StrongBoxAttestor
                .collectPostSignupAttestation(
                    context = context,
                    bindingMaterial = deviceId,
                    fallbackIntegrityMaterial = "recovery:$canonicalAccountId:$deviceId",
                    serverNonce = challenge.challengeNonce,
                    explicitChallengeBytes = recoveryChallengeBytes
                        ?: challenge.challengeNonce.trim().toByteArray(Charsets.UTF_8)
                )

            val recoverRes = service.authenticateSovereign(
                SovereignRecoveryRequest(
                    identifier = canonicalAccountId,
                    recoveryPin = sovereignPin.trim(),
                    challengeId = challenge.challengeId,
                    pqcSignature = b64.encodeToString(sigBytes),
                    challengeNonce = challenge.challengeNonce,
                    deviceName = "${Build.MANUFACTURER} ${Build.MODEL}",
                    deviceFingerprint = deviceId,
                    newDeviceIdentityKeyPublic = b64Bundle.identityKeyPublic,
                    newDeviceKyberIdentityKeyPublic = b64Bundle.kyberIdentityKeyPublic,
                    newDeviceSignedPrekeyPublic = b64Bundle.signedPrekeyPublic,
                    newDeviceSignedPrekeySignature = b64Bundle.signedPrekeySignature,
                    newDeviceSignedPrekeyId = spkId.toLong(),
                    newDeviceKyberSignedPrekeyPublic = b64Bundle.kyberSignedPrekeyPublic,
                    newDeviceKyberSignedPrekeySignature = b64Bundle.kyberSignedPrekeySignature,
                    newDeviceOneTimePrekeys = networkPrekeys,
                    hardwareAttestationStatement = attestationBundle.attestationStatementCsv,
                    newDeviceContinuitySignature = continuitySigB64,
                    newDevicePqcIdentityKeyPublic = b64Bundle.pqcIdentityKeyPublic,
                    newDeviceSignedPrekeyPqcSignature = b64Bundle.signedPrekeyPqcSignature,
                    newDeviceKyberSignedPrekeyPqcSignature = b64Bundle.kyberSignedPrekeyPqcSignature,
                    simBinding = simSnapshot.toApiPayload(),
                    playIntegrityToken = attestationBundle.playIntegrityToken
                )
            )

            if (!recoverRes.isSuccessful || recoverRes.body() == null) {
                return@withContext Result.failure(
                    extractRepositoryErrorException(recoverRes, "Account recovery verification failed")
                )
            }

            val session = recoverRes.body()!!
            sessionManager.saveSession(session)
            SimBindingManager.pinCurrentSimLocally(context, session.accountId, simSnapshot)
            SimBindingManager.clearSwapAlertAfterRebind()

            var profile = (syncProfileWithServer(context) as? NetworkResult.Success)?.data
            if (session.accountStatus.equals("DEACTIVATED", ignoreCase = true) ||
                profile?.status.equals("DEACTIVATED", ignoreCase = true)
            ) {
                when (val reactivateRes = reactivateAccount(context)) {
                    is NetworkResult.Success -> profile = reactivateRes.data
                    is NetworkResult.Failure -> {
                        sessionManager.clearSession()
                        return@withContext Result.failure(Exception(reactivateRes.message))
                    }
                }
            }
            persistRecoveredDeviceAndInitPrekeys(
                context = context,
                service = service,
                session = session,
                displayName = profile?.displayName ?: session.username,
                recoveryEmail = profile?.maskedRecoveryEmail,
                curveIdentityKeyPair = sovereignKeys.curve25519IdentityKeyPair,
                masterPublicKey = sovereignKeys.mlDsaMasterKeyPair.publicKey,
                argon2Salt = sovereignKeys.argon2Salt,
                preGeneratedKyberIdentity = kyberIdentityKp,
                preGeneratedBundle = prekeyBundle,
                masterKeyPair = sovereignKeys.mlDsaMasterKeyPair,
                uploadInitPrekeys = false,
                attachDeferredContinuityProof = !hasCanonicalAccountId
            )
            sovereignKeys.backupMlKemKeyPair?.let { kp ->
                runCatching { HardwareSplitShareCustodyManager.sealPqBackupIdentity(context, session.accountId, kp) }
            }
            runCatching {
                HardwareSplitShareCustodyManager.sealRecoveryEntropyFromMnemonic(
                    context = context,
                    accountId = session.accountId,
                    mnemonicWords = mnemonicWords
                )
            }
            runCatching { enrollQuickReauthIfEligible(context) }

            Result.success(session)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            seed?.let { SecureZeroizer.wipe(it) }
            mlDsaPriv?.let { SecureZeroizer.wipe(it) }
            pqBackupPriv?.let { SecureZeroizer.wipe(it) }
        }
    }

    private suspend fun persistRecoveredDeviceAndInitPrekeys(
        context: Context,
        service: IdentityApiService,
        session: AuthSessionResponse,
        displayName: String,
        recoveryEmail: String?,
        curveIdentityKeyPair: Curve25519Engine.KeyPair,
        masterPublicKey: ByteArray,
        argon2Salt: ByteArray,
        preGeneratedKyberIdentity: MlKemEngine.KeyPair? = null,
        preGeneratedBundle: PrekeyBundleGenerator.PrekeyBundle? = null,
        masterKeyPair: MlDsaEngine.KeyPair? = null,
        uploadInitPrekeys: Boolean,
        attachDeferredContinuityProof: Boolean = false
    ) {
        val kyberIk = preGeneratedKyberIdentity ?: MlKemEngine.generateKeyPair()
        val spkId = ((System.currentTimeMillis() / 1000L) % 100_000L).toInt().coerceAtLeast(2)
        val bundle = preGeneratedBundle ?: PrekeyBundleGenerator.generateInitialBundle(
            identityKeyPair = curveIdentityKeyPair,
            kyberIdentityKeyPair = kyberIk,
            signedPrekeyId = spkId,
            otpkCount = 100
        )

        val deviceId = SessionManager.getInstance(context).getDeviceId()
        val continuitySigB64 = masterKeyPair?.let { kp ->
            try {
                ContinuityAndGossipCodec.signDeviceContinuity(
                    accountId = session.accountId,
                    deviceId = deviceId,
                    identityKeyPublic = curveIdentityKeyPair.publicKey,
                    kyberIdentityKeyPublic = kyberIk.publicKey,
                    mlDsaPrivateKey = kp.privateKey,
                    mlDsaPublicKey = kp.publicKey,
                    pqcIdentityKeyPublic = bundle.pqcIdentityKeyPair.publicKey
                )
            } catch (_: Exception) {
                null
            }
        }
        val continuitySigBytes = continuitySigB64?.let {
            try { Base64.getDecoder().decode(it) } catch (_: Exception) { null }
        }

        if (uploadInitPrekeys) {
            val b64Bundle = PrekeyBundleGenerator.toBase64Bundle(bundle)
            val initRes = service.initializeDeviceKeys(
                PrekeyInitRequest(
                    identityKeyPublicBase64 = b64Bundle.identityKeyPublic,
                    kyberIdentityKeyPublicBase64 = b64Bundle.kyberIdentityKeyPublic,
                    signedPrekeyId = bundle.signedPrekeyId,
                    signedPrekeyPublicBase64 = b64Bundle.signedPrekeyPublic,
                    signedPrekeySignatureBase64 = b64Bundle.signedPrekeySignature,
                    kyberSignedPrekeyPublicBase64 = b64Bundle.kyberSignedPrekeyPublic,
                    kyberSignedPrekeySignatureBase64 = b64Bundle.kyberSignedPrekeySignature,
                    oneTimePrekeys = PrekeyBundleGenerator.toNetworkPrekeys(bundle),
                    continuitySignatureBase64 = continuitySigB64,
                    pqcIdentityKeyPublicBase64 = b64Bundle.pqcIdentityKeyPublic,
                    signedPrekeyPqcSignatureBase64 = b64Bundle.signedPrekeyPqcSignature,
                    kyberSignedPrekeyPqcSignatureBase64 = b64Bundle.kyberSignedPrekeyPqcSignature
                )
            )
            if (!initRes.isSuccessful) {
                throw IllegalStateException(
                    extractHttpErrorMessage(initRes, "Failed to enroll device encryption keys after recovery")
                )
            }
        } else if (attachDeferredContinuityProof && continuitySigB64 != null) {
            val b64Bundle = PrekeyBundleGenerator.toBase64Bundle(bundle)
            SessionManager.getInstance(context).setPendingContinuityUpload(true)
            val attachRes = runCatching {
                NetworkModule.execute(context) { api ->
                    api.attachContinuityProof(
                        deviceId = deviceId,
                        request = ContinuityProofRequest(
                            deviceId = deviceId,
                            identityKeyPublicBase64 = b64Bundle.identityKeyPublic,
                            kyberIdentityKeyPublicBase64 = b64Bundle.kyberIdentityKeyPublic,
                            continuitySignatureBase64 = continuitySigB64,
                            pqcIdentityKeyPublicBase64 = b64Bundle.pqcIdentityKeyPublic
                        )
                    )
                }
            }.getOrNull()
            if (attachRes is NetworkResult.Success) {
                SessionManager.getInstance(context).setPendingContinuityUpload(false)
            }
        }

        purgeLocalDataIfAccountChanged(context, session.accountId)
        val now = System.currentTimeMillis()
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        AccountDao(db).saveAccount(
            AccountRecord(
                accountId = session.accountId,
                username = session.username,
                displayName = displayName,
                recoveryEmail = recoveryEmail,
                masterRecoveryPublicKey = masterPublicKey,
                argon2PinSalt = argon2Salt,
                createdAt = now,
                isPanicLocked = false
            )
        )
        IdentityKeyDao(db).saveIdentityKeys(
            IdentityKeyRecord(
                ed25519PublicKey = curveIdentityKeyPair.publicKey,
                ed25519PrivateKey = curveIdentityKeyPair.privateKey,
                kyberPublicKey = kyberIk.publicKey,
                kyberPrivateKey = kyberIk.privateKey,
                createdAt = now,
                continuitySignature = continuitySigBytes,
                mldsaPublicKey = bundle.pqcIdentityKeyPair.publicKey,
                mldsaPrivateKey = bundle.pqcIdentityKeyPair.privateKey
            )
        )
        SessionManager.getInstance(context).setPendingContinuityUpload(
            continuitySigBytes != null && !uploadInitPrekeys
        )

        val records = mutableListOf<PrekeyRecord>()
        records.add(
            PrekeyRecord(
                keyId = bundle.signedPrekeyId,
                keyType = "SIGNED_PREKEY",
                curve25519PublicKey = bundle.signedPrekeyPair.publicKey,
                curve25519PrivateKey = bundle.signedPrekeyPair.privateKey,
                kyberPublicKey = ByteArray(0),
                kyberPrivateKey = ByteArray(0),
                signature = bundle.signedPrekeySignature,
                isConsumed = false,
                createdAt = now,
                pqcSignature = bundle.signedPrekeyPqcSignature
            )
        )
        records.add(
            PrekeyRecord(
                keyId = bundle.signedPrekeyId,
                keyType = "KYBER_SIGNED_PREKEY",
                curve25519PublicKey = ByteArray(0),
                curve25519PrivateKey = ByteArray(0),
                kyberPublicKey = bundle.kyberSignedPrekeyPair.publicKey,
                kyberPrivateKey = bundle.kyberSignedPrekeyPair.privateKey,
                signature = bundle.kyberSignedPrekeySignature,
                isConsumed = false,
                createdAt = now,
                pqcSignature = bundle.kyberSignedPrekeyPqcSignature
            )
        )
        bundle.oneTimePrekeys.forEach { otpk ->
            records.add(
                PrekeyRecord(
                    keyId = otpk.id,
                    keyType = "OTPK",
                    curve25519PublicKey = otpk.curve25519KeyPair.publicKey,
                    curve25519PrivateKey = otpk.curve25519KeyPair.privateKey,
                    kyberPublicKey = otpk.kyberKeyPair.publicKey,
                    kyberPrivateKey = otpk.kyberKeyPair.privateKey,
                    signature = null,
                    isConsumed = false,
                    createdAt = now
                )
            )
        }
        PrekeyDao(db).savePrekeys(records)
    }
}
