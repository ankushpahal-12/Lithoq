package app.platform.client.repository

import android.content.Context
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.GroupPolicyDao
import app.platform.client.core.database.dao.MessageDao
import app.platform.client.core.database.dao.MessageReminderDao
import app.platform.client.core.database.dao.MessageReminderDisplayItem
import app.platform.client.core.database.dao.MessageReminderRecord
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.remainders.AlarmSchedulePrecision
import app.platform.client.core.database.remainders.ReminderAlarmScheduler
import app.platform.client.core.database.remainders.ReminderRepeatType
import app.platform.client.core.database.remainders.ReminderRuleCalculator
import app.platform.client.core.database.remainders.ReminderScheduleSpec
import app.platform.client.core.database.remainders.ReminderValidationResult
import app.platform.client.core.database.security.DatabaseAuthRequiredException
import app.platform.client.core.network.api.SovereignChunkCrypto
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import app.platform.client.core.session.SessionManager
import app.platform.client.core.text.LithoqRichTextCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.util.UUID

sealed class SaveReminderOutcome {
    data class Saved(
        val record: MessageReminderRecord,
        val precision: AlarmSchedulePrecision,
        val autoEnabledNotifications: Boolean = false
    ) : SaveReminderOutcome()

    data class Rejected(val reason: String) : SaveReminderOutcome()
}

data class SavedReminderUiItem(
    val reminderId: String,
    val messageId: String,
    val conversationId: String,
    val senderOrChatLabel: String,
    val previewText: String,
    val scheduleSummary: String,
    val repeatType: ReminderRepeatType,
    val intervalHours: Int,
    val triggerHour: Int,
    val triggerMinute: Int,
    val weekdaysMask: Int,
    val nextTriggerAtMs: Long,
    val expiresAtMs: Long,
    val isConfidential: Boolean
)

/**
 * Single repository coordinating encrypted SQLCipher `message_reminders` storage,
 * recurrence calculation, OS AlarmManager scheduling, and privacy-safe notifications.
 */
class ReminderRepository {

    companion object {
        private val instance = ReminderRepository()
        fun getInstance(): ReminderRepository = instance

        private const val PENDING_DONE_PREFS = "lithoq_reminder_pending_done"
        private const val KEY_PENDING_DONE_IDS = "pending_done_ids"
        private const val KEY_PENDING_SNOOZE_PREFIX = "pending_snooze_"

        private val _reminderUpdates = MutableSharedFlow<Long>(extraBufferCapacity = 8)
        val reminderUpdates: SharedFlow<Long> = _reminderUpdates.asSharedFlow()

        fun notifyRemindersChanged(timestampMs: Long = System.currentTimeMillis()) {
            _reminderUpdates.tryEmit(timestampMs)
        }

        internal fun formatPreviewSnippet(rawContent: String?, isConfidential: Boolean): String {
            if (isConfidential) return "Confidential chat reminder"
            val text = rawContent?.trim().orEmpty()
            if (text.isEmpty()) return "Message reminder"
            return when {
                SovereignChunkCrypto.isBurnedViewOnceText(text) -> "Opened attachment"
                SovereignChunkCrypto.isViewOnceDescriptor(text) -> "View-once attachment"
                PollWireCodec.isPollMessage(text) -> PollWireCodec.plainSummary(text)
                text.startsWith("[MEDIA:audio/", ignoreCase = true) -> "Voice note"
                text.startsWith("[MEDIA:image/", ignoreCase = true) -> "Photo"
                text.startsWith("[MEDIA:video/", ignoreCase = true) -> "Video"
                text.startsWith("[MEDIA:", ignoreCase = true) -> "Attachment"
                else -> LithoqRichTextCodec.plainText(text).replace('\n', ' ').take(140)
            }
        }
    }

    private val mutationMutex = Mutex()
    private val pendingDoneLock = Any()

    private fun markPendingDone(context: Context, reminderId: String) {
        if (reminderId.isBlank()) return
        runCatching {
            synchronized(pendingDoneLock) {
                val prefs = FailClosedEncryptedPrefs.open(context.applicationContext, PENDING_DONE_PREFS)
                val next = prefs.getStringSet(KEY_PENDING_DONE_IDS, emptySet())
                    ?.toMutableSet()
                    ?: mutableSetOf()
                next.add(reminderId)
                prefs.edit().putStringSet(KEY_PENDING_DONE_IDS, next).apply()
            }
        }
    }

