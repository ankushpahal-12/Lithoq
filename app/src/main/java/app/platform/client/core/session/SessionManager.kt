package app.platform.client.core.session

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import app.platform.client.core.crypto.vault.BackupEnclaveOprfClient
import app.platform.client.core.network.api.AuthSessionResponse
import app.platform.client.core.network.dpop.DPoPProofSigner
import app.platform.client.core.network.interceptor.AuthTokenInterceptor
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

enum class ClientSessionState {
    ACTIVE,
    SOFT_LOCKED,
    HARD_REVOKED
}

enum class SoftLockReason {
    SIM_SETTLING,
    APP_LOCK,
    STRONGBOX_AUTH_REQUIRED
}

enum class HardRevokeCause {
    REFRESH_REJECTED,
    SIM_SWAP_OR_EJECTED,
    USER_LOGOUT,
    PANIC_LOCK,
    REMOTE_REVOCATION
}

data class PrivacyDiscoverySnapshot(
    val phoneDiscoveryEnabled: Boolean = false,
    val chatPinSet: Boolean = false,
    val chatPinRequired: Boolean = true,
    val qrInviteToken: String? = null,
    val qrAutoExpireHours: Int = 0,
    val qrExpiresAt: String? = null,
    val localChatPinPreview: String? = null
)

/**
 * Non-secret saved-account card metadata preserved across explicit manual logout only.
 * Never holds PINs, recovery phrases, bearer tokens, or refresh tokens.
 */
data class SavedAccountSummary(
    val accountId: String,
    val username: String,
    val quickReauthEnrolled: Boolean = false,
    val savedAtMs: Long = 0L
)

data class SessionExpiredSignal(
    val reason: String,
    val isSimViolation: Boolean = false,
    val cause: HardRevokeCause = HardRevokeCause.REFRESH_REJECTED,
    val titleOverride: String? = null,
    val showNoticeDialog: Boolean = true
)

/**
 * Silicon Hardware-Secured Session & Identity Credentials Manager.
 *
 * Implements AuthTokenInterceptor.TokenProvider:
 * 1. Backed by AndroidX EncryptedSharedPreferences (AES-256-GCM + MasterKey).
 * 2. Manages persistent hardware deviceId (UUIDv4) required by MobilePlatformGuardFilter.
 * 3. Handles access token retrieval, refresh token storage, and session invalidation.
 */
