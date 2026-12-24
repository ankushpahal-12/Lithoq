package app.platform.client.core.notifications

import android.content.Context
import android.content.SharedPreferences
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

/**
 * Preset mute durations (in hours) surfaced inside the Notification Control Dialog.
 * Value -1 represents an indefinite mute until the user manually unmutes.
 */
enum class MuteDurationPreset(
    val hours: Int,
    val label: String,
    val description: String
) {
    ONE_HOUR(1, "1h", "1 hour"),
    FOUR_HOURS(4, "4h", "4 hours"),
    EIGHT_HOURS(8, "8h", "8 hours"),
    TWELVE_HOURS(12, "12h", "12 hours"),
    TWENTY_FOUR_HOURS(24, "24h", "24 hours"),
    INDEFINITE(-1, "Forever", "Until unmuted")
}

/**
 * Persistent Zero-Knowledge Notification & Real-Time Wakeup configuration.
 */
data class NotificationPreferences(
    val notificationsEnabled: Boolean = true,
    val mutedUntilEpochMs: Long = 0L,
    val lastMuteHours: Int = 8,
    val blindWakeupPreviewOnly: Boolean = true,
    val messageWakeupsEnabled: Boolean = true,
    val chatNotificationsEnabled: Boolean = true,
    val hideMessageContent: Boolean = false,
    val securityAlertsEnabled: Boolean = true,
    val realtimeSseEnabled: Boolean = true,
    val soundAndVibrationEnabled: Boolean = true,
    val registeredPushToken: String? = null,
    val wakeupAliasToken: String? = null,
    val lastPushSyncEpochMs: Long = 0L
) {
    fun isMutedIndefinitely(): Boolean = mutedUntilEpochMs == Long.MAX_VALUE

    fun isMutedNow(nowMs: Long = System.currentTimeMillis()): Boolean {
        return mutedUntilEpochMs == Long.MAX_VALUE || mutedUntilEpochMs > nowMs
    }

    fun canDeliverReminder(nowMs: Long = System.currentTimeMillis()): Boolean {
        return notificationsEnabled && !isMutedNow(nowMs)
    }

    fun remainingMuteMillis(nowMs: Long = System.currentTimeMillis()): Long {
        return when {
            mutedUntilEpochMs == Long.MAX_VALUE -> Long.MAX_VALUE
            mutedUntilEpochMs > nowMs -> mutedUntilEpochMs - nowMs
            else -> 0L
        }
    }

    fun formatRemainingMute(nowMs: Long = System.currentTimeMillis()): String {
        val remaining = remainingMuteMillis(nowMs)
        if (remaining <= 0L) return "Not muted"
        if (remaining == Long.MAX_VALUE) return "Muted until manually unmuted"

        val totalMinutes = ((remaining + 59_999L) / 60_000L).coerceAtLeast(1L)
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0L && minutes > 0L -> "Muted • ${hours}h ${minutes}m remaining"
            hours > 0L -> "Muted • ${hours}h remaining"
            else -> "Muted • ${minutes}m remaining"
        }
    }
}

/**
 * EncryptedSharedPreferences store & reactive flow publisher for notification preferences.
 */
object NotificationPreferencesManager {

    private const val PREFS_FILE = "lithoq_notification_prefs"

    private const val KEY_ENABLED = "notifications_enabled"
    private const val KEY_MUTED_UNTIL = "muted_until_epoch_ms"
    private const val KEY_LAST_MUTE_HOURS = "last_mute_hours"
    private const val KEY_BLIND_PREVIEW = "blind_wakeup_preview_only"
    private const val KEY_MSG_WAKEUPS = "message_wakeups_enabled"
    private const val KEY_CHAT_NOTIFICATIONS = "chat_notifications_enabled"
    private const val KEY_HIDE_MESSAGE_CONTENT = "hide_message_content"
    private const val KEY_SEC_ALERTS = "security_alerts_enabled"
    private const val KEY_REALTIME_SSE = "realtime_sse_enabled"
    private const val KEY_SOUND_VIB = "sound_and_vibration_enabled"
    private const val KEY_PUSH_TOKEN = "registered_push_token"
    private const val KEY_WAKEUP_ALIAS_TOKEN = "wakeup_alias_token"
    private const val KEY_PUSH_SYNC_TS = "last_push_sync_epoch_ms"
    private const val KEY_FULL_SCREEN_INTENT_PROMPTED = "full_screen_intent_prompted"

    private val lock = Any()

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    private val _preferencesFlow = MutableStateFlow(NotificationPreferences())
    val preferencesFlow: StateFlow<NotificationPreferences> = _preferencesFlow.asStateFlow()