    private fun clearPendingDone(context: Context, reminderId: String) {
        if (reminderId.isBlank()) return
        runCatching {
            synchronized(pendingDoneLock) {
                val prefs = FailClosedEncryptedPrefs.open(context.applicationContext, PENDING_DONE_PREFS)
                val existing = prefs.getStringSet(KEY_PENDING_DONE_IDS, null) ?: return@synchronized
                if (existing.contains(reminderId)) {
                    val next = existing.toMutableSet().apply { remove(reminderId) }
                    prefs.edit().putStringSet(KEY_PENDING_DONE_IDS, next).apply()
                }
            }
        }
    }

    private fun drainPendingDoneIds(context: Context): Set<String> {
        return runCatching {
            synchronized(pendingDoneLock) {
                val prefs = FailClosedEncryptedPrefs.open(context.applicationContext, PENDING_DONE_PREFS)
                val ids = prefs.getStringSet(KEY_PENDING_DONE_IDS, emptySet())
                    ?.toSet()
                    .orEmpty()
                if (ids.isNotEmpty()) {
                    prefs.edit().remove(KEY_PENDING_DONE_IDS).apply()
                }
                ids
            }
        }.getOrDefault(emptySet())
    }

    private fun markPendingSnooze(context: Context, reminderId: String, snoozedTriggerMs: Long) {
        if (reminderId.isBlank() || snoozedTriggerMs <= 0L) return
        runCatching {
            synchronized(pendingDoneLock) {
                val prefs = FailClosedEncryptedPrefs.open(context.applicationContext, PENDING_DONE_PREFS)
                prefs.edit().putLong("$KEY_PENDING_SNOOZE_PREFIX$reminderId", snoozedTriggerMs).apply()
            }
        }
    }

    private fun clearPendingSnooze(context: Context, reminderId: String) {
        if (reminderId.isBlank()) return
        runCatching {
            synchronized(pendingDoneLock) {
                val prefs = FailClosedEncryptedPrefs.open(context.applicationContext, PENDING_DONE_PREFS)
                val key = "$KEY_PENDING_SNOOZE_PREFIX$reminderId"
                if (prefs.contains(key)) {
                    prefs.edit().remove(key).apply()
                }
            }
        }
    }

    private fun drainPendingSnoozes(context: Context): Map<String, Long> {
        return runCatching {
            synchronized(pendingDoneLock) {
                val prefs = FailClosedEncryptedPrefs.open(context.applicationContext, PENDING_DONE_PREFS)
                val matches = prefs.all.entries.filter {
                    it.key.startsWith(KEY_PENDING_SNOOZE_PREFIX) && it.value is Long
                }
                if (matches.isEmpty()) return@synchronized emptyMap()
                val out = HashMap<String, Long>(matches.size)
                val editor = prefs.edit()
                matches.forEach { (key, value) ->
                    val reminderId = key.removePrefix(KEY_PENDING_SNOOZE_PREFIX)
                    val triggerMs = value as Long
                    if (reminderId.isNotBlank() && triggerMs > 0L) {
                        out[reminderId] = triggerMs
                    }
                    editor.remove(key)
                }
                editor.apply()
                out
            }
        }.getOrDefault(emptyMap())
    }

