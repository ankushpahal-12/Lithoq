package app.platform.client.core.security.suicide

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import app.platform.client.core.crypto.pin.Argon2idPinHasher
import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.core.crypto.vault.HardwareSplitShareCustodyManager
import app.platform.client.core.database.dao.AccountDao
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.ConversationRecord
import app.platform.client.core.database.dao.IdentityKeyDao
import app.platform.client.core.database.dao.MessageDao
import app.platform.client.core.database.dao.MessageRecord
import app.platform.client.core.database.dao.PrekeyDao
import app.platform.client.core.database.dao.RatchetSessionDao
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.security.HardwareBiometricUnlocker
import app.platform.client.core.database.security.UnifiedDatabaseKeyManager
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.session.SessionManager
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * Local App Lock & Silent Duress PIN Defense Coordinator.
 *
 * - Normal PIN verification unlocks the app while preserving SQLCipher data & StrongBox split-shares.
 * - Duress PIN verification silently destroys all StrongBox split-shares, real keys, ratchet sessions,
 *   and real messages, immediately replacing the local workspace with benign decoy conversations so
 *   a coerced adversary sees a working empty/decoy messaging app instead of a crash or lockout alert.
 */
object DuressSecurityManager {

    private const val PREFS_FILE = "lithoq_app_lock_duress_prefs"
    private const val KEY_APP_LOCK_ENABLED = "app_lock_enabled"
    private const val KEY_NORMAL_HASH = "normal_pin_hash_b64"
    private const val KEY_NORMAL_SALT = "normal_pin_salt_b64"
    private const val KEY_NORMAL_PIN_LEN = "normal_pin_len"
    private const val KEY_DURESS_HASH = "duress_pin_hash_b64"
    private const val KEY_DURESS_SALT = "duress_pin_salt_b64"
    private const val KEY_DURESS_PIN_LEN = "duress_pin_len"
    private const val KEY_DURESS_TRIGGERED_FLAG = "duress_mode_active"
    private const val KEY_APP_LOCK_TIMEOUT = "app_lock_timeout"
    private const val KEY_LAST_BACKGROUNDED_AT_MS = "app_lock_last_background_ms"
    private const val KEY_BIOMETRIC_UNLOCK_ENABLED = "app_lock_biometric_unlock_enabled"
    private const val KEY_FAILED_ATTEMPTS = "app_lock_failed_attempts"
    private const val KEY_LOCKOUT_UNTIL_WALL_MS = "app_lock_lockout_until_wall_ms"
    private const val KEY_LOCKOUT_UNTIL_ELAPSED_MS = "app_lock_lockout_until_elapsed_ms"
    private const val KEY_LAST_KNOWN_ELAPSED_MS = "app_lock_last_known_elapsed_ms"
    private const val KEY_LAST_KNOWN_WALL_MS = "app_lock_last_known_wall_ms"

    private val STRICT_SIX_DIGIT_REGEX = Regex("^[0-9]{6}$")
    private val LEGACY_INPUT_PIN_REGEX = Regex("^[0-9]{6,8}$")

    enum class AppLockTimeout(
        val wireValue: String,
        val label: String,
        val durationMs: Long
    ) {
        IMMEDIATE("IMMEDIATE", "Immediately", 0L),
        ONE_MINUTE("ONE_MINUTE", "After 1 minute", 60_000L),
        FIVE_MINUTES("FIVE_MINUTES", "After 5 minutes", 300_000L),
        FIFTEEN_MINUTES("FIFTEEN_MINUTES", "After 15 minutes", 900_000L);

        companion object {
            fun fromWire(raw: String?): AppLockTimeout =
                entries.firstOrNull { it.wireValue.equals(raw, ignoreCase = true) } ?: IMMEDIATE
        }
    }

    enum class UnlockOutcome {
        UNLOCK_REAL,
        UNLOCK_DURESS_DECOY,
        INVALID_PIN,
        LOCKED_OUT
    }

    private fun getPrefs(context: Context): SharedPreferences =
        FailClosedEncryptedPrefs.open(context, PREFS_FILE)

    fun isAppLockEnabled(context: Context): Boolean {
        val prefs = getPrefs(context)
        return prefs.getBoolean(KEY_APP_LOCK_ENABLED, false) &&
            !prefs.getString(KEY_NORMAL_HASH, null).isNullOrBlank()
    }