    @Volatile
    private var loaded = false

    private fun getSharedPrefs(context: Context): SharedPreferences {
        cachedPrefs?.let { return it }
        return synchronized(lock) {
            cachedPrefs ?: run {
                val appContext = context.applicationContext
                val created = FailClosedEncryptedPrefs.open(appContext, PREFS_FILE)
                cachedPrefs = created
                created
            }
        }
    }

    fun getPreferences(context: Context): NotificationPreferences {
        if (loaded) {
            return clearExpiredMuteIfNeeded(context, _preferencesFlow.value)
        }
        return synchronized(lock) {
            val prefs = getSharedPrefs(context)
            val snapshot = NotificationPreferences(
                notificationsEnabled = prefs.getBoolean(KEY_ENABLED, true),
                mutedUntilEpochMs = prefs.getLong(KEY_MUTED_UNTIL, 0L),
                lastMuteHours = prefs.getInt(KEY_LAST_MUTE_HOURS, 8),
                blindWakeupPreviewOnly = prefs.getBoolean(KEY_BLIND_PREVIEW, true),
                messageWakeupsEnabled = prefs.getBoolean(KEY_MSG_WAKEUPS, true),
                chatNotificationsEnabled = prefs.getBoolean(KEY_CHAT_NOTIFICATIONS, true),
                hideMessageContent = prefs.getBoolean(KEY_HIDE_MESSAGE_CONTENT, false),
                securityAlertsEnabled = prefs.getBoolean(KEY_SEC_ALERTS, true),
                realtimeSseEnabled = prefs.getBoolean(KEY_REALTIME_SSE, true),
                soundAndVibrationEnabled = prefs.getBoolean(KEY_SOUND_VIB, true),
                registeredPushToken = prefs.getString(KEY_PUSH_TOKEN, null),
                wakeupAliasToken = prefs.getString(KEY_WAKEUP_ALIAS_TOKEN, null),
                lastPushSyncEpochMs = prefs.getLong(KEY_PUSH_SYNC_TS, 0L)
            )
            loaded = true
            val normalized = clearExpiredMuteIfNeeded(context, snapshot)
            _preferencesFlow.value = normalized
            normalized
        }
    }

    fun observePreferences(context: Context): StateFlow<NotificationPreferences> {
        getPreferences(context)
        return preferencesFlow
    }

    private fun clearExpiredMuteIfNeeded(
        context: Context,
        current: NotificationPreferences
    ): NotificationPreferences {
        val now = System.currentTimeMillis()
        if (current.mutedUntilEpochMs !in 1L until Long.MAX_VALUE || current.mutedUntilEpochMs > now) {
            return current
        }
        return synchronized(lock) {
            val latest = _preferencesFlow.value
            val checkNow = System.currentTimeMillis()
            if (latest.mutedUntilEpochMs in 1L until Long.MAX_VALUE && latest.mutedUntilEpochMs <= checkNow) {
                val cleared = latest.copy(mutedUntilEpochMs = 0L)
                persist(context, cleared)
                _preferencesFlow.value = cleared
                cleared
            } else {
                latest
            }
        }
    }

    fun setNotificationsEnabled(context: Context, enabled: Boolean): NotificationPreferences {
        return update(context) { it.copy(notificationsEnabled = enabled) }
    }

    /**
     * Mutes notification alerts for [hours] hours. Any non-positive value (<= 0) mutes indefinitely.
     */
    fun muteForHours(context: Context, hours: Int): NotificationPreferences {
        val sanitizedHours = if (hours <= 0) -1 else hours.coerceIn(1, 720)
        val mutedUntil = if (sanitizedHours <= 0) {
            Long.MAX_VALUE
        } else {
            System.currentTimeMillis() + TimeUnit.HOURS.toMillis(sanitizedHours.toLong())
        }
        return update(context) {
            it.copy(
                mutedUntilEpochMs = mutedUntil,
                lastMuteHours = sanitizedHours
            )
        }
    }

    fun unmute(context: Context): NotificationPreferences {
        return update(context) { it.copy(mutedUntilEpochMs = 0L) }
    }

    /**
     * When a user schedules a chat message reminder while notifications are disabled or quiet hours
     * are active, automatically restores active notifications so scheduled alerts can deliver.
     */
    fun ensureActiveForReminder(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        var changed = false
        update(context) { current ->
            val shouldUpdate = !current.canDeliverReminder(nowMs)
            changed = shouldUpdate
            if (shouldUpdate) {
                current.copy(
                    notificationsEnabled = true,
                    mutedUntilEpochMs = 0L
                )
            } else {
                current
            }
        }
        return changed
    }