    suspend fun createOrUpdateReminder(
        context: Context,
        messageId: String,
        conversationId: String,
        spec: ReminderScheduleSpec,
        existingReminderId: String? = null
    ): SaveReminderOutcome = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            val nowMs = System.currentTimeMillis()
            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: DatabaseAuthRequiredException) {
                return@withLock SaveReminderOutcome.Rejected("Unlock encrypted storage before saving a reminder.")
            } catch (_: Throwable) {
                return@withLock SaveReminderOutcome.Rejected("Unable to open encrypted reminder storage.")
            }

            val message = MessageDao(db).getMessageById(messageId)
                ?: return@withLock SaveReminderOutcome.Rejected("Message is no longer available.")

            if (message.messageType == "VIEW_ONCE_BURNED" ||
                SovereignChunkCrypto.isBurnedViewOnceText(message.content) ||
                SovereignChunkCrypto.isViewOnceDescriptor(message.content)
            ) {
                return@withLock SaveReminderOutcome.Rejected("Reminders are disabled for View-Once attachments.")
            }

            if (message.expiresAt in 1L..nowMs) {
                return@withLock SaveReminderOutcome.Rejected("This disappearing message has already expired.")
            }

            val convConfidential = ConversationDao(db).isConfidential(conversationId)
            val groupConfidential = runCatching { GroupPolicyDao(db).getPolicies(conversationId).isConfidential }.getOrDefault(false)
            val isConfidential = message.isConfidential || convConfidential || groupConfidential

            val validation = ReminderRuleCalculator.computeInitialTriggerMs(
                spec = spec.copy(expiresAtMs = message.expiresAt),
                nowMs = nowMs
            )
            val triggerAtMs = when (validation) {
                is ReminderValidationResult.Valid -> validation.nextTriggerAtMs
                is ReminderValidationResult.BlockedByExpiry -> return@withLock SaveReminderOutcome.Rejected(validation.message)
                is ReminderValidationResult.InvalidRule -> return@withLock SaveReminderOutcome.Rejected(validation.message)
            }

            val dao = MessageReminderDao(db)
            val preservedExisting = existingReminderId
                ?.takeIf { it.isNotBlank() }
                ?.let { dao.getById(it) }
                ?.takeIf { it.messageId == messageId }
                ?: dao.getByMessageId(messageId)
            val reminderId = preservedExisting?.reminderId ?: UUID.randomUUID().toString()

            val record = MessageReminderRecord(
                reminderId = reminderId,
                messageId = messageId,
                conversationId = conversationId,
                repeatType = spec.repeatType.wireValue,
                intervalHours = spec.intervalHours.coerceIn(1, 72),
                triggerHour = spec.hour.coerceIn(0, 23),
                triggerMinute = spec.minute.coerceIn(0, 59),
                weekdaysMask = spec.weekdaysMask,
                nextTriggerAtMs = triggerAtMs,
                expiresAtMs = message.expiresAt,
                isConfidential = isConfidential,
                isEnabled = true,
                createdAtMs = preservedExisting?.createdAtMs ?: nowMs,
                updatedAtMs = nowMs
            )
            dao.upsert(record)
            clearPendingDone(appCtx, reminderId)
            clearPendingSnooze(appCtx, reminderId)

            val precision = ReminderAlarmScheduler.scheduleReminder(appCtx, reminderId, triggerAtMs)
            val autoEnabledNotifications = PushNotificationCoordinator.ensureNotificationsActiveForReminder(appCtx, nowMs)
            _reminderUpdates.tryEmit(nowMs)
            SaveReminderOutcome.Saved(record, precision, autoEnabledNotifications)
        }
    }

    suspend fun getSavedReminders(
        context: Context,
        conversationIdFilter: String? = null
    ): List<SavedReminderUiItem> = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            val nowMs = System.currentTimeMillis()
            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: Throwable) {
                return@withLock emptyList()
            }
            cleanupStaleAlarmsAndRows(appCtx, db, nowMs)
            val items = MessageReminderDao(db).getSavedDisplayItems(conversationIdFilter, nowMs)
            items.map { toUiItem(it, nowMs) }
        }
    }

    suspend fun getActiveReminderMessageIds(
        context: Context,
        conversationId: String
    ): Set<String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val db = try {
            LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
        } catch (_: Throwable) {
            return@withContext emptySet()
        }
        MessageReminderDao(db).getActiveMessageIdsForConversation(conversationId)
    }

    suspend fun getReminderForMessage(
        context: Context,
        messageId: String
    ): MessageReminderRecord? = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val db = try {
            LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
        } catch (_: Throwable) {
            return@withContext null
        }
        MessageReminderDao(db).getByMessageId(messageId)
    }

    suspend fun snoozeReminder(
        context: Context,
        reminderId: String,
        minutes: Int
    ): Boolean = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            val nowMs = System.currentTimeMillis()
            val snoozedTriggerMs = nowMs + minutes.coerceIn(1, 1440) * 60_000L

            SovereignNotificationChannels.cancelReminderNotification(appCtx, reminderId)

            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: DatabaseAuthRequiredException) {
                // Re-arm temporary snooze alarm even when DB is user-auth locked; display stays redacted on wake.
                markPendingSnooze(appCtx, reminderId, snoozedTriggerMs)
                ReminderAlarmScheduler.scheduleReminder(appCtx, reminderId, snoozedTriggerMs)
                return@withLock true
            } catch (_: Throwable) {
                return@withLock false
            }

            val dao = MessageReminderDao(db)
            val record = dao.getById(reminderId) ?: run {
                clearPendingSnooze(appCtx, reminderId)
                ReminderAlarmScheduler.cancelReminder(appCtx, reminderId)
                return@withLock false
            }
            if (record.expiresAtMs in 1L..snoozedTriggerMs) {
                clearPendingSnooze(appCtx, reminderId)
                dao.deleteById(reminderId)
                ReminderAlarmScheduler.cancelReminder(appCtx, reminderId)
                _reminderUpdates.tryEmit(nowMs)
                return@withLock false
            }

            clearPendingSnooze(appCtx, reminderId)
            dao.updateNextTrigger(reminderId, snoozedTriggerMs, nowMs)
            ReminderAlarmScheduler.scheduleReminder(appCtx, reminderId, snoozedTriggerMs)
            _reminderUpdates.tryEmit(nowMs)
            true
        }
    }

    suspend fun markReminderDone(context: Context, reminderId: String): Boolean =
        deleteReminder(context, reminderId)

    suspend fun deleteReminder(context: Context, reminderId: String): Boolean = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            ReminderAlarmScheduler.cancelReminder(appCtx, reminderId)
            SovereignNotificationChannels.cancelReminderNotification(appCtx, reminderId)
            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: DatabaseAuthRequiredException) {
                clearPendingSnooze(appCtx, reminderId)
                markPendingDone(appCtx, reminderId)
                return@withLock false
            } catch (_: Throwable) {
                clearPendingSnooze(appCtx, reminderId)
                markPendingDone(appCtx, reminderId)
                return@withLock false
            }
            clearPendingDone(appCtx, reminderId)
            clearPendingSnooze(appCtx, reminderId)
            val removed = MessageReminderDao(db).deleteById(reminderId)
            _reminderUpdates.tryEmit(System.currentTimeMillis())
            removed
        }
    }

    suspend fun cancelAllForConversation(context: Context, conversationId: String) = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: Throwable) {
                return@withLock
            }
            val dao = MessageReminderDao(db)
            dao.getRemindersForConversation(conversationId).forEach {
                ReminderAlarmScheduler.cancelReminder(appCtx, it.reminderId)
                SovereignNotificationChannels.cancelReminderNotification(appCtx, it.reminderId)
            }
            dao.deleteByConversationId(conversationId)
            _reminderUpdates.tryEmit(System.currentTimeMillis())
        }
    }

    suspend fun handleAlarmFired(context: Context, reminderId: String) = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            if (!SessionManager.getInstance(appCtx).isLoggedIn()) {
                ReminderAlarmScheduler.cancelAllAlarms(appCtx)
                return@withLock
            }

            val nowMs = System.currentTimeMillis()
            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: DatabaseAuthRequiredException) {
                // Device StrongBox validity expired in background: alert only if notifications are ON & quiet is OFF.
                SovereignNotificationChannels.postLockedVaultReminderFallbackNotification(appCtx, reminderId)
                return@withLock
            } catch (_: Throwable) {
                return@withLock
            }

            cleanupStaleAlarmsAndRows(appCtx, db, nowMs)
            handleAlarmFiredLocked(appCtx, MessageReminderDao(db), reminderId, nowMs)
        }
    }

    private fun handleAlarmFiredLocked(
        appCtx: Context,
        dao: MessageReminderDao,
        reminderId: String,
        nowMs: Long
    ) {
        val display = dao.getDisplayById(reminderId, nowMs)
        if (display == null) {
            ReminderAlarmScheduler.cancelReminder(appCtx, reminderId)
            SovereignNotificationChannels.cancelReminderNotification(appCtx, reminderId)
            return
        }

        val record = display.reminder
        val senderOrChat = when {
            record.isConfidential -> "Lithoq"
            display.isOutgoing -> "You \u2192 ${display.conversationTitle.orEmpty().ifBlank { "Chat" }}"
            !display.conversationTitle.isNullOrBlank() -> display.conversationTitle
            else -> display.senderDisplayName.orEmpty().ifBlank { "Chat" }
        }
        val snippet = formatPreviewSnippet(display.messageContent, record.isConfidential)
        val summary = ReminderRuleCalculator.formatScheduleSummary(record, nowMs)

        SovereignNotificationChannels.postMessageReminderNotification(
            context = appCtx,
            reminderId = record.reminderId,
            conversationId = record.conversationId,
            messageId = record.messageId,
            senderOrChatTitle = senderOrChat,
            messageSnippet = snippet,
            scheduleSummary = summary,
            isConfidential = record.isConfidential
        )

        val nextTriggerMs = ReminderRuleCalculator.computeNextOccurrenceAfterFire(record, nowMs)
        if (nextTriggerMs != null) {
            dao.updateNextTrigger(record.reminderId, nextTriggerMs, nowMs)
            ReminderAlarmScheduler.scheduleReminder(appCtx, record.reminderId, nextTriggerMs)
        } else {
            // Completed ONCE reminder or recurring series reached disappearing expiry: disable & untrack OS alarm
            dao.setEnabled(record.reminderId, false, nowMs)
            ReminderAlarmScheduler.cancelReminderKeepNotification(appCtx, record.reminderId)
        }
        _reminderUpdates.tryEmit(nowMs)
    }

    suspend fun rescheduleAllActiveReminders(context: Context) = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            if (!SessionManager.getInstance(appCtx).isLoggedIn()) {
                ReminderAlarmScheduler.cancelAllAlarms(appCtx)
                return@withLock
            }

            val nowMs = System.currentTimeMillis()
            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: Throwable) {
                // Normal if device booted and StrongBox biometric unlock hasn't occurred yet; MainActivity calls again post-unlock.
                return@withLock
            }

            cleanupStaleAlarmsAndRows(appCtx, db, nowMs)

            val dao = MessageReminderDao(db)
            val active = dao.getActiveReminders(nowMs)
            for (record in active) {
                if (record.nextTriggerAtMs <= nowMs) {
                    val repeatType = ReminderRepeatType.fromWire(record.repeatType)
                    if (repeatType == ReminderRepeatType.ONCE) {
                        // Missed during reboot/lock window while message is still valid -> process under existing lock
                        handleAlarmFiredLocked(appCtx, dao, record.reminderId, nowMs)
                    } else {
                        val nextFuture = ReminderRuleCalculator.computeNextOccurrenceAfterFire(record, nowMs)
                        if (nextFuture != null) {
                            dao.updateNextTrigger(record.reminderId, nextFuture, nowMs)
                            ReminderAlarmScheduler.scheduleReminder(appCtx, record.reminderId, nextFuture)
                        } else {
                            dao.setEnabled(record.reminderId, false, nowMs)
                            ReminderAlarmScheduler.cancelReminder(appCtx, record.reminderId)
                        }
                    }
                } else {
                    ReminderAlarmScheduler.scheduleReminder(appCtx, record.reminderId, record.nextTriggerAtMs)
                }
            }
            _reminderUpdates.tryEmit(nowMs)
        }
    }

    private fun cleanupStaleAlarmsAndRows(
        appCtx: Context,
        db: SQLiteDatabase,
        nowMs: Long
    ) {
        val dao = MessageReminderDao(db)
        val pendingDone = drainPendingDoneIds(appCtx)
        for (doneId in pendingDone) {
            ReminderAlarmScheduler.cancelReminder(appCtx, doneId)
            SovereignNotificationChannels.cancelReminderNotification(appCtx, doneId)
            dao.deleteById(doneId)
        }
        val pendingSnoozes = drainPendingSnoozes(appCtx)
        for ((snoozeId, triggerMs) in pendingSnoozes) {
            val rec = dao.getById(snoozeId)
            if (rec == null || (rec.expiresAtMs in 1L..triggerMs)) {
                dao.deleteById(snoozeId)
                ReminderAlarmScheduler.cancelReminder(appCtx, snoozeId)
            } else {
                dao.updateNextTrigger(snoozeId, triggerMs, nowMs)
            }
        }
        val expiredIds = dao.getExpiredOrOrphanedReminderIds(nowMs)
        for (id in expiredIds) {
            ReminderAlarmScheduler.cancelReminder(appCtx, id)
            SovereignNotificationChannels.cancelReminderNotification(appCtx, id)
        }
        if (expiredIds.isNotEmpty()) {
            dao.purgeExpiredAndOrphaned(nowMs)
        }
    }

    private fun toUiItem(item: MessageReminderDisplayItem, nowMs: Long): SavedReminderUiItem {
        val rec = item.reminder
        val senderLabel = when {
            rec.isConfidential -> "Confidential chat"
            item.isOutgoing -> "You \u2192 ${item.conversationTitle.orEmpty().ifBlank { "Chat" }}"
            !item.conversationTitle.isNullOrBlank() -> item.conversationTitle
            else -> item.senderDisplayName.orEmpty().ifBlank { "Chat" }
        }
        return SavedReminderUiItem(
            reminderId = rec.reminderId,
            messageId = rec.messageId,
            conversationId = rec.conversationId,
            senderOrChatLabel = senderLabel,
            previewText = formatPreviewSnippet(item.messageContent, rec.isConfidential),
            scheduleSummary = ReminderRuleCalculator.formatScheduleSummary(rec, nowMs),
            repeatType = ReminderRepeatType.fromWire(rec.repeatType),
            intervalHours = rec.intervalHours,
            triggerHour = rec.triggerHour,
            triggerMinute = rec.triggerMinute,
            weekdaysMask = rec.weekdaysMask,
            nextTriggerAtMs = rec.nextTriggerAtMs,
            expiresAtMs = rec.expiresAtMs,
            isConfidential = rec.isConfidential
        )
    }
}