    fun getAppLockTimeout(context: Context): AppLockTimeout {
        val raw = runCatching { getPrefs(context).getString(KEY_APP_LOCK_TIMEOUT, null) }.getOrNull()
        return AppLockTimeout.fromWire(raw)
    }

    fun setAppLockTimeout(context: Context, timeout: AppLockTimeout) {
        getPrefs(context).edit()
            .putString(KEY_APP_LOCK_TIMEOUT, timeout.wireValue)
            .apply()
    }

    fun recordAppBackgrounded(context: Context, nowMs: Long = System.currentTimeMillis()) {
        getPrefs(context).edit()
            .putLong(KEY_LAST_BACKGROUNDED_AT_MS, nowMs)
            .apply()
    }

    fun clearAppBackgroundedTimestamp(context: Context) {
        getPrefs(context).edit()
            .remove(KEY_LAST_BACKGROUNDED_AT_MS)
            .apply()
    }

    fun shouldLockOnResume(
        appLockEnabled: Boolean,
        timeout: AppLockTimeout,
        backgroundedAtMs: Long,
        nowMs: Long
    ): Boolean {
        if (!appLockEnabled) return false
        if (timeout == AppLockTimeout.IMMEDIATE) return true
        if (backgroundedAtMs <= 0L) return true
        val elapsed = nowMs - backgroundedAtMs
        if (elapsed < 0L) return true
        return elapsed >= timeout.durationMs
    }

    fun evaluateLockOnResume(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = getPrefs(context)
        val enabled = isAppLockEnabled(context)
        val timeout = AppLockTimeout.fromWire(prefs.getString(KEY_APP_LOCK_TIMEOUT, null))
        val bgAt = prefs.getLong(KEY_LAST_BACKGROUNDED_AT_MS, 0L)
        return shouldLockOnResume(enabled, timeout, bgAt, nowMs)
    }

    fun isValidNewPin(pin: String): Boolean = STRICT_SIX_DIGIT_REGEX.matches(pin.trim())

    fun isValidAcceptableInputPin(pin: String): Boolean = LEGACY_INPUT_PIN_REGEX.matches(pin.trim())

    fun hasLegacyExtendedLength(
        hasNormalHash: Boolean,
        normalLen: Int,
        hasDuressHash: Boolean,
        duressLen: Int
    ): Boolean = (hasNormalHash && normalLen != 6) || (hasDuressHash && duressLen != 6)

    fun hasLegacyExtendedPinLength(context: Context): Boolean {
        val prefs = getPrefs(context)
        return hasLegacyExtendedLength(
            hasNormalHash = !prefs.getString(KEY_NORMAL_HASH, null).isNullOrBlank(),
            normalLen = prefs.getInt(KEY_NORMAL_PIN_LEN, 0),
            hasDuressHash = !prefs.getString(KEY_DURESS_HASH, null).isNullOrBlank(),
            duressLen = prefs.getInt(KEY_DURESS_PIN_LEN, 0)
        )
    }

    fun computeCooldownDurationMs(failedAttempts: Int): Long = when {
        failedAttempts < 5 -> 0L
        failedAttempts == 5 -> 30_000L
        failedAttempts == 6 -> 60_000L
        failedAttempts == 7 -> 120_000L
        failedAttempts == 8 -> 300_000L
        else -> 900_000L
    }

    fun computeRemainingCooldownMs(
        failedAttempts: Int,
        lockoutUntilWallMs: Long,
        lockoutUntilElapsedMs: Long,
        lastRecordedWallMs: Long,
        lastRecordedElapsedMs: Long,
        nowWallMs: Long,
        nowElapsedMs: Long
    ): Long {
        val durationMs = computeCooldownDurationMs(failedAttempts)
        if (durationMs <= 0L) return 0L
        val rebootedOrMissingElapsed = nowElapsedMs < lastRecordedElapsedMs || lockoutUntilElapsedMs <= 0L
        if (!rebootedOrMissingElapsed) {
            return (lockoutUntilElapsedMs - nowElapsedMs).coerceIn(0L, durationMs)
        }
        if (lockoutUntilWallMs <= 0L) return 0L
        if (lastRecordedWallMs > 0L && nowWallMs < lastRecordedWallMs) {
            return durationMs
        }
        return (lockoutUntilWallMs - nowWallMs).coerceIn(0L, durationMs)
    }