    fun recordPushTokenSynced(
        context: Context,
        token: String,
        wakeupAliasToken: String? = null
    ): NotificationPreferences {
        return update(context) {
            it.copy(
                registeredPushToken = token,
                wakeupAliasToken = wakeupAliasToken?.takeIf { alias -> alias.isNotBlank() } ?: it.wakeupAliasToken,
                lastPushSyncEpochMs = System.currentTimeMillis()
            )
        }
    }

    fun clearPushTokenRegistration(context: Context): NotificationPreferences {
        return update(context) {
            it.copy(
                registeredPushToken = null,
                wakeupAliasToken = null,
                lastPushSyncEpochMs = 0L
            )
        }
    }

    fun update(
        context: Context,
        transform: (NotificationPreferences) -> NotificationPreferences
    ): NotificationPreferences {
        return synchronized(lock) {
            val base = getPreferences(context)
            val updated = transform(base)
            persist(context, updated)
            _preferencesFlow.value = updated
            updated
        }
    }

    private fun persist(context: Context, prefsValue: NotificationPreferences) {
        try {
            val editor = getSharedPrefs(context).edit() ?: return
            editor.putBoolean(KEY_ENABLED, prefsValue.notificationsEnabled)
            editor.putLong(KEY_MUTED_UNTIL, prefsValue.mutedUntilEpochMs)
            editor.putInt(KEY_LAST_MUTE_HOURS, prefsValue.lastMuteHours)
            editor.putBoolean(KEY_BLIND_PREVIEW, prefsValue.blindWakeupPreviewOnly)
            editor.putBoolean(KEY_MSG_WAKEUPS, prefsValue.messageWakeupsEnabled)
            editor.putBoolean(KEY_CHAT_NOTIFICATIONS, prefsValue.chatNotificationsEnabled)
            editor.putBoolean(KEY_HIDE_MESSAGE_CONTENT, prefsValue.hideMessageContent)
            editor.putBoolean(KEY_SEC_ALERTS, prefsValue.securityAlertsEnabled)
            editor.putBoolean(KEY_REALTIME_SSE, prefsValue.realtimeSseEnabled)
            editor.putBoolean(KEY_SOUND_VIB, prefsValue.soundAndVibrationEnabled)
            if (prefsValue.registeredPushToken.isNullOrBlank()) {
                editor.remove(KEY_PUSH_TOKEN)
            } else {
                editor.putString(KEY_PUSH_TOKEN, prefsValue.registeredPushToken)
            }
            if (prefsValue.wakeupAliasToken.isNullOrBlank()) {
                editor.remove(KEY_WAKEUP_ALIAS_TOKEN)
            } else {
                editor.putString(KEY_WAKEUP_ALIAS_TOKEN, prefsValue.wakeupAliasToken)
            }
            editor.putLong(KEY_PUSH_SYNC_TS, prefsValue.lastPushSyncEpochMs)
            editor.apply()
        } catch (_: Exception) {
        }
    }