class SessionManager private constructor(
    private val context: Context
) : AuthTokenInterceptor.TokenProvider {

    companion object {
        private const val PREFS_FILE = "lithoq_sovereign_session"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_ACCOUNT_ID = "account_id"
        private const val KEY_USERNAME = "username"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_SESSION_ID = "session_id"
        private const val LEGACY_KEY_RECOVERY_PIN = "recovery_pin"
        private const val KEY_EXPIRES_AT = "expires_at"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_PRIMARY_CONTACT = "primary_contact"
        private const val KEY_RECOVERY_EMAIL = "recovery_email"
        private const val KEY_WATCHDOG_HOURS = "watchdog_hours"
        private const val KEY_REACTIVATED_NOTICE = "reactivated_notice"
        private const val KEY_PENDING_CONTINUITY_UPLOAD = "pending_continuity_upload"
        private const val KEY_PENDING_SERVER_REVOKE_REFRESH = "pending_server_revoke_refresh"
        private const val KEY_SIM_LOGOUT_NOTICE_TITLE = "sim_logout_notice_title"
        private const val KEY_SIM_LOGOUT_NOTICE_MSG = "sim_logout_notice_msg"
        private const val KEY_LOGGED_OUT_BY_SIM_VIOLATION = "logged_out_by_sim_violation"
        private const val KEY_PHONE_DISCOVERY_ENABLED = "phone_discovery_enabled"
        private const val KEY_CHAT_PIN_SET = "chat_pin_set"
        private const val KEY_CHAT_PIN_REQUIRED = "chat_pin_required"
        private const val KEY_QR_INVITE_TOKEN = "qr_invite_token"
        private const val KEY_QR_AUTO_EXPIRE_HOURS = "qr_auto_expire_hours"
        private const val KEY_QR_EXPIRES_AT = "qr_expires_at"
        private const val KEY_LOCAL_CHAT_PIN_PREVIEW = "local_chat_pin_preview"
        private const val KEY_LAST_ATTESTED_EPOCH_MS = "last_attested_epoch_ms"
        private const val KEY_LAST_ATTESTED_BOOT_COUNT = "last_attested_boot_count"
        private const val KEY_SAVED_ACCOUNT_ID = "saved_account_id"
        private const val KEY_SAVED_USERNAME = "saved_username"
        private const val KEY_SAVED_QUICK_AUTH_ENROLLED = "saved_quick_auth_enrolled"
        private const val KEY_SAVED_AT_MS = "saved_at_ms"
        const val PERIODIC_REATTESTATION_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L

        @Volatile
        private var instance: SessionManager? = null

        private val _appLockLocked = MutableStateFlow(false)
        val appLockLocked: StateFlow<Boolean> = _appLockLocked.asStateFlow()

        private val activePreSealedDispatches = AtomicInteger(0)

        fun setAppLockLocked(locked: Boolean) {
            _appLockLocked.value = locked
        }

        fun isAppLockLocked(): Boolean = _appLockLocked.value

        suspend fun <T> withPreSealedDispatch(block: suspend () -> T): T {
            activePreSealedDispatches.incrementAndGet()
            return try {
                block()
            } finally {
                activePreSealedDispatches.decrementAndGet()
            }
        }

        fun isPreSealedDispatchActive(): Boolean = activePreSealedDispatches.get() > 0

        fun resolveSoftLockReason(
            isSimSettling: Boolean,
            isAppLockLocked: Boolean,
            isStrongBoxLocked: Boolean
        ): SoftLockReason? = when {
            isAppLockLocked -> SoftLockReason.APP_LOCK
            isStrongBoxLocked -> SoftLockReason.STRONGBOX_AUTH_REQUIRED
            isSimSettling -> SoftLockReason.SIM_SETTLING
            else -> null
        }

        fun resolveClientSessionState(
            isLoggedIn: Boolean,
            isSoftLocked: Boolean,
            isHardRevoked: Boolean
        ): ClientSessionState = when {
            isHardRevoked || !isLoggedIn -> ClientSessionState.HARD_REVOKED
            isSoftLocked -> ClientSessionState.SOFT_LOCKED
            else -> ClientSessionState.ACTIVE
        }

        fun getInstance(context: Context): SessionManager {
            val appCtx = context.applicationContext ?: context
            DPoPProofSigner.bindApplicationContext(appCtx)
            return instance ?: synchronized(this) {
                instance ?: SessionManager(appCtx).also { instance = it }
            }
        }

        internal fun createForTesting(context: Context): SessionManager =
            SessionManager(context.applicationContext ?: context)
    }

    private val prefs: SharedPreferences by lazy {
        FailClosedEncryptedPrefs.open(context, PREFS_FILE).also { opened ->
            // Purge any legacy recovery PIN saved by earlier client versions.
            try {
                if (opened.contains(LEGACY_KEY_RECOVERY_PIN)) {
                    opened.edit()?.remove(LEGACY_KEY_RECOVERY_PIN)?.apply()
                }
            } catch (_: Exception) {
                // Safe no-op on mock SharedPreferences instances.
            }
        }
    }

    private inline fun <T> withSecurePrefs(fallback: T, block: (SharedPreferences) -> T): T {
        val securePrefs = prefs
        return try {
            block(securePrefs)
        } catch (se: SecurityException) {
            throw se
        } catch (_: Exception) {
            fallback
        }
    }

    /**
     * Gets or generates a stable hardware device identifier (UUIDv4).
     */
    fun getDeviceId(): String {
        val securePrefs = prefs
        var deviceId: String? = withSecurePrefs(null) { it.getString(KEY_DEVICE_ID, null) }
        if (deviceId.isNullOrBlank()) {
            deviceId = UUID.randomUUID().toString()
            withSecurePrefs(Unit) {
                it.edit()?.putString(KEY_DEVICE_ID, deviceId)?.apply()
            }
        }
        return deviceId
    }

    /**
     * Persists the newly authenticated session from backend.
     * Note: Recovery / Sovereign PINs are never persisted to disk and stay in transient RAM only.
     */
    fun saveSession(session: AuthSessionResponse) {
        val securePrefs = prefs
        try {
            val editor = securePrefs.edit() ?: return
            editor.putString(KEY_ACCESS_TOKEN, session.accessToken)
            editor.putString(KEY_REFRESH_TOKEN, session.refreshToken)
            editor.putString(KEY_ACCOUNT_ID, session.accountId)
            editor.putString(KEY_USERNAME, session.username)
            editor.putString(KEY_SESSION_ID, session.sessionId)
            editor.putString(KEY_EXPIRES_AT, session.expiresAt)
            editor.remove(LEGACY_KEY_RECOVERY_PIN)
            editor.remove(KEY_LOGGED_OUT_BY_SIM_VIOLATION)
            if (securePrefs.getLong(KEY_LAST_ATTESTED_EPOCH_MS, 0L) <= 0L) {
                editor.putLong(KEY_LAST_ATTESTED_EPOCH_MS, System.currentTimeMillis())
                val bootCount = readCurrentBootCount()
                if (bootCount >= 0) {
                    editor.putInt(KEY_LAST_ATTESTED_BOOT_COUNT, bootCount)
                }
            }
            editor.apply()
            pendingSessionExpiredSignal = null
        } catch (se: SecurityException) {
            throw se
        } catch (_: Exception) {
            // ignore in preview/mock
        }
    }

    override fun getAccessToken(): String? {
        return withSecurePrefs(null) { it.getString(KEY_ACCESS_TOKEN, null) }
    }

    fun getRefreshToken(): String? {
        return withSecurePrefs(null) { it.getString(KEY_REFRESH_TOKEN, null) }
    }

    fun getAccountId(): String? {
        return withSecurePrefs(null) { it.getString(KEY_ACCOUNT_ID, null) }
    }

    fun getUsername(): String? {
        return withSecurePrefs(null) { it.getString(KEY_USERNAME, null) }
    }

    fun getSessionId(): String? {
        return withSecurePrefs(null) { it.getString(KEY_SESSION_ID, null) }
    }

    fun getExpiresAt(): String? {
        return withSecurePrefs(null) { it.getString(KEY_EXPIRES_AT, null) }
    }

    fun getLastAttestedEpochMs(): Long {
        return withSecurePrefs(0L) { it.getLong(KEY_LAST_ATTESTED_EPOCH_MS, 0L) }
    }

    fun getLastAttestedBootCount(): Int {
        return withSecurePrefs(-1) { it.getInt(KEY_LAST_ATTESTED_BOOT_COUNT, -1) }
    }

    fun readCurrentBootCount(): Int {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: Throwable) {
            -1
        }
    }

    fun isPeriodicIntegrityCheckDue(
        intervalMs: Long = PERIODIC_REATTESTATION_INTERVAL_MS,
        nowEpochMs: Long = System.currentTimeMillis(),
        currentBootCount: Int = readCurrentBootCount()
    ): Pair<Boolean, Boolean> {
        val lastAttestedMs = getLastAttestedEpochMs()
        val intervalDue = lastAttestedMs <= 0L || (nowEpochMs - lastAttestedMs) >= intervalMs
        val lastBoot = getLastAttestedBootCount()
        val rebootDetected = currentBootCount >= 0 && lastBoot >= 0 && currentBootCount != lastBoot
        return (intervalDue || rebootDetected) to rebootDetected
    }

    fun markSessionIntegrityAttested(
        attestedAtMs: Long = System.currentTimeMillis(),
        bootCount: Int = readCurrentBootCount()
    ) {
        withSecurePrefs(Unit) {
            val editor = it.edit() ?: return@withSecurePrefs
            editor.putLong(KEY_LAST_ATTESTED_EPOCH_MS, attestedAtMs)
            if (bootCount >= 0) {
                editor.putInt(KEY_LAST_ATTESTED_BOOT_COUNT, bootCount)
            }
            editor.apply()
        }
    }

    fun saveDisplayName(displayName: String) {
        withSecurePrefs(Unit) { it.edit()?.putString(KEY_DISPLAY_NAME, displayName)?.apply() }
    }

    fun getDisplayName(): String? {
        return withSecurePrefs(null) { it.getString(KEY_DISPLAY_NAME, null) }
    }

    fun savePrimaryContact(contact: String?) {
        withSecurePrefs(Unit) {
            val editor = it.edit() ?: return@withSecurePrefs
            if (contact.isNullOrBlank()) editor.remove(KEY_PRIMARY_CONTACT) else editor.putString(KEY_PRIMARY_CONTACT, contact)
            editor.apply()
        }
    }

    fun getPrimaryContact(): String? {
        return withSecurePrefs(null) { it.getString(KEY_PRIMARY_CONTACT, null) }
    }

    fun saveRecoveryEmail(email: String?) {
        withSecurePrefs(Unit) {
            val editor = it.edit() ?: return@withSecurePrefs
            if (email.isNullOrBlank()) editor.remove(KEY_RECOVERY_EMAIL) else editor.putString(KEY_RECOVERY_EMAIL, email)
            editor.apply()
        }
    }

    fun getRecoveryEmail(): String? {
        return withSecurePrefs(null) { it.getString(KEY_RECOVERY_EMAIL, null) }
    }

    fun saveWatchdogHours(hours: Int) {
        withSecurePrefs(Unit) { it.edit()?.putInt(KEY_WATCHDOG_HOURS, hours)?.apply() }
    }

    fun getWatchdogHours(defaultValue: Int = 168): Int {
        return withSecurePrefs(defaultValue) { it.getInt(KEY_WATCHDOG_HOURS, defaultValue) }
    }

    fun setReactivatedNotice(pending: Boolean) {
        withSecurePrefs(Unit) { it.edit()?.putBoolean(KEY_REACTIVATED_NOTICE, pending)?.apply() }
    }

    fun consumeReactivatedNotice(): Boolean {
        return withSecurePrefs(false) {
            val pending = it.getBoolean(KEY_REACTIVATED_NOTICE, false)
            if (pending) {
                it.edit()?.remove(KEY_REACTIVATED_NOTICE)?.apply()
            }
            pending
        }
    }

    fun isLoggedIn(): Boolean {
        return !getAccessToken().isNullOrBlank() && !getAccountId().isNullOrBlank()
    }

    fun isDemoSession(): Boolean {
        val acc = getAccountId()?.trim().orEmpty()
        val tok = getAccessToken()?.trim().orEmpty()
        return acc == "TEST-8842-DEM9" || tok.startsWith("test_")
    }

    fun currentSoftLockReason(ctx: Context = context): SoftLockReason? {
        if (!isLoggedIn() || isDemoSession()) return null
        val simSettling = runCatching {
            app.platform.client.core.security.sim.SimBindingManager.isAwaitingSimReadiness(ctx) ||
                app.platform.client.core.security.sim.SimBindingManager.isNumberChangeWindowActive()
        }.getOrDefault(false)
        val appLockEngaged = runCatching {
            _appLockLocked.value &&
                app.platform.client.core.security.suicide.DuressSecurityManager.isAppLockEnabled(ctx)
        }.getOrDefault(false)
        val strongBoxLocked = runCatching {
            app.platform.client.core.database.security.UnifiedDatabaseKeyManager.authenticationRequired.value
        }.getOrDefault(false)
        return resolveSoftLockReason(
            isSimSettling = simSettling,
            isAppLockLocked = appLockEngaged,
            isStrongBoxLocked = strongBoxLocked
        )
    }

    fun currentClientState(ctx: Context = context): ClientSessionState {
        return resolveClientSessionState(
            isLoggedIn = isLoggedIn(),
            isSoftLocked = currentSoftLockReason(ctx) != null,
            isHardRevoked = !isLoggedIn()
        )
    }

    @Volatile
    private var pendingSessionExpiredSignal: SessionExpiredSignal? = null

    private val _sessionExpiredEvents = MutableSharedFlow<SessionExpiredSignal>(extraBufferCapacity = 4)
    val sessionExpiredEvents: SharedFlow<SessionExpiredSignal> = _sessionExpiredEvents.asSharedFlow()

    fun consumePendingSessionExpiredSignal(): SessionExpiredSignal? {
        val pending = pendingSessionExpiredSignal
        pendingSessionExpiredSignal = null
        return pending
    }

    fun setPendingContinuityUpload(pending: Boolean) {
        withSecurePrefs(Unit) { it.edit()?.putBoolean(KEY_PENDING_CONTINUITY_UPLOAD, pending)?.apply() }
    }

    fun isPendingContinuityUpload(): Boolean {
        return withSecurePrefs(false) { it.getBoolean(KEY_PENDING_CONTINUITY_UPLOAD, false) }
    }

    fun savePendingServerRevokeToken(refreshToken: String?) {
        val trimmed = refreshToken?.trim()?.takeIf { it.isNotBlank() } ?: return
        withSecurePrefs(Unit) {
            it.edit()?.putString(KEY_PENDING_SERVER_REVOKE_REFRESH, trimmed)?.apply()
        }
    }

    fun consumePendingServerRevokeToken(): String? {
        return withSecurePrefs(null) {
            val token = it.getString(KEY_PENDING_SERVER_REVOKE_REFRESH, null)?.takeIf { t -> t.isNotBlank() }
            if (token != null) {
                it.edit()?.remove(KEY_PENDING_SERVER_REVOKE_REFRESH)?.apply()
            }
            token
        }
    }

    fun saveSimLogoutNotice(title: String, message: String) {
        withSecurePrefs(Unit) {
            it.edit()
                ?.putString(KEY_SIM_LOGOUT_NOTICE_TITLE, title)
                ?.putString(KEY_SIM_LOGOUT_NOTICE_MSG, message)
                ?.apply()
        }
    }

    fun consumeSimLogoutNotice(): Pair<String, String>? {
        return withSecurePrefs(null) {
            val title = it.getString(KEY_SIM_LOGOUT_NOTICE_TITLE, null)?.takeIf { s -> s.isNotBlank() }
            val msg = it.getString(KEY_SIM_LOGOUT_NOTICE_MSG, null)?.takeIf { s -> s.isNotBlank() }
            if (title != null || msg != null) {
                it.edit()
                    ?.remove(KEY_SIM_LOGOUT_NOTICE_TITLE)
                    ?.remove(KEY_SIM_LOGOUT_NOTICE_MSG)
                    ?.apply()
            }
            if (title != null && msg != null) title to msg else null
        }
    }

    fun setLoggedOutBySimViolation(active: Boolean) {
        withSecurePrefs(Unit) {
            it.edit()?.apply {
                if (active) {
                    putBoolean(KEY_LOGGED_OUT_BY_SIM_VIOLATION, true)
                } else {
                    remove(KEY_LOGGED_OUT_BY_SIM_VIOLATION)
                }
            }?.apply()
        }
    }

    fun isLoggedOutBySimViolation(): Boolean {
        return withSecurePrefs(false) { it.getBoolean(KEY_LOGGED_OUT_BY_SIM_VIOLATION, false) }
    }

    private val _privacyDiscoveryFlow: MutableStateFlow<PrivacyDiscoverySnapshot> by lazy {
        MutableStateFlow(readPrivacyDiscoverySnapshot())
    }
    val privacyDiscoveryFlow: StateFlow<PrivacyDiscoverySnapshot>
        get() = _privacyDiscoveryFlow.asStateFlow()

    private val _savedAccountFlow: MutableStateFlow<SavedAccountSummary?> by lazy {
        MutableStateFlow(readSavedAccountSummary())
    }
    val savedAccountFlow: StateFlow<SavedAccountSummary?>
        get() = _savedAccountFlow.asStateFlow()

    private fun readSavedAccountSummary(): SavedAccountSummary? {
        return withSecurePrefs(null) {
            val savedId = it.getString(KEY_SAVED_ACCOUNT_ID, null)?.trim()?.takeIf { id -> id.isNotBlank() }
                ?: return@withSecurePrefs null
            val savedUser = it.getString(KEY_SAVED_USERNAME, null)?.trim()?.takeIf { u -> u.isNotBlank() }
                ?: return@withSecurePrefs null
            val enrolled = it.getBoolean(KEY_SAVED_QUICK_AUTH_ENROLLED, false)
            val savedAt = it.getLong(KEY_SAVED_AT_MS, 0L)
            SavedAccountSummary(
                accountId = savedId,
                username = savedUser,
                quickReauthEnrolled = enrolled,
                savedAtMs = savedAt
            )
        }
    }

    fun getSavedAccountSummary(): SavedAccountSummary? = readSavedAccountSummary()

    /**
     * Persists strictly non-secret account card metadata (accountId + username + quick-auth flag)
     * after explicit user logout. Rejects storing empty values or secrets.
     */
    fun saveSavedAccountSummary(
        accountId: String?,
        username: String?,
        quickReauthEnrolled: Boolean,
        savedAtMs: Long = System.currentTimeMillis()
    ) {
        val cleanId = accountId?.trim()?.uppercase()?.takeIf { it.isNotBlank() } ?: return
        val cleanUser = username?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() } ?: return
        withSecurePrefs(Unit) {
            val editor = it.edit() ?: return@withSecurePrefs
            editor.putString(KEY_SAVED_ACCOUNT_ID, cleanId)
            editor.putString(KEY_SAVED_USERNAME, cleanUser)
            editor.putBoolean(KEY_SAVED_QUICK_AUTH_ENROLLED, quickReauthEnrolled)
            editor.putLong(KEY_SAVED_AT_MS, savedAtMs)
            editor.apply()
        }
        _savedAccountFlow.value = SavedAccountSummary(
            accountId = cleanId,
            username = cleanUser,
            quickReauthEnrolled = quickReauthEnrolled,
            savedAtMs = savedAtMs
        )
    }

    fun clearSavedAccountSummary() {
        withSecurePrefs(Unit) {
            it.edit()
                ?.remove(KEY_SAVED_ACCOUNT_ID)
                ?.remove(KEY_SAVED_USERNAME)
                ?.remove(KEY_SAVED_QUICK_AUTH_ENROLLED)
                ?.remove(KEY_SAVED_AT_MS)
                ?.apply()
        }
        _savedAccountFlow.value = null
    }

    private fun readPrivacyDiscoverySnapshot(): PrivacyDiscoverySnapshot {
        return withSecurePrefs(PrivacyDiscoverySnapshot()) {
            PrivacyDiscoverySnapshot(
                phoneDiscoveryEnabled = it.getBoolean(KEY_PHONE_DISCOVERY_ENABLED, false),
                chatPinSet = it.getBoolean(KEY_CHAT_PIN_SET, false),
                chatPinRequired = it.getBoolean(KEY_CHAT_PIN_REQUIRED, true),
                qrInviteToken = it.getString(KEY_QR_INVITE_TOKEN, null),
                qrAutoExpireHours = it.getInt(KEY_QR_AUTO_EXPIRE_HOURS, 0),
                qrExpiresAt = it.getString(KEY_QR_EXPIRES_AT, null),
                localChatPinPreview = it.getString(KEY_LOCAL_CHAT_PIN_PREVIEW, null)
            )
        }
    }

    fun getPrivacyDiscoverySnapshot(): PrivacyDiscoverySnapshot = readPrivacyDiscoverySnapshot()

    fun savePrivacyDiscovery(
        phoneDiscoveryEnabled: Boolean,
        chatPinSet: Boolean,
        chatPinRequired: Boolean,
        qrInviteToken: String?,
        qrAutoExpireHours: Int,
        qrExpiresAt: String?,
        localChatPinPreview: String? = null,
        clearPinPreview: Boolean = false
    ) {
        val currentPreview = readPrivacyDiscoverySnapshot().localChatPinPreview
        val resolvedPreview = when {
            clearPinPreview -> null
            !localChatPinPreview.isNullOrBlank() -> localChatPinPreview.trim()
            else -> currentPreview
        }
        withSecurePrefs(Unit) {
            val editor = it.edit() ?: return@withSecurePrefs
            editor.putBoolean(KEY_PHONE_DISCOVERY_ENABLED, phoneDiscoveryEnabled)
            editor.putBoolean(KEY_CHAT_PIN_SET, chatPinSet)
            editor.putBoolean(KEY_CHAT_PIN_REQUIRED, chatPinRequired)
            if (qrInviteToken.isNullOrBlank()) editor.remove(KEY_QR_INVITE_TOKEN)
            else editor.putString(KEY_QR_INVITE_TOKEN, qrInviteToken)
            editor.putInt(KEY_QR_AUTO_EXPIRE_HOURS, qrAutoExpireHours)
            if (qrExpiresAt.isNullOrBlank()) editor.remove(KEY_QR_EXPIRES_AT)
            else editor.putString(KEY_QR_EXPIRES_AT, qrExpiresAt)
            if (resolvedPreview.isNullOrBlank()) editor.remove(KEY_LOCAL_CHAT_PIN_PREVIEW)
            else editor.putString(KEY_LOCAL_CHAT_PIN_PREVIEW, resolvedPreview)
            editor.apply()
        }
        _privacyDiscoveryFlow.value = PrivacyDiscoverySnapshot(
            phoneDiscoveryEnabled = phoneDiscoveryEnabled,
            chatPinSet = chatPinSet,
            chatPinRequired = chatPinRequired,
            qrInviteToken = qrInviteToken,
            qrAutoExpireHours = qrAutoExpireHours,
            qrExpiresAt = qrExpiresAt,
            localChatPinPreview = resolvedPreview
        )
    }

    /**
     * Wipes session tokens on logout or security purge while preserving deviceId
     * and any offline pending server revocation or SIM-logout notice across the boundary.
     */
    fun clearSession() {
        val securePrefs = prefs
        try {
            val savedDeviceId = try { securePrefs.getString(KEY_DEVICE_ID, null) } catch (_: Exception) { null }
            val pendingRevoke = try { securePrefs.getString(KEY_PENDING_SERVER_REVOKE_REFRESH, null) } catch (_: Exception) { null }
            val noticeTitle = try { securePrefs.getString(KEY_SIM_LOGOUT_NOTICE_TITLE, null) } catch (_: Exception) { null }
            val noticeMsg = try { securePrefs.getString(KEY_SIM_LOGOUT_NOTICE_MSG, null) } catch (_: Exception) { null }
            val loggedOutBySim = try { securePrefs.getBoolean(KEY_LOGGED_OUT_BY_SIM_VIOLATION, false) } catch (_: Exception) { false }
            val editor = securePrefs.edit()
            editor?.clear()
            editor?.apply()
            val restoreEditor = securePrefs.edit()
            if (restoreEditor != null) {
                if (!savedDeviceId.isNullOrBlank()) {
                    restoreEditor.putString(KEY_DEVICE_ID, savedDeviceId)
                }
                if (!pendingRevoke.isNullOrBlank()) {
                    restoreEditor.putString(KEY_PENDING_SERVER_REVOKE_REFRESH, pendingRevoke)
                }
                if (!noticeTitle.isNullOrBlank() && !noticeMsg.isNullOrBlank()) {
                    restoreEditor.putString(KEY_SIM_LOGOUT_NOTICE_TITLE, noticeTitle)
                    restoreEditor.putString(KEY_SIM_LOGOUT_NOTICE_MSG, noticeMsg)
                }
                if (loggedOutBySim) {
                    restoreEditor.putBoolean(KEY_LOGGED_OUT_BY_SIM_VIOLATION, true)
                }
                restoreEditor.apply()
            }
            DPoPProofSigner.onSessionCleared(context)
            BackupEnclaveOprfClient.clearCachedServerKeys()
            runCatching {
                app.platform.client.core.sync.CompanionDeviceSyncManager.clearLocalSyncState(context)
            }
            _privacyDiscoveryFlow.value = PrivacyDiscoverySnapshot()
            _savedAccountFlow.value = null
            pendingSessionExpiredSignal = null
        } catch (se: SecurityException) {
            throw se
        } catch (_: Exception) {
            // ignore in preview/mock
        }
    }

    /**
     * Clears session credentials after an authoritative revocation (server 401/403 on /refresh,
     * SIM swap/ejection, manual logout, panic lock, or remote termination) and emits
     * [sessionExpiredEvents] to [MainActivity] with the exact reason.
     */
    fun clearSessionDueToExpiration(
        reason: String = "Your session expired or was revoked. Please sign in again.",
        isSimViolation: Boolean = false,
        cause: HardRevokeCause = if (isSimViolation) HardRevokeCause.SIM_SWAP_OR_EJECTED else HardRevokeCause.REFRESH_REJECTED,
        titleOverride: String? = null,
        showNoticeDialog: Boolean = cause != HardRevokeCause.USER_LOGOUT
    ) {
        val resolvedReason = reason.ifBlank {
            "Your session expired or was revoked. Please sign in again."
        }
        clearSession()
        if (cause != HardRevokeCause.USER_LOGOUT) {
            clearSavedAccountSummary()
            runCatching { QuickAuthKeyManager.clearAll(context) }
        }
        val signal = SessionExpiredSignal(
            reason = resolvedReason,
            isSimViolation = isSimViolation,
            cause = cause,
            titleOverride = titleOverride,
            showNoticeDialog = showNoticeDialog
        )
        pendingSessionExpiredSignal = signal
        _sessionExpiredEvents.tryEmit(signal)
    }

    override fun onSessionExpired(reason: String) {
        clearSessionDueToExpiration(
            reason = reason,
            isSimViolation = false,
            cause = HardRevokeCause.REFRESH_REJECTED
        )
    }

    fun onSessionExpired() {
        clearSessionDueToExpiration(
            reason = "Your session expired or was revoked. Please sign in again.",
            isSimViolation = false,
            cause = HardRevokeCause.REFRESH_REJECTED
        )
    }
}