    fun isBiometricUnlockEnabled(context: Context): Boolean {
        if (!isAppLockEnabled(context)) return false
        val prefs = getPrefs(context)
        if (prefs.contains(KEY_BIOMETRIC_UNLOCK_ENABLED)) {
            return prefs.getBoolean(KEY_BIOMETRIC_UNLOCK_ENABLED, false)
        }
        return !hasDuressPinConfiguredLocally(context)
    }

    fun setBiometricUnlockEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit()
            .putBoolean(KEY_BIOMETRIC_UNLOCK_ENABLED, enabled)
            .commit()
    }

    @Synchronized
    fun getFailedUnlockAttempts(context: Context): Int =
        getPrefs(context).getInt(KEY_FAILED_ATTEMPTS, 0).coerceAtLeast(0)

    @Synchronized
    fun getRemainingLockoutMs(
        context: Context,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Long {
        val prefs = getPrefs(context)
        return computeRemainingCooldownMs(
            failedAttempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0),
            lockoutUntilWallMs = prefs.getLong(KEY_LOCKOUT_UNTIL_WALL_MS, 0L),
            lockoutUntilElapsedMs = prefs.getLong(KEY_LOCKOUT_UNTIL_ELAPSED_MS, 0L),
            lastRecordedWallMs = prefs.getLong(KEY_LAST_KNOWN_WALL_MS, 0L),
            lastRecordedElapsedMs = prefs.getLong(KEY_LAST_KNOWN_ELAPSED_MS, 0L),
            nowWallMs = nowWallMs,
            nowElapsedMs = nowElapsedMs
        )
    }

    @Synchronized
    fun recordFailedUnlockAttempt(
        context: Context,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Int {
        val prefs = getPrefs(context)
        val nextAttempts = (prefs.getInt(KEY_FAILED_ATTEMPTS, 0).coerceAtLeast(0)) + 1
        val cooldownMs = computeCooldownDurationMs(nextAttempts)
        val editor = prefs.edit()
            .putInt(KEY_FAILED_ATTEMPTS, nextAttempts)
            .putLong(KEY_LAST_KNOWN_WALL_MS, nowWallMs)
            .putLong(KEY_LAST_KNOWN_ELAPSED_MS, nowElapsedMs)
        if (cooldownMs > 0L) {
            editor
                .putLong(KEY_LOCKOUT_UNTIL_WALL_MS, nowWallMs + cooldownMs)
                .putLong(KEY_LOCKOUT_UNTIL_ELAPSED_MS, nowElapsedMs + cooldownMs)
        } else {
            editor
                .remove(KEY_LOCKOUT_UNTIL_WALL_MS)
                .remove(KEY_LOCKOUT_UNTIL_ELAPSED_MS)
        }
        editor.commit()
        return nextAttempts
    }

    @Synchronized
    fun clearFailedUnlockAttempts(context: Context) {
        val editor = getPrefs(context).edit()
        clearFailedAttemptsFromEditor(editor)
        editor.commit()
    }

    private fun clearFailedAttemptsFromEditor(editor: SharedPreferences.Editor) {
        editor
            .remove(KEY_FAILED_ATTEMPTS)
            .remove(KEY_LOCKOUT_UNTIL_WALL_MS)
            .remove(KEY_LOCKOUT_UNTIL_ELAPSED_MS)
            .remove(KEY_LAST_KNOWN_ELAPSED_MS)
            .remove(KEY_LAST_KNOWN_WALL_MS)
    }

    @Synchronized
    fun verifyCurrentAppLockPin(context: Context, enteredPin: String): Boolean {
        if (!isAppLockEnabled(context)) return false
        val clean = enteredPin.trim()
        if (!isValidAcceptableInputPin(clean)) return false
        if (getRemainingLockoutMs(context) > 0L) return false
        val matched = matchesNormalAppLockPin(context, clean)
        if (matched) {
            clearFailedUnlockAttempts(context)
        } else {
            recordFailedUnlockAttempt(context)
        }
        return matched
    }

    /**
     * Validates whether a security mutation (changing/disabling App Lock, updating Duress PIN,
     * or loosening timeout) may proceed when App Lock is currently armed.
     */
    fun validateSecurityMutationPrecheck(
        appLockCurrentlyEnabled: Boolean,
        currentPinValid: Boolean,
        remainingLockoutMs: Long = 0L
    ): String? {
        if (appLockCurrentlyEnabled && remainingLockoutMs > 0L) {
            val secs = ((remainingLockoutMs + 999L) / 1000L).coerceAtLeast(1L)
            return "Too many wrong PIN attempts. Try again in ${secs}s."
        }
        if (appLockCurrentlyEnabled && !currentPinValid) {
            return "Enter your current App Unlock PIN first."
        }
        return null
    }

    fun hasDuressPinConfiguredLocally(context: Context): Boolean {
        return !getPrefs(context).getString(KEY_DURESS_HASH, null).isNullOrBlank()
    }

    fun isDuressModeActive(context: Context): Boolean {
        return runCatching { getPrefs(context).getBoolean(KEY_DURESS_TRIGGERED_FLAG, false) }
            .getOrDefault(false)
    }

    @Synchronized
    fun configureLocalAppLockPin(
        context: Context,
        normalPin: String,
        defaultBiometricEnabled: Boolean? = null
    ): Boolean {
        val clean = normalPin.trim()
        if (!isValidNewPin(clean)) return false
        if (matchesDuressPin(context, clean)) return false

        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = Argon2idPinHasher.hashPin(clean, salt)
        return try {
            val b64 = Base64.getEncoder()
            val prefs = getPrefs(context)
            val editor = prefs.edit()
                .putBoolean(KEY_APP_LOCK_ENABLED, true)
                .putString(KEY_NORMAL_HASH, b64.encodeToString(hash))
                .putString(KEY_NORMAL_SALT, b64.encodeToString(salt))
                .putInt(KEY_NORMAL_PIN_LEN, 6)
            if (defaultBiometricEnabled != null) {
                editor.putBoolean(KEY_BIOMETRIC_UNLOCK_ENABLED, defaultBiometricEnabled)
            } else if (!prefs.contains(KEY_BIOMETRIC_UNLOCK_ENABLED)) {
                val deviceAuthAvailable = runCatching {
                    HardwareBiometricUnlocker.isDeviceAuthAvailable(context)
                }.getOrDefault(false)
                editor.putBoolean(
                    KEY_BIOMETRIC_UNLOCK_ENABLED,
                    deviceAuthAvailable && !hasDuressPinConfiguredLocally(context)
                )
            }
            clearFailedAttemptsFromEditor(editor)
            editor.commit()
            true
        } finally {
            SecureZeroizer.wipe(hash)
            SecureZeroizer.wipe(salt)
        }
    }

    @Synchronized
    fun disableAppLock(context: Context) {
        val editor = getPrefs(context).edit()
            .putBoolean(KEY_APP_LOCK_ENABLED, false)
            .remove(KEY_NORMAL_HASH)
            .remove(KEY_NORMAL_SALT)
            .remove(KEY_NORMAL_PIN_LEN)
            .remove(KEY_BIOMETRIC_UNLOCK_ENABLED)
            .remove(KEY_LAST_BACKGROUNDED_AT_MS)
        clearFailedAttemptsFromEditor(editor)
        editor.commit()
    }

    @Synchronized
    fun configureLocalDuressPin(context: Context, duressPin: String): Boolean {
        val clean = duressPin.trim()
        if (!isValidNewPin(clean)) return false
        if (matchesNormalAppLockPin(context, clean)) return false

        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = Argon2idPinHasher.hashPin(clean, salt)
        return try {
            val b64 = Base64.getEncoder()
            getPrefs(context).edit()
                .putString(KEY_DURESS_HASH, b64.encodeToString(hash))
                .putString(KEY_DURESS_SALT, b64.encodeToString(salt))
                .putInt(KEY_DURESS_PIN_LEN, 6)
                // Coercion protection: arming a Duress PIN turns off Biometric Unlock by default.
                .putBoolean(KEY_BIOMETRIC_UNLOCK_ENABLED, false)
                .commit()
            true
        } finally {
            SecureZeroizer.wipe(hash)
            SecureZeroizer.wipe(salt)
        }
    }

    @Synchronized
    fun clearLocalDuressPin(context: Context) {
        getPrefs(context).edit()
            .remove(KEY_DURESS_HASH)
            .remove(KEY_DURESS_SALT)
            .remove(KEY_DURESS_PIN_LEN)
            .remove(KEY_DURESS_TRIGGERED_FLAG)
            .commit()
    }

    @Synchronized
    fun clearAllLocalLockAndDuressForForgotPinReset(context: Context) {
        disableAppLock(context)
        clearLocalDuressPin(context)
    }

    @Synchronized
    fun evaluateUnlockPin(context: Context, enteredPin: String): UnlockOutcome {
        val clean = enteredPin.trim()
        if (getRemainingLockoutMs(context) > 0L) {
            return UnlockOutcome.LOCKED_OUT
        }
        if (!isValidAcceptableInputPin(clean)) {
            return UnlockOutcome.INVALID_PIN
        }
        if (matchesDuressPin(context, clean)) {
            return UnlockOutcome.UNLOCK_DURESS_DECOY
        }
        if (matchesNormalAppLockPin(context, clean)) {
            clearFailedUnlockAttempts(context)
            return UnlockOutcome.UNLOCK_REAL
        }
        recordFailedUnlockAttempt(context)
        return UnlockOutcome.INVALID_PIN
    }

    /**
     * Executes silent cryptographic destruction of StrongBox split-shares, real E2EE keys,
     * and chat tables, then seeds innocuous decoy conversations for plausible deniability.
     */
    fun executeSilentDuressAction(context: Context) {
        try {
            app.platform.client.core.security.privacy.SovereignClipboardManager
                .wipeOwnedClipboardNow(context)
        } catch (_: Throwable) {}
        try {
            app.platform.client.core.database.remainders.ReminderAlarmScheduler.cancelAllAlarms(context)
        } catch (_: Exception) {}
        try {
            app.platform.client.core.database.scheduled.ScheduledSendScheduler.cancelAndWipeAll(context)
        } catch (_: Exception) {}

        try {
            ChatFileHelper.wipeAvatarCache(context)
            ChatFileHelper.purgeDecryptedMediaCache(context)
        } catch (_: Exception) {}

        try {
            HardwareSplitShareCustodyManager.purgeCustodyShares(context)
            BackupStoragePreferences.clearAll(context)
        } catch (_: Exception) {}

        try {
            val db = try {
                LithoqDatabase.getInstance(context).openWritableDatabase(context)
            } catch (_: Exception) {
                // If StrongBox is still locked on cold start, shred the encrypted database &
                // vault key first so real chats/keys never survive into the decoy session.
                runCatching { LithoqDatabase.getInstance(context).close() }
                UnifiedDatabaseKeyManager.purgeMasterKey(context)
                LithoqDatabase.getInstance(context).openWritableDatabase(context)
            }
            db.beginTransaction()
            try {
                runCatching { db.delete("poll_votes", null, null) }
                runCatching { db.delete("poll_options", null, null) }
                runCatching { db.delete("polls", null, null) }
                db.delete("scheduled_messages", null, null)
                db.delete("message_reminders", null, null)
                db.delete("messages", null, null)
                db.delete("conversations", null, null)
                db.delete("contacts", null, null)
                db.delete("peer_identity_trust", null, null)
                db.delete("group_message_receipts", null, null)
                db.delete("group_treekem_epochs", null, null)
                db.delete("group_members", null, null)
                db.delete("group_policies", null, null)
                db.delete("groups", null, null)
                db.delete("blocked_users", null, null)
                AccountDao(db).clearLocalAvatarVisualOnly()
                IdentityKeyDao(db).deleteIdentityKeys()
                db.delete("prekeys", null, null)
                RatchetSessionDao(db).deleteAllSessions()

                seedDecoyChatsInternal(db, SessionManager.getInstance(context).getAccountId() ?: "local_user")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (_: Exception) {}

        try {
            disableAppLock(context)
            getPrefs(context).edit()
                .remove(KEY_DURESS_HASH)
                .remove(KEY_DURESS_SALT)
                .remove(KEY_DURESS_PIN_LEN)
                .putBoolean(KEY_DURESS_TRIGGERED_FLAG, true)
                .commit()
        } catch (_: Exception) {}
    }

    /**
     * Populates a sterile benign workspace when a backend duress login or duress backup download returns decoy state.
     */
    fun populateDecoyAfterRemoteDuress(context: Context) {
        executeSilentDuressAction(context)
    }

    private fun seedDecoyChatsInternal(db: net.zetetic.database.sqlcipher.SQLiteDatabase, myAccountId: String) {
        val now = System.currentTimeMillis()
        val convDao = ConversationDao(db)
        val msgDao = MessageDao(db)

        val momId = "DECOY-MOM-0001"
        val alexId = "DECOY-ALEX-0002"

        convDao.saveConversation(
            ConversationRecord(
                conversationId = momId,
                peerAccountId = momId,
                peerUsername = "@mom_home",
                peerDisplayName = "Mom",
                lastMessage = "Don't forget milk on the way home!",
                lastTimestamp = now - 3_600_000L,
                unreadCount = 0,
                isPinned = false,
                isMuted = false,
                safetyNumber = "41209 88310 19204 55210 93812 10492 77310 29184 50129 67320 11920 84910",
                isVerified = true
            )
        )
        msgDao.insertMessage(
            MessageRecord(
                messageId = "decoy_${UUID.randomUUID()}",
                conversationId = momId,
                senderAccountId = momId,
                recipientAccountId = myAccountId,
                content = "Are you coming over for dinner this Sunday?",
                timestamp = now - 7_200_000L,
                status = "READ",
                isOutgoing = false,
                sequenceNumber = 1L
            )
        )
        msgDao.insertMessage(
            MessageRecord(
                messageId = "decoy_${UUID.randomUUID()}",
                conversationId = momId,
                senderAccountId = myAccountId,
                recipientAccountId = momId,
                content = "Yes! Around 7pm.",
                timestamp = now - 5_400_000L,
                status = "READ",
                isOutgoing = true,
                sequenceNumber = 2L
            )
        )
        msgDao.insertMessage(
            MessageRecord(
                messageId = "decoy_${UUID.randomUUID()}",
                conversationId = momId,
                senderAccountId = momId,
                recipientAccountId = myAccountId,
                content = "Don't forget milk on the way home!",
                timestamp = now - 3_600_000L,
                status = "READ",
                isOutgoing = false,
                sequenceNumber = 3L
            )
        )

        convDao.saveConversation(
            ConversationRecord(
                conversationId = alexId,
                peerAccountId = alexId,
                peerUsername = "@alex_r",
                peerDisplayName = "Alex Rivera",
                lastMessage = "Sent you the slide deck revisions.",
                lastTimestamp = now - 86_400_000L,
                unreadCount = 0,
                isPinned = false,
                isMuted = false,
                safetyNumber = "19482 30192 84710 22938 40192 83741 59201 84729 10293 84720 19283 47102",
                isVerified = true
            )
        )
        msgDao.insertMessage(
            MessageRecord(
                messageId = "decoy_${UUID.randomUUID()}",
                conversationId = alexId,
                senderAccountId = alexId,
                recipientAccountId = myAccountId,
                content = "Sent you the slide deck revisions.",
                timestamp = now - 86_400_000L,
                status = "READ",
                isOutgoing = false,
                sequenceNumber = 1L
            )
        )
    }

    private fun matchesNormalAppLockPin(context: Context, pin: String): Boolean {
        val prefs = getPrefs(context)
        return verifyStoredArgon2Pin(
            candidate = pin,
            hashB64 = prefs.getString(KEY_NORMAL_HASH, null),
            saltB64 = prefs.getString(KEY_NORMAL_SALT, null)
        )
    }

    private fun matchesDuressPin(context: Context, pin: String): Boolean {
        val prefs = getPrefs(context)
        return verifyStoredArgon2Pin(
            candidate = pin,
            hashB64 = prefs.getString(KEY_DURESS_HASH, null),
            saltB64 = prefs.getString(KEY_DURESS_SALT, null)
        )
    }

    private fun verifyStoredArgon2Pin(candidate: String, hashB64: String?, saltB64: String?): Boolean {
        if (candidate.isBlank() || hashB64.isNullOrBlank() || saltB64.isNullOrBlank()) return false
        return try {
            val dec = Base64.getDecoder()
            val expectedHash = dec.decode(hashB64)
            val salt = dec.decode(saltB64)
            val actualHash = Argon2idPinHasher.hashPin(candidate, salt)
            try {
                MessageDigest.isEqual(expectedHash, actualHash)
            } finally {
                SecureZeroizer.wipe(actualHash)
            }
        } catch (_: Exception) {
            false
        }
    }
}