    fun hasPromptedFullScreenIntent(context: Context): Boolean {
        return try {
            synchronized(lock) {
                getSharedPrefs(context).getBoolean(KEY_FULL_SCREEN_INTENT_PROMPTED, false)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun markFullScreenIntentPrompted(context: Context) {
        try {
            synchronized(lock) {
                getSharedPrefs(context).edit()
                    .putBoolean(KEY_FULL_SCREEN_INTENT_PROMPTED, true)
                    .apply()
            }
        } catch (_: Exception) {
        }
    }
}

/**
 * Per-conversation chat notification settings (Mute schedule, Snapchat-style preview hiding,
 * and sound/vibration preference) persisted inside encrypted SharedPreferences and mirrored
 * to SQLCipher's conversations.is_muted flag.
 */
data class ChatNotificationConfig(
    val conversationId: String,
    val isMuted: Boolean = false,
    val mutedUntilEpochMs: Long = 0L,
    val hideMessageContent: Boolean = false,
    val soundEnabled: Boolean = true,
    val notifyOnMentions: Boolean = true
) {
    fun isEffectivelyMuted(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!isMuted) return false
        return mutedUntilEpochMs == Long.MAX_VALUE || mutedUntilEpochMs > nowMs || mutedUntilEpochMs == 0L
    }

    fun formatMuteStatus(nowMs: Long = System.currentTimeMillis()): String {
        if (!isEffectivelyMuted(nowMs)) return "Notifications active"
        if (mutedUntilEpochMs == Long.MAX_VALUE || mutedUntilEpochMs == 0L) {
            return "Muted until you unmute"
        }
        val remaining = (mutedUntilEpochMs - nowMs).coerceAtLeast(0L)
        val totalMinutes = ((remaining + 59_999L) / 60_000L).coerceAtLeast(1L)
        val days = totalMinutes / (60L * 24L)
        val hours = (totalMinutes / 60L) % 24L
        val minutes = totalMinutes % 60L
        return when {
            days > 0L -> "Muted • ${days}d ${hours}h left"
            hours > 0L && minutes > 0L -> "Muted • ${hours}h ${minutes}m left"
            hours > 0L -> "Muted • ${hours}h left"
            else -> "Muted • ${minutes}m left"
        }
    }
}

object ChatNotificationSettingsManager {

    private const val PREFS_FILE = "lithoq_chat_notification_prefs"
    private val lock = Any()

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    private fun getPrefs(context: Context): SharedPreferences {
        cachedPrefs?.let { return it }
        return synchronized(lock) {
            cachedPrefs ?: run {
                val created = FailClosedEncryptedPrefs.open(context.applicationContext, PREFS_FILE)
                cachedPrefs = created
                created
            }
        }
    }

    private fun keyPrefix(conversationId: String): String =
        java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(conversationId.toByteArray(java.nio.charset.StandardCharsets.UTF_8))

    fun getConfig(context: Context, conversationId: String): ChatNotificationConfig {
        if (conversationId.isBlank()) return ChatNotificationConfig(conversationId = "")
        return synchronized(lock) {
            val prefs = getPrefs(context)
            val prefix = keyPrefix(conversationId)
            val rawMuted = prefs.getBoolean("${prefix}_muted", false)
            val rawUntil = prefs.getLong("${prefix}_until", 0L)
            val hideContent = prefs.getBoolean("${prefix}_hide", false)
            val soundEnabled = prefs.getBoolean("${prefix}_sound", true)
            val notifyOnMentions = prefs.getBoolean("${prefix}_mentions", true)

            val now = System.currentTimeMillis()
            if (rawMuted && rawUntil in 1L until Long.MAX_VALUE && rawUntil <= now) {
                prefs.edit()
                    .putBoolean("${prefix}_muted", false)
                    .putLong("${prefix}_until", 0L)
                    .apply()
                syncMuteToDatabaseQuietly(context, conversationId, false)
                ChatNotificationConfig(
                    conversationId = conversationId,
                    isMuted = false,
                    mutedUntilEpochMs = 0L,
                    hideMessageContent = hideContent,
                    soundEnabled = soundEnabled,
                    notifyOnMentions = notifyOnMentions
                )
            } else {
                ChatNotificationConfig(
                    conversationId = conversationId,
                    isMuted = rawMuted,
                    mutedUntilEpochMs = rawUntil,
                    hideMessageContent = hideContent,
                    soundEnabled = soundEnabled,
                    notifyOnMentions = notifyOnMentions
                )
            }
        }
    }

    fun isChatMutedNow(context: Context, conversationId: String): Boolean {
        return getConfig(context, conversationId).isEffectivelyMuted()
    }

    fun setMutedForHours(context: Context, conversationId: String, hours: Int): ChatNotificationConfig {
        val until = if (hours <= 0) {
            Long.MAX_VALUE
        } else {
            System.currentTimeMillis() + TimeUnit.HOURS.toMillis(hours.toLong())
        }
        return updateConfig(context, conversationId) {
            it.copy(isMuted = true, mutedUntilEpochMs = until)
        }
    }

    fun unmuteChat(context: Context, conversationId: String): ChatNotificationConfig {
        return updateConfig(context, conversationId) {
            it.copy(isMuted = false, mutedUntilEpochMs = 0L)
        }
    }

    fun setHideMessageContent(
        context: Context,
        conversationId: String,
        hide: Boolean
    ): ChatNotificationConfig {
        return updateConfig(context, conversationId) {
            it.copy(hideMessageContent = hide)
        }
    }

    fun setSoundEnabled(
        context: Context,
        conversationId: String,
        enabled: Boolean
    ): ChatNotificationConfig {
        return updateConfig(context, conversationId) {
            it.copy(soundEnabled = enabled)
        }
    }

    fun setNotifyOnMentions(
        context: Context,
        conversationId: String,
        enabled: Boolean
    ): ChatNotificationConfig {
        return updateConfig(context, conversationId) {
            it.copy(notifyOnMentions = enabled)
        }
    }

    private fun updateConfig(
        context: Context,
        conversationId: String,
        transform: (ChatNotificationConfig) -> ChatNotificationConfig
    ): ChatNotificationConfig {
        if (conversationId.isBlank()) return ChatNotificationConfig(conversationId = "")
        val updated = synchronized(lock) {
            val current = getConfig(context, conversationId)
            val next = transform(current)
            val prefix = keyPrefix(conversationId)
            getPrefs(context).edit()
                .putBoolean("${prefix}_muted", next.isMuted)
                .putLong("${prefix}_until", next.mutedUntilEpochMs)
                .putBoolean("${prefix}_hide", next.hideMessageContent)
                .putBoolean("${prefix}_sound", next.soundEnabled)
                .putBoolean("${prefix}_mentions", next.notifyOnMentions)
                .apply()
            next
        }
        val effectiveMuted = updated.isEffectivelyMuted()
        syncMuteToDatabaseQuietly(context, conversationId, effectiveMuted)
        PushNotificationCoordinator.notifyChatMuteChanged(conversationId, effectiveMuted)
        return updated
    }

    private fun syncMuteToDatabaseQuietly(
        context: Context,
        conversationId: String,
        isMuted: Boolean
    ) {
        try {
            val db = app.platform.client.core.database.engine.LithoqDatabase
                .getInstance(context.applicationContext)
                .openWritableDatabase(context.applicationContext)
            app.platform.client.core.database.dao.ConversationDao(db)
                .setMuted(conversationId, isMuted)
        } catch (_: Throwable) {
        }
    }
}

/**
 * Controls how messages sent by locally blocked contacts appear inside shared TreeKEM groups.
 */
enum class BlockedGroupMessageMode(
    val storageValue: String,
    val label: String,
    val description: String
) {
    /**
     * Default: Collapse consecutive blocked messages per day into a red pill and hide sender identity until tapped.
     */
    FOLD_RED(
        storageValue = "FOLD_RED",
        label = "Fold into red pill",
        description = "Collapse blocked members' group messages quietly and reveal only when tapped"
    ),

    /**
     * Show blocked members' group messages inline with a red highlight bar, Block icon, and red @username badge.
     */
    ALWAYS_HIGHLIGHT_RED(
        storageValue = "ALWAYS_HIGHLIGHT_RED",
        label = "Always highlight in red",
        description = "Display blocked members' group messages directly with a red quarantine highlight"
    ),

    /**
     * Drop blocked members' group messages immediately on decryption before SQLCipher persistence.
     */
    STRICT_DROP(
        storageValue = "STRICT_DROP",
        label = "Drop in groups too",
        description = "Silently discard group messages sent by blocked users without storing them"
    );

    companion object {
        fun fromStorage(raw: String?): BlockedGroupMessageMode {
            return values().firstOrNull { it.storageValue.equals(raw, ignoreCase = true) } ?: FOLD_RED
        }
    }
}

/**
 * Persists and exposes the user's shared-group quarantine mode for blocked contacts.
 */
object BlockedGroupPolicyManager {
    private const val PREFS_FILE = "lithoq_notification_prefs"
    private const val KEY_GROUP_MODE = "blocked_group_message_mode"

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    private val _modeFlow = MutableStateFlow(BlockedGroupMessageMode.FOLD_RED)
    val modeFlow: StateFlow<BlockedGroupMessageMode> = _modeFlow.asStateFlow()

    private fun getPrefs(context: Context): SharedPreferences {
        cachedPrefs?.let { return it }
        synchronized(this) {
            cachedPrefs?.let { return it }
            val created = FailClosedEncryptedPrefs.open(context.applicationContext, PREFS_FILE)
            cachedPrefs = created
            return created
        }
    }

    fun observeMode(context: Context): StateFlow<BlockedGroupMessageMode> {
        getMode(context)
        return modeFlow
    }

    fun getMode(context: Context): BlockedGroupMessageMode {
        return try {
            val raw = getPrefs(context).getString(KEY_GROUP_MODE, BlockedGroupMessageMode.FOLD_RED.storageValue)
            val mode = BlockedGroupMessageMode.fromStorage(raw)
            _modeFlow.value = mode
            mode
        } catch (_: Throwable) {
            _modeFlow.value
        }
    }

    fun setMode(context: Context, mode: BlockedGroupMessageMode) {
        try {
            getPrefs(context).edit()
                .putString(KEY_GROUP_MODE, mode.storageValue)
                .apply()
            _modeFlow.value = mode
        } catch (_: Throwable) {
        }
    }
}
