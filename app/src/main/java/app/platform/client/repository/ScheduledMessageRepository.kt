package app.platform.client.repository

import android.content.Context
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.GroupDao
import app.platform.client.core.database.dao.GroupMemberDao
import app.platform.client.core.database.dao.GroupPolicyDao
import app.platform.client.core.database.dao.MessageDao
import app.platform.client.core.database.dao.PeerIdentityTrustDao
import app.platform.client.core.database.dao.RatchetSessionDao
import app.platform.client.core.database.dao.ScheduledMessageDao
import app.platform.client.core.database.dao.ScheduledMessageDisplayItem
import app.platform.client.core.database.dao.ScheduledMessageRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.scheduled.DueExecutionAction
import app.platform.client.core.database.scheduled.PreSealedOccurrence
import app.platform.client.core.database.scheduled.ScheduledEndRule
import app.platform.client.core.database.scheduled.ScheduledEnvelopeVault
import app.platform.client.core.database.scheduled.ScheduledRepeatType
import app.platform.client.core.database.scheduled.ScheduledRuleCalculator
import app.platform.client.core.database.scheduled.ScheduledRuleSpec
import app.platform.client.core.database.scheduled.ScheduledSendScheduler
import app.platform.client.core.database.scheduled.ScheduledValidationResult
import app.platform.client.core.database.scheduled.SentWhileLockedReceipt
import app.platform.client.core.database.security.DatabaseAuthRequiredException
import app.platform.client.core.crypto.ratchet.GroupEpochState
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.core.session.SessionManager
import app.platform.client.core.text.LithoqRichTextCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

sealed class SaveScheduledOutcome {
    data class Saved(
        val record: ScheduledMessageRecord,
        val preSealedCount: Int,
        val autoEnabledNotifications: Boolean = false
    ) : SaveScheduledOutcome()

    data class Rejected(val reason: String) : SaveScheduledOutcome()
}

data class SavedScheduledUiItem(
    val scheduleId: String,
    val conversationId: String,
    val peerAccountId: String,
    val conversationTitle: String,
    val displayPreviewText: String,
    val isConfidential: Boolean,
    val isConfidentialMasked: Boolean,
    val isGroup: Boolean,
    val repeatType: ScheduledRepeatType,
    val repeatBadge: String,
    val nextSendLabel: String,
    val nextTriggerAtMs: Long,
    val weekdaysMask: Int,
    val dayOfMonth: Int,
    val triggerHour: Int,
    val triggerMinute: Int,
    val zoneId: String,
    val endRule: ScheduledEndRule,
    val endDateMs: Long,
    val maxCount: Int,
    val sentCount: Int,
    val status: String,
    val lastResult: String,
    val rawEditableContent: String
)

/**
 * Coordinates SQLCipher `scheduled_messages` storage, Option A rolling pre-sealed E2EE envelopes
 * ([ScheduledEnvelopeVault]), persisted `JobScheduler` wakeups ([ScheduledSendScheduler]), dual
 * unlocked/locked execution paths, unlock reconciliation, and privacy-redacted notifications.
 */
class ScheduledMessageRepository {

    companion object {
        private val instance = ScheduledMessageRepository()
        fun getInstance(): ScheduledMessageRepository = instance

        private val _scheduledUpdates = MutableSharedFlow<Long>(extraBufferCapacity = 8)
        val scheduledUpdates: SharedFlow<Long> = _scheduledUpdates.asSharedFlow()

        fun notifyScheduledChanged(timestampMs: Long = System.currentTimeMillis()) {
            _scheduledUpdates.tryEmit(timestampMs)
        }
    }

    private val mutationMutex = Mutex()
    private val repoScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val messageRepo by lazy { MessageRepository() }

    suspend fun createOrUpdateScheduledMessage(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        spec: ScheduledRuleSpec,
        existingScheduleId: String? = null
    ): SaveScheduledOutcome = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            val nowMs = System.currentTimeMillis()
            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: DatabaseAuthRequiredException) {
                return@withLock SaveScheduledOutcome.Rejected("Unlock encrypted storage before scheduling messages.")
            } catch (_: Throwable) {
                return@withLock SaveScheduledOutcome.Rejected("Unable to open encrypted schedule storage.")
            }

            val rawIsGroup = conversationId.startsWith("group_") || peerAccountId.startsWith("group_")
            val (effectiveConvId, effectivePeerId) = if (!rawIsGroup &&
                (conversationId.startsWith("peer_", ignoreCase = true) ||
                    peerAccountId.startsWith("peer_", ignoreCase = true))
            ) {
                messageRepo.healLegacyPeerConversation(appCtx, conversationId, peerAccountId)
            } else {
                conversationId to peerAccountId
            }
            val isGroup = rawIsGroup || effectiveConvId.startsWith("group_") || effectivePeerId.startsWith("group_")

            val blockReason = validateChatEligibility(db, appCtx, effectiveConvId, effectivePeerId, isGroup)?.userError
            if (blockReason != null) {
                return@withLock SaveScheduledOutcome.Rejected(blockReason)
            }

            val dao = ScheduledMessageDao(db)
            val existing = existingScheduleId
                ?.takeIf { it.isNotBlank() }
                ?.let { dao.getById(it) }

            if (existing == null &&
                dao.getActiveCountForConversation(effectiveConvId) >= ScheduledRuleCalculator.MAX_ACTIVE_RULES_PER_CHAT
            ) {
                return@withLock SaveScheduledOutcome.Rejected(
                    "Limit of ${ScheduledRuleCalculator.MAX_ACTIVE_RULES_PER_CHAT} scheduled rules reached for this chat."
                )
            }

            val validation = ScheduledRuleCalculator.validateAndComputeInitialTrigger(
                spec = spec.copy(isGroup = isGroup),
                nowMs = nowMs
            )
            val valid = when (validation) {
                is ScheduledValidationResult.Valid -> validation
                is ScheduledValidationResult.InvalidRule ->
                    return@withLock SaveScheduledOutcome.Rejected(validation.message)
            }

            val maxCount = if (spec.endRule == ScheduledEndRule.COUNT && spec.repeatType != ScheduledRepeatType.ONCE) {
                spec.maxCount.coerceIn(1, ScheduledRuleCalculator.MAX_COUNT_LIMIT)
            } else {
                0
            }
            if (existing != null && maxCount > 0 && maxCount <= existing.sentCount) {
                return@withLock SaveScheduledOutcome.Rejected(
                    "Max sends ($maxCount) must be greater than ${existing.sentCount} already sent."
                )
            }

            val convConfidential = ConversationDao(db).isConfidential(effectiveConvId) ||
                (isGroup && runCatching { GroupPolicyDao(db).getPolicies(effectiveConvId).isConfidential }.getOrDefault(false))

            val scheduleId = existing?.scheduleId ?: UUID.randomUUID().toString()
            val nextLastSentMs = if (existing != null) {
                minOf(existing.lastSentOccurrenceMs, (valid.firstTriggerAtMs - 1L).coerceAtLeast(0L))
            } else {
                0L
            }

            val record = ScheduledMessageRecord(
                scheduleId = scheduleId,
                conversationId = effectiveConvId,
                peerAccountId = effectivePeerId,
                content = spec.content.trim(),
                repeatType = spec.repeatType.wireValue,
                weekdaysMask = spec.weekdaysMask,
                dayOfMonth = spec.dayOfMonth.coerceIn(1, 31),
                triggerHour = spec.hour.coerceIn(0, 23),
                triggerMinute = spec.minute.coerceIn(0, 59),
                zoneId = spec.zoneId.id,
                endRule = spec.endRule.wireValue,
                endDateMs = valid.normalizedEndDateMs,
                maxCount = maxCount,
                sentCount = existing?.sentCount ?: 0,
                nextTriggerAtMs = valid.firstTriggerAtMs,
                lastSentOccurrenceMs = nextLastSentMs,
                status = ScheduledMessageRecord.STATUS_ACTIVE,
                lastResult = if (existing != null) "Edited" else "Pending",
                isConfidential = convConfidential,
                isGroup = isGroup,
                createdAtMs = existing?.createdAtMs ?: nowMs,
                updatedAtMs = nowMs
            )

            dao.upsert(record)
            if (existing != null) {
                ScheduledEnvelopeVault.resetScheduleForEdit(appCtx, scheduleId, valid.firstTriggerAtMs)
            }
            val preSealedCount = runCatching {
                preSealWindowForRecord(appCtx, db, record, nowMs)
            }.getOrDefault(0)
            rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = true)

            val autoEnabledNotifications = PushNotificationCoordinator.ensureNotificationsActiveForReminder(appCtx, nowMs)
            SovereignNotificationChannels.cancelScheduledNotification(appCtx, "$scheduleId:replenish")
            notifyScheduledChanged(nowMs)
            SaveScheduledOutcome.Saved(
                record = record,
                preSealedCount = preSealedCount,
                autoEnabledNotifications = autoEnabledNotifications
            )
        }
    }

    suspend fun getSavedScheduledMessages(
        context: Context,
        conversationIdFilter: String? = null
    ): List<SavedScheduledUiItem> = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            val nowMs = System.currentTimeMillis()
            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: Throwable) {
                return@withLock emptyList()
            }
            reconcileReceiptsInsideDb(appCtx, db, nowMs)
            val dao = ScheduledMessageDao(db)
            val items = dao.getDisplayItems(conversationIdFilter)
            val isGlobalView = conversationIdFilter.isNullOrBlank()
            items.map { toUiItem(it, isGlobalView = isGlobalView, nowMs = nowMs) }
        }
    }

    suspend fun getActiveScheduledForConversation(
        context: Context,
        conversationId: String
    ): List<SavedScheduledUiItem> = withContext(Dispatchers.IO) {
        getSavedScheduledMessages(context, conversationIdFilter = conversationId)
            .filter { it.status == ScheduledMessageRecord.STATUS_ACTIVE }
    }

    suspend fun getScheduleById(context: Context, scheduleId: String): ScheduledMessageRecord? = withContext(Dispatchers.IO) {
        try {
            val db = LithoqDatabase.getInstance(context.applicationContext).openWritableDatabase(context.applicationContext)
            ScheduledMessageDao(db).getById(scheduleId)
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun pauseSchedule(context: Context, scheduleId: String): Boolean = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            val nowMs = System.currentTimeMillis()
            val db = runCatching { LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx) }.getOrNull()
                ?: return@withLock false
            val dao = ScheduledMessageDao(db)
            val existing = dao.getById(scheduleId) ?: return@withLock false
            val ok = dao.updateScheduleState(
                scheduleId = scheduleId,
                status = ScheduledMessageRecord.STATUS_PAUSED,
                lastResult = "Paused by user",
                updatedAtMs = nowMs
            )
            ScheduledEnvelopeVault.removeSchedule(appCtx, scheduleId)
            rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = true)
            notifyScheduledChanged(nowMs)
            ok
        }
    }

    suspend fun resumeSchedule(context: Context, scheduleId: String): SaveScheduledOutcome = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            val nowMs = System.currentTimeMillis()
            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: DatabaseAuthRequiredException) {
                return@withLock SaveScheduledOutcome.Rejected("Unlock encrypted storage to resume schedule.")
            } catch (_: Throwable) {
                return@withLock SaveScheduledOutcome.Rejected("Unable to open encrypted schedule storage.")
            }

            val dao = ScheduledMessageDao(db)
            val existing = dao.getById(scheduleId)
                ?: return@withLock SaveScheduledOutcome.Rejected("Scheduled message not found.")

            val eligibilityError = validateChatEligibility(
                db = db,
                context = appCtx,
                conversationId = existing.conversationId,
                peerAccountId = existing.peerAccountId,
                isGroup = existing.isGroup
            )?.userError
            if (eligibilityError != null) {
                return@withLock SaveScheduledOutcome.Rejected(eligibilityError)
            }

            val nextTrigger = if (existing.nextTriggerAtMs > nowMs) {
                existing.nextTriggerAtMs
            } else {
                ScheduledRuleCalculator.computeNextOccurrenceAfter(
                    repeatType = ScheduledRepeatType.fromWire(existing.repeatType),
                    weekdaysMask = existing.weekdaysMask,
                    dayOfMonth = existing.dayOfMonth,
                    hour = existing.triggerHour,
                    minute = existing.triggerMinute,
                    zoneId = ScheduledRuleCalculator.safeZoneId(existing.zoneId),
                    endRule = ScheduledEndRule.fromWire(existing.endRule),
                    endDateMs = existing.endDateMs,
                    maxCount = existing.maxCount,
                    newSentCountAfterOccurrence = existing.sentCount,
                    anchorMs = nowMs
                ) ?: return@withLock SaveScheduledOutcome.Rejected("This schedule has no remaining future occurrences.")
            }

            val updated = existing.copy(
                nextTriggerAtMs = nextTrigger,
                status = ScheduledMessageRecord.STATUS_ACTIVE,
                lastResult = "Resumed",
                updatedAtMs = nowMs
            )
            dao.upsert(updated)
            ScheduledEnvelopeVault.resetScheduleForEdit(appCtx, scheduleId, nextTrigger)
            val preSealedCount = runCatching {
                preSealWindowForRecord(appCtx, db, updated, nowMs)
            }.getOrDefault(0)
            rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = true)
            SovereignNotificationChannels.cancelScheduledNotification(appCtx, "$scheduleId:replenish")
            notifyScheduledChanged(nowMs)
            SaveScheduledOutcome.Saved(updated, preSealedCount = preSealedCount)
        }
    }

    suspend fun skipNextOccurrence(context: Context, scheduleId: String): Boolean = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            val nowMs = System.currentTimeMillis()
            val db = runCatching { LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx) }.getOrNull()
                ?: return@withLock false
            val dao = ScheduledMessageDao(db)
            val existing = dao.getById(scheduleId) ?: return@withLock false
            if (existing.status != ScheduledMessageRecord.STATUS_ACTIVE) return@withLock false

            val nextAfterSkip = ScheduledRuleCalculator.computeNextOccurrenceAfterSkip(existing, nowMs)
            val nextStatus = if (nextAfterSkip != null && nextAfterSkip > 0L) {
                ScheduledMessageRecord.STATUS_ACTIVE
            } else {
                ScheduledMessageRecord.STATUS_ENDED
            }
            val updated = existing.copy(
                nextTriggerAtMs = nextAfterSkip ?: 0L,
                status = nextStatus,
                lastResult = "Skipped next send",
                updatedAtMs = nowMs
            )
            dao.upsert(updated)
            if (nextAfterSkip != null && nextAfterSkip > 0L) {
                ScheduledEnvelopeVault.resetScheduleForEdit(appCtx, scheduleId, nextAfterSkip)
                runCatching { preSealWindowForRecord(appCtx, db, updated, nowMs) }
            } else {
                ScheduledEnvelopeVault.removeSchedule(appCtx, scheduleId)
            }
            rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = true)
            notifyScheduledChanged(nowMs)
            true
        }
    }

    suspend fun deleteSchedule(context: Context, scheduleId: String): Boolean = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            val nowMs = System.currentTimeMillis()
            val db = runCatching { LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx) }.getOrNull()
                ?: return@withLock false
            val dao = ScheduledMessageDao(db)
            val ok = dao.deleteById(scheduleId)
            ScheduledEnvelopeVault.removeSchedule(appCtx, scheduleId)
            SovereignNotificationChannels.cancelScheduledNotification(appCtx, scheduleId)
            SovereignNotificationChannels.cancelScheduledNotification(appCtx, "$scheduleId:replenish")
            rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = true)
            notifyScheduledChanged(nowMs)
            ok
        }
    }

    suspend fun onSystemClockOrBootEvent(context: Context) {
        processDueSchedules(context)
    }

    suspend fun reconcileAndRescheduleOnUnlock(context: Context) = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            if (!SessionManager.getInstance(appCtx).isLoggedIn()) {
                return@withLock
            }
            val nowMs = System.currentTimeMillis()
            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: Throwable) {
                return@withLock
            }
            val changed = reconcileReceiptsInsideDb(appCtx, db, nowMs)
            val dao = ScheduledMessageDao(db)
            dao.getActiveSchedules().forEach { rec ->
                if (ScheduledEnvelopeVault.getOccurrencesForSchedule(appCtx, rec.scheduleId).isEmpty() &&
                    rec.nextTriggerAtMs > nowMs - ScheduledRuleCalculator.GRACE_WINDOW_MS
                ) {
                    preSealWindowForRecord(appCtx, db, rec, nowMs)
                }
            }
            rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = true)
            if (changed) {
                notifyScheduledChanged(nowMs)
            }
        }
    }

    /**
     * Executes any due scheduled messages via SQLCipher when unlocked (< 300s), or transparently
     * via Option A pre-sealed E2EE envelopes in [ScheduledEnvelopeVault] when SQLCipher is locked.
     */
    suspend fun processDueSchedules(context: Context): Boolean = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val appCtx = context.applicationContext
            if (!SessionManager.getInstance(appCtx).isLoggedIn()) {
                ScheduledSendScheduler.cancelAll(appCtx)
                return@withLock false
            }
            val nowMs = System.currentTimeMillis()
            val db = try {
                LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
            } catch (_: DatabaseAuthRequiredException) {
                return@withLock processDuePreSealedLocked(appCtx, nowMs)
            } catch (_: Throwable) {
                return@withLock processDuePreSealedLocked(appCtx, nowMs)
            }

            reconcileReceiptsInsideDb(appCtx, db, nowMs)

            val dao = ScheduledMessageDao(db)
            val dueRules = dao.getDueActiveSchedules(nowMs)
            var earliestNetworkRetryTargetMs: Long? = null
            var earliestNetworkRetryDeadlineRemainingMs: Long? = null

            for (record in dueRules) {
                val targetMs = record.nextTriggerAtMs
                if (targetMs <= 0L) continue

                val chatError = validateChatEligibility(
                    db = db,
                    context = appCtx,
                    conversationId = record.conversationId,
                    peerAccountId = record.peerAccountId,
                    isGroup = record.isGroup
                )
                if (chatError != null) {
                    if (chatError == ChatEligibilityError.SAFETY_NUMBER_CHANGED) {
                        dao.pauseActiveSchedulesForConversation(record.conversationId, chatError.recordReason, nowMs)
                        ScheduledEnvelopeVault.removeConversation(appCtx, record.conversationId)
                        SovereignNotificationChannels.postScheduledMessageNotification(
                            context = appCtx,
                            scheduleId = record.scheduleId,
                            conversationId = record.conversationId,
                            event = SovereignNotificationChannels.ScheduledNotificationEvent.PAUSED_KEY_CHANGE,
                            peerTitle = resolvePeerTitle(db, record.conversationId),
                            isConfidential = record.isConfidential
                        )
                    } else {
                        dao.failActiveSchedulesForConversation(record.conversationId, chatError.recordReason, nowMs)
                        ScheduledEnvelopeVault.removeConversation(appCtx, record.conversationId)
                        SovereignNotificationChannels.postScheduledMessageNotification(
                            context = appCtx,
                            scheduleId = record.scheduleId,
                            conversationId = record.conversationId,
                            event = SovereignNotificationChannels.ScheduledNotificationEvent.FAILED_UNAVAILABLE,
                            peerTitle = resolvePeerTitle(db, record.conversationId),
                            isConfidential = record.isConfidential
                        )
                    }
                    continue
                }

                if (record.lastSentOccurrenceMs >= targetMs ||
                    ScheduledEnvelopeVault.isOccurrenceAlreadyDelivered(appCtx, record.scheduleId, targetMs)
                ) {
                    val repairNext = ScheduledRuleCalculator.computeNextOccurrenceAfterSend(
                        record = record,
                        sentOccurrenceMs = targetMs,
                        newSentCount = record.sentCount,
                        referenceNowMs = nowMs
                    )
                    dao.recordOccurrenceDelivery(
                        scheduleId = record.scheduleId,
                        occurrenceMs = targetMs,
                        newSentCount = record.sentCount,
                        nextTriggerAtMs = repairNext ?: 0L,
                        newStatus = if (repairNext != null) ScheduledMessageRecord.STATUS_ACTIVE else ScheduledMessageRecord.STATUS_ENDED,
                        lastResult = record.lastResult,
                        updatedAtMs = nowMs
                    )
                    continue
                }

                val peerTitle = resolvePeerTitle(db, record.conversationId)
                when (ScheduledRuleCalculator.classifyDueExecution(targetMs, nowMs)) {
                    DueExecutionAction.NOT_DUE_YET -> Unit

                    DueExecutionAction.SKIP_MISSED_OVER_GRACE -> {
                        val nextAfterSkip = ScheduledRuleCalculator.computeNextOccurrenceAfter(
                            repeatType = ScheduledRepeatType.fromWire(record.repeatType),
                            weekdaysMask = record.weekdaysMask,
                            dayOfMonth = record.dayOfMonth,
                            hour = record.triggerHour,
                            minute = record.triggerMinute,
                            zoneId = ScheduledRuleCalculator.safeZoneId(record.zoneId),
                            endRule = ScheduledEndRule.fromWire(record.endRule),
                            endDateMs = record.endDateMs,
                            maxCount = record.maxCount,
                            newSentCountAfterOccurrence = record.sentCount,
                            anchorMs = nowMs
                        )
                        val updatedStatus = if (nextAfterSkip != null && nextAfterSkip > 0L) {
                            ScheduledMessageRecord.STATUS_ACTIVE
                        } else {
                            ScheduledMessageRecord.STATUS_ENDED
                        }
                        dao.recordOccurrenceDelivery(
                            scheduleId = record.scheduleId,
                            occurrenceMs = targetMs,
                            newSentCount = record.sentCount,
                            nextTriggerAtMs = nextAfterSkip ?: 0L,
                            newStatus = updatedStatus,
                            lastResult = "Skipped (missed > 1h)",
                            updatedAtMs = nowMs
                        )
                        ScheduledEnvelopeVault.getOccurrencesForSchedule(appCtx, record.scheduleId)
                            .firstOrNull { it.occurrenceMs == targetMs }
                            ?.let { occ ->
                                ScheduledEnvelopeVault.markOccurrenceDeliveredOrSkipped(
                                    context = appCtx,
                                    occurrence = occ,
                                    outcome = SentWhileLockedReceipt.OUTCOME_SKIPPED_GRACE,
                                    resultNote = "Skipped (missed > 1h)",
                                    processedAtMs = nowMs,
                                    recordReceiptForUnlockSync = false
                                )
                            }
                            ?: ScheduledEnvelopeVault.markDedupeKeyDelivered(appCtx, record.scheduleId, targetMs)

                        dao.getById(record.scheduleId)?.let { fresh ->
                            preSealWindowForRecord(appCtx, db, fresh, nowMs)
                        }
                        SovereignNotificationChannels.postScheduledMessageNotification(
                            context = appCtx,
                            scheduleId = record.scheduleId,
                            conversationId = record.conversationId,
                            event = SovereignNotificationChannels.ScheduledNotificationEvent.SKIPPED_GRACE,
                            peerTitle = peerTitle,
                            isConfidential = record.isConfidential
                        )
                    }

                    DueExecutionAction.SEND_NOW -> {
                        if (!NetworkModule.isOnline(appCtx)) {
                            val remGrace = (targetMs + ScheduledRuleCalculator.GRACE_WINDOW_MS) - nowMs
                            if (remGrace > 15_000L) {
                                val backoffDelay = ScheduledRuleCalculator.computeProgressiveNetworkRetryDelayMs(nowMs - targetMs)
                                val retryAt = nowMs + minOf(backoffDelay, remGrace)
                                earliestNetworkRetryTargetMs = listOfNotNull(earliestNetworkRetryTargetMs, retryAt).minOrNull()
                                earliestNetworkRetryDeadlineRemainingMs = listOfNotNull(earliestNetworkRetryDeadlineRemainingMs, remGrace).minOrNull()
                            }
                            continue
                        }

                        val matchingPreSealed = ScheduledEnvelopeVault
                            .getOccurrencesForSchedule(appCtx, record.scheduleId)
                            .firstOrNull { it.occurrenceMs == targetMs }
                            ?.takeIf { isPreSealedCompatibleWithLiveDb(db, record, it) }

                        val transmitted = if (matchingPreSealed != null) {
                            val ok = messageRepo.transmitPreSealedScheduledOccurrence(appCtx, matchingPreSealed)
                            if (ok) {
                                val currentAccountId = SessionManager.getInstance(appCtx).getAccountId() ?: "local_user"
                                messageRepo.advanceLocalCryptoAfterLockedPreSealedSend(
                                    db = db,
                                    peerAccountId = record.peerAccountId,
                                    isGroup = record.isGroup,
                                    wireSequenceNumber = matchingPreSealed.wireSequenceNumber,
                                    groupEpoch = matchingPreSealed.groupEpoch,
                                    didStepAsymmetricRatchet = matchingPreSealed.didStepAsymmetricRatchet
                                )
                                messageRepo.insertScheduledSentMessageRecord(
                                    db = db,
                                    conversationId = record.conversationId,
                                    peerAccountId = record.peerAccountId,
                                    content = record.content,
                                    sentAtMs = nowMs,
                                    sequenceNumber = matchingPreSealed.wireSequenceNumber,
                                    isConfidential = record.isConfidential,
                                    isGroup = record.isGroup,
                                    currentAccountId = currentAccountId
                                )
                                ScheduledEnvelopeVault.markOccurrenceDeliveredOrSkipped(
                                    context = appCtx,
                                    occurrence = matchingPreSealed,
                                    outcome = SentWhileLockedReceipt.OUTCOME_SENT,
                                    resultNote = "Sent ${formatTimeOnly(nowMs, record.zoneId)}",
                                    processedAtMs = nowMs,
                                    recordReceiptForUnlockSync = false
                                )
                                true
                            } else {
                                false
                            }
                        } else {
                            val sentMsg = messageRepo.sendScheduledMessageNowLockedDb(
                                context = appCtx,
                                db = db,
                                record = record,
                                sentAtMs = nowMs
                            )
                            if (sentMsg != null) {
                                ScheduledEnvelopeVault.markDedupeKeyDelivered(appCtx, record.scheduleId, targetMs)
                                true
                            } else {
                                false
                            }
                        }

                        if (!transmitted) {
                            val remGrace = (targetMs + ScheduledRuleCalculator.GRACE_WINDOW_MS) - nowMs
                            if (remGrace > 15_000L) {
                                val backoffDelay = ScheduledRuleCalculator.computeProgressiveNetworkRetryDelayMs(nowMs - targetMs)
                                val retryAt = nowMs + minOf(backoffDelay, remGrace)
                                earliestNetworkRetryTargetMs = listOfNotNull(earliestNetworkRetryTargetMs, retryAt).minOrNull()
                                earliestNetworkRetryDeadlineRemainingMs = listOfNotNull(earliestNetworkRetryDeadlineRemainingMs, remGrace).minOrNull()
                            }
                            continue
                        }

                        val newSentCount = record.sentCount + 1
                        val nextAfterSend = ScheduledRuleCalculator.computeNextOccurrenceAfterSend(
                            record = record,
                            sentOccurrenceMs = targetMs,
                            newSentCount = newSentCount,
                            referenceNowMs = nowMs
                        )
                        val newStatus = if (nextAfterSend != null && nextAfterSend > 0L) {
                            ScheduledMessageRecord.STATUS_ACTIVE
                        } else {
                            ScheduledMessageRecord.STATUS_ENDED
                        }
                        dao.recordOccurrenceDelivery(
                            scheduleId = record.scheduleId,
                            occurrenceMs = targetMs,
                            newSentCount = newSentCount,
                            nextTriggerAtMs = nextAfterSend ?: 0L,
                            newStatus = newStatus,
                            lastResult = "Sent ${formatTimeOnly(nowMs, record.zoneId)}",
                            updatedAtMs = nowMs
                        )
                        dao.getById(record.scheduleId)?.let { refreshed ->
                            if (refreshed.status == ScheduledMessageRecord.STATUS_ACTIVE) {
                                preSealWindowForRecord(appCtx, db, refreshed, nowMs)
                            } else {
                                ScheduledEnvelopeVault.removeSchedule(appCtx, refreshed.scheduleId)
                            }
                        }
                        SovereignNotificationChannels.postScheduledMessageNotification(
                            context = appCtx,
                            scheduleId = record.scheduleId,
                            conversationId = record.conversationId,
                            event = SovereignNotificationChannels.ScheduledNotificationEvent.SENT,
                            peerTitle = peerTitle,
                            messageSnippet = record.content,
                            isConfidential = record.isConfidential
                        )
                    }
                }
            }

            val retryTarget = earliestNetworkRetryTargetMs
            val retryRem = earliestNetworkRetryDeadlineRemainingMs
            val earliestDbNext = dao.getEarliestActiveTriggerMs()
            val earliestVaultNext = ScheduledEnvelopeVault.earliestPendingOccurrenceMs(appCtx)
            val nextRegular = listOfNotNull(earliestDbNext, earliestVaultNext)
                .filter { it > nowMs }
                .minOrNull()

            if (retryTarget != null && retryRem != null) {
                if (nextRegular != null && nextRegular <= retryTarget) {
                    ScheduledSendScheduler.scheduleNextAt(appCtx, nextRegular, nowMs, forceReschedule = true)
                } else {
                    ScheduledSendScheduler.scheduleWaitForNetworkRetry(
                        context = appCtx,
                        remainingGraceMs = retryRem,
                        minDelayMs = (retryTarget - nowMs).coerceAtLeast(15_000L)
                    )
                }
            } else {
                rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = true)
            }
            notifyScheduledChanged(nowMs)
            true
        }
    }

    private suspend fun processDuePreSealedLocked(context: Context, nowMs: Long): Boolean {
        val dueOccurrences = ScheduledEnvelopeVault.getDueOccurrences(context, cutoffMs = nowMs)
        if (dueOccurrences.isEmpty()) {
            ScheduledSendScheduler.scheduleNextAt(
                context = context,
                triggerAtMs = ScheduledEnvelopeVault.earliestPendingOccurrenceMs(context),
                nowMs = nowMs,
                forceReschedule = true
            )
            return true
        }

        var earliestRetryTargetMs: Long? = null
        var earliestRetryRemMs: Long? = null
        for (occ in dueOccurrences) {
            when (ScheduledRuleCalculator.classifyDueExecution(occ.occurrenceMs, nowMs)) {
                DueExecutionAction.NOT_DUE_YET -> Unit

                DueExecutionAction.SKIP_MISSED_OVER_GRACE -> {
                    ScheduledEnvelopeVault.markOccurrenceDeliveredOrSkipped(
                        context = context,
                        occurrence = occ,
                        outcome = SentWhileLockedReceipt.OUTCOME_SKIPPED_GRACE,
                        resultNote = "Skipped (missed > 1h)",
                        processedAtMs = nowMs,
                        recordReceiptForUnlockSync = true
                    )
                    SovereignNotificationChannels.postScheduledMessageNotification(
                        context = context,
                        scheduleId = occ.scheduleId,
                        conversationId = occ.conversationId,
                        event = SovereignNotificationChannels.ScheduledNotificationEvent.SKIPPED_GRACE,
                        isConfidential = occ.isConfidential
                    )
                    maybeNotifyReplenishNeededAfterLockedConsume(context, occ)
                }

                DueExecutionAction.SEND_NOW -> {
                    if (!NetworkModule.isOnline(context)) {
                        val rem = (occ.occurrenceMs + ScheduledRuleCalculator.GRACE_WINDOW_MS) - nowMs
                        if (rem > 15_000L) {
                            val backoffDelay = ScheduledRuleCalculator.computeProgressiveNetworkRetryDelayMs(nowMs - occ.occurrenceMs)
                            val retryAt = nowMs + minOf(backoffDelay, rem)
                            earliestRetryTargetMs = listOfNotNull(earliestRetryTargetMs, retryAt).minOrNull()
                            earliestRetryRemMs = listOfNotNull(earliestRetryRemMs, rem).minOrNull()
                        }
                        continue
                    }

                    val sentOk = messageRepo.transmitPreSealedScheduledOccurrence(context, occ)
                    if (!sentOk) {
                        val rem = (occ.occurrenceMs + ScheduledRuleCalculator.GRACE_WINDOW_MS) - nowMs
                        if (rem > 15_000L) {
                            val backoffDelay = ScheduledRuleCalculator.computeProgressiveNetworkRetryDelayMs(nowMs - occ.occurrenceMs)
                            val retryAt = nowMs + minOf(backoffDelay, rem)
                            earliestRetryTargetMs = listOfNotNull(earliestRetryTargetMs, retryAt).minOrNull()
                            earliestRetryRemMs = listOfNotNull(earliestRetryRemMs, rem).minOrNull()
                        }
                        continue
                    }

                    ScheduledEnvelopeVault.markOccurrenceDeliveredOrSkipped(
                        context = context,
                        occurrence = occ,
                        outcome = SentWhileLockedReceipt.OUTCOME_SENT,
                        resultNote = "Sent while locked",
                        processedAtMs = nowMs,
                        recordReceiptForUnlockSync = true
                    )
                    SovereignNotificationChannels.postScheduledMessageNotification(
                        context = context,
                        scheduleId = occ.scheduleId,
                        conversationId = occ.conversationId,
                        event = SovereignNotificationChannels.ScheduledNotificationEvent.SENT,
                        isConfidential = occ.isConfidential
                    )
                    maybeNotifyReplenishNeededAfterLockedConsume(context, occ)
                }
            }
        }

        val nextVault = ScheduledEnvelopeVault.earliestPendingOccurrenceMs(context)
        if (earliestRetryTargetMs != null && earliestRetryRemMs != null) {
            if (nextVault != null && nextVault > nowMs && nextVault <= earliestRetryTargetMs) {
                ScheduledSendScheduler.scheduleNextAt(context, nextVault, nowMs, forceReschedule = true)
            } else {
                ScheduledSendScheduler.scheduleWaitForNetworkRetry(
                    context = context,
                    remainingGraceMs = earliestRetryRemMs,
                    minDelayMs = (earliestRetryTargetMs - nowMs).coerceAtLeast(15_000L)
                )
            }
        } else {
            ScheduledSendScheduler.scheduleNextAt(
                context = context,
                triggerAtMs = nextVault,
                nowMs = nowMs,
                forceReschedule = true
            )
        }
        return true
    }

    private fun maybeNotifyReplenishNeededAfterLockedConsume(context: Context, occ: PreSealedOccurrence) {
        val lastReceipt = ScheduledEnvelopeVault.peekPendingReceipts(context)
            .firstOrNull { it.scheduleId == occ.scheduleId && it.occurrenceMs == occ.occurrenceMs }
        val hasMorePreSealed = ScheduledEnvelopeVault.hasMorePreSealedAfter(context, occ.scheduleId, occ.occurrenceMs)
        if (!hasMorePreSealed && lastReceipt?.nextStatus == ScheduledMessageRecord.STATUS_ACTIVE) {
            SovereignNotificationChannels.postScheduledMessageNotification(
                context = context,
                scheduleId = occ.scheduleId,
                conversationId = occ.conversationId,
                event = SovereignNotificationChannels.ScheduledNotificationEvent.REPLENISH_NEEDED,
                isConfidential = occ.isConfidential
            )
        }
    }

    private suspend fun reconcileReceiptsInsideDb(
        context: Context,
        db: SQLiteDatabase,
        nowMs: Long
    ): Boolean {
        val receipts = ScheduledEnvelopeVault.peekPendingReceipts(context)
            .sortedBy { it.occurrenceMs }
        if (receipts.isEmpty()) return false

        val dao = ScheduledMessageDao(db)
        val currentAccountId = SessionManager.getInstance(context).getAccountId() ?: "local_user"
        val processedKeys = HashSet<String>(receipts.size)
        var anyApplied = false

        db.beginTransaction()
        try {
            for (receipt in receipts) {
                val receiptKey = ScheduledRuleCalculator.dedupeKey(receipt.scheduleId, receipt.occurrenceMs)
                val record = dao.getById(receipt.scheduleId)
                if (record == null) {
                    processedKeys.add(receiptKey)
                    continue
                }
                val isSent = receipt.outcome == SentWhileLockedReceipt.OUTCOME_SENT
                val nextSentCount = if (isSent) record.sentCount + 1 else record.sentCount
                val nextTrigger = if (receipt.nextScheduledTriggerMs > 0L) {
                    receipt.nextScheduledTriggerMs
                } else {
                    ScheduledRuleCalculator.computeNextOccurrenceAfterSend(
                        record = record,
                        sentOccurrenceMs = receipt.occurrenceMs,
                        newSentCount = nextSentCount,
                        referenceNowMs = maxOf(nowMs, receipt.processedAtMs)
                    ) ?: 0L
                }
                val nextStatus = if (nextTrigger > 0L) {
                    ScheduledMessageRecord.STATUS_ACTIVE
                } else {
                    ScheduledMessageRecord.STATUS_ENDED
                }
                val applied = dao.recordOccurrenceDelivery(
                    scheduleId = record.scheduleId,
                    occurrenceMs = receipt.occurrenceMs,
                    newSentCount = nextSentCount,
                    nextTriggerAtMs = nextTrigger,
                    newStatus = nextStatus,
                    lastResult = receipt.resultNote,
                    updatedAtMs = nowMs
                )
                if (applied) {
                    anyApplied = true
                    if (isSent) {
                        messageRepo.advanceLocalCryptoAfterLockedPreSealedSend(
                            db = db,
                            peerAccountId = record.peerAccountId,
                            isGroup = record.isGroup,
                            wireSequenceNumber = receipt.wireSequenceNumber,
                            groupEpoch = receipt.groupEpoch,
                            didStepAsymmetricRatchet = receipt.didStepAsymmetricRatchet
                        )
                        messageRepo.insertScheduledSentMessageRecord(
                            db = db,
                            conversationId = record.conversationId,
                            peerAccountId = record.peerAccountId,
                            content = record.content,
                            sentAtMs = receipt.processedAtMs,
                            sequenceNumber = receipt.wireSequenceNumber,
                            isConfidential = record.isConfidential,
                            isGroup = record.isGroup,
                            currentAccountId = currentAccountId
                        )
                    }
                }
                processedKeys.add(receiptKey)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        // Remove committed receipts only AFTER SQLCipher transaction commits cleanly
        ScheduledEnvelopeVault.removePendingReceipts(context, processedKeys)
        return anyApplied
    }

    internal fun onConversationCryptoAdvancedAsync(
        context: Context,
        conversationId: String
    ) {
        val appCtx = context.applicationContext
        repoScope.launch {
            mutationMutex.withLock {
                val db = runCatching {
                    LithoqDatabase.getInstance(appCtx).openWritableDatabase(appCtx)
                }.getOrNull() ?: return@withLock
                val nowMs = System.currentTimeMillis()
                val activeRules = ScheduledMessageDao(db).getSchedulesForConversation(conversationId, activeOnly = true)
                if (activeRules.isEmpty()) return@withLock
                for (rule in activeRules) {
                    preSealWindowForRecord(appCtx, db, rule, nowMs)
                }
                rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = false)
            }
        }
    }

    internal suspend fun onConversationCryptoAdvanced(
        context: Context,
        db: SQLiteDatabase,
        conversationId: String
    ) {
        val appCtx = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val activeRules = ScheduledMessageDao(db).getSchedulesForConversation(conversationId, activeOnly = true)
        if (activeRules.isEmpty()) return
        for (rule in activeRules) {
            preSealWindowForRecord(appCtx, db, rule, nowMs)
        }
        rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = false)
    }

    internal fun onConfidentialPolicyUpdatedSyncAndResealAsync(
        context: Context,
        db: SQLiteDatabase,
        conversationId: String,
        isConfidential: Boolean
    ) {
        val appCtx = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val dao = ScheduledMessageDao(db)
        val updatedCount = dao.updateConfidentialForConversation(conversationId, isConfidential, nowMs)
        if (updatedCount <= 0) return
        // Immediately purge any stale pre-sealed envelopes before re-sealing asynchronously
        // so non-confidential frames never escape if Confidential Chat just turned ON.
        ScheduledEnvelopeVault.removeConversation(appCtx, conversationId)
        notifyScheduledChanged(nowMs)
        onConversationCryptoAdvancedAsync(appCtx, conversationId)
    }

    internal suspend fun onConfidentialPolicyUpdated(
        context: Context,
        db: SQLiteDatabase,
        conversationId: String,
        isConfidential: Boolean
    ) {
        onConfidentialPolicyUpdatedSyncAndResealAsync(context, db, conversationId, isConfidential)
    }

    internal fun onSafetyNumberChangedInDb(
        context: Context,
        db: SQLiteDatabase,
        conversationId: String
    ) {
        val appCtx = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val dao = ScheduledMessageDao(db)
        val affected = dao.getSchedulesForConversation(conversationId, activeOnly = true)
        if (affected.isEmpty()) return
        dao.pauseActiveSchedulesForConversation(conversationId, "Paused: safety number changed", nowMs)
        ScheduledEnvelopeVault.removeConversation(appCtx, conversationId)
        val peerTitle = resolvePeerTitle(db, conversationId)
        affected.firstOrNull()?.let { first ->
            SovereignNotificationChannels.postScheduledMessageNotification(
                context = appCtx,
                scheduleId = first.scheduleId,
                conversationId = conversationId,
                event = SovereignNotificationChannels.ScheduledNotificationEvent.PAUSED_KEY_CHANGE,
                peerTitle = peerTitle,
                isConfidential = first.isConfidential
            )
        }
        rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = true)
        notifyScheduledChanged(nowMs)
    }

    internal fun onConversationBlockedOrLeft(
        context: Context,
        db: SQLiteDatabase,
        conversationId: String,
        reason: String
    ) {
        val appCtx = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val dao = ScheduledMessageDao(db)
        val affected = dao.getSchedulesForConversation(conversationId, activeOnly = false)
            .filter { it.status == ScheduledMessageRecord.STATUS_ACTIVE || it.status == ScheduledMessageRecord.STATUS_PAUSED }
        if (affected.isEmpty()) return
        dao.failActiveSchedulesForConversation(conversationId, reason, nowMs)
        ScheduledEnvelopeVault.removeConversation(appCtx, conversationId)
        val peerTitle = resolvePeerTitle(db, conversationId)
        affected.firstOrNull()?.let { first ->
            SovereignNotificationChannels.postScheduledMessageNotification(
                context = appCtx,
                scheduleId = first.scheduleId,
                conversationId = conversationId,
                event = SovereignNotificationChannels.ScheduledNotificationEvent.FAILED_UNAVAILABLE,
                peerTitle = peerTitle,
                isConfidential = first.isConfidential
            )
        }
        rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = true)
        notifyScheduledChanged(nowMs)
    }

    internal fun onConversationDeleted(
        context: Context,
        db: SQLiteDatabase,
        conversationId: String
    ) {
        val appCtx = context.applicationContext
        val nowMs = System.currentTimeMillis()
        ScheduledMessageDao(db).deleteByConversationId(conversationId)
        ScheduledEnvelopeVault.removeConversation(appCtx, conversationId)
        rescheduleEarliestJob(appCtx, db, nowMs, forceReschedule = true)
        notifyScheduledChanged(nowMs)
    }

    private suspend fun preSealWindowForRecord(
        context: Context,
        db: SQLiteDatabase,
        record: ScheduledMessageRecord,
        nowMs: Long
    ): Int {
        if (record.status != ScheduledMessageRecord.STATUS_ACTIVE) {
            ScheduledEnvelopeVault.removeSchedule(context, record.scheduleId)
            return 0
        }
        val windowLimit = when {
            record.repeatType == ScheduledRepeatType.ONCE.wireValue -> ScheduledRuleCalculator.MAX_PRE_SEALED_WINDOW_ONCE
            record.isGroup -> 2
            else -> ScheduledRuleCalculator.MAX_PRE_SEALED_WINDOW_RECURRING
        }
        val upcoming = ScheduledRuleCalculator.computeUpcomingOccurrences(
            record = record,
            maxOccurrences = windowLimit,
            nowMs = nowMs
        )
        if (upcoming.isEmpty()) {
            ScheduledEnvelopeVault.removeSchedule(context, record.scheduleId)
            return 0
        }
        val preSealed = runCatching {
            messageRepo.preSealScheduledOccurrences(context, db, record, upcoming)
        }.getOrDefault(emptyList())
        ScheduledEnvelopeVault.replaceWindowForSchedule(context, record.scheduleId, preSealed)
        return preSealed.size
    }

    private fun isPreSealedCompatibleWithLiveDb(
        db: SQLiteDatabase,
        record: ScheduledMessageRecord,
        occ: PreSealedOccurrence
    ): Boolean {
        val liveConf = record.isConfidential ||
            ConversationDao(db).isConfidential(record.conversationId) ||
            (record.isGroup && runCatching { GroupPolicyDao(db).getPolicies(record.conversationId).isConfidential }.getOrDefault(false))
        if (occ.isConfidential != liveConf) return false
        if (record.isGroup) {
            val session = RatchetSessionDao(db).getSession(record.peerAccountId) ?: return false
            val epoch = runCatching {
                val st = GroupEpochState.deserialize(session.serializedSnapshot)
                try { st.epoch } finally { st.zeroize() }
            }.getOrNull() ?: return false
            if (occ.groupEpoch != epoch) return false
        } else if (RatchetSessionDao(db).getSession(record.peerAccountId) == null) {
            // When unlocked for a brand-new 1:1 peer, prefer live PQXDH initiation so
            // RatchetSessionRecord persists into SQLCipher for future recurring sends.
            return false
        }
        return true
    }

    private fun rescheduleEarliestJob(
        context: Context,
        db: SQLiteDatabase,
        nowMs: Long,
        forceReschedule: Boolean
    ) {
        val earliestDb = ScheduledMessageDao(db).getEarliestActiveTriggerMs()
        ScheduledSendScheduler.scheduleEarliestFromVaultOrDb(
            context = context,
            earliestDbTriggerMs = earliestDb,
            nowMs = nowMs,
            forceReschedule = forceReschedule
        )
    }

    private enum class ChatEligibilityError(
        val userError: String,
        val recordReason: String
    ) {
        GROUP_MISSING("Group conversation not found.", "Failed: group removed"),
        LEFT_GROUP("You left this group.", "Failed: left group"),
        NOT_GROUP_MEMBER("You are no longer a member of this group.", "Failed: left group"),
        BLOCKED("Cannot schedule a message to a blocked contact.", "Failed: recipient blocked"),
        SAFETY_NUMBER_CHANGED("Verify the updated Safety Number before scheduling.", "Paused: safety number changed")
    }

    private fun validateChatEligibility(
        db: SQLiteDatabase,
        context: Context,
        conversationId: String,
        peerAccountId: String,
        isGroup: Boolean
    ): ChatEligibilityError? {
        if (isGroup) {
            val grp = GroupDao(db).getGroup(conversationId) ?: return ChatEligibilityError.GROUP_MISSING
            if (grp.isArchived) return ChatEligibilityError.LEFT_GROUP
            val me = SessionManager.getInstance(context).getAccountId().orEmpty()
            val roster = GroupMemberDao(db).getMembersForGroup(conversationId)
            if (roster.isNotEmpty() && roster.none {
                    it.accountId.equals(me, ignoreCase = true) ||
                        it.accountId.equals("self", ignoreCase = true)
                }
            ) {
                return ChatEligibilityError.NOT_GROUP_MEMBER
            }
        } else {
            val conv = ConversationDao(db).getConversation(conversationId)
            if (MessageDao(db).isUserBlocked(peerAccountId, conv?.peerUsername)) {
                return ChatEligibilityError.BLOCKED
            }
            if (PeerIdentityTrustDao(db).getPeerTrust(peerAccountId)?.keyChangedUnverified == true) {
                return ChatEligibilityError.SAFETY_NUMBER_CHANGED
            }
        }
        return null
    }

    private fun resolvePeerTitle(db: SQLiteDatabase, conversationId: String): String {
        val conv = ConversationDao(db).getConversation(conversationId)
        val group = if (conversationId.startsWith("group_")) GroupDao(db).getGroup(conversationId) else null
        return conv?.peerDisplayName?.takeIf { it.isNotBlank() }
            ?: group?.groupName?.takeIf { it.isNotBlank() }
            ?: conversationId
    }

    private fun toUiItem(
        item: ScheduledMessageDisplayItem,
        isGlobalView: Boolean,
        nowMs: Long
    ): SavedScheduledUiItem {
        val rec = item.schedule
        val maskContent = isGlobalView && rec.isConfidential
        val preview = if (maskContent) {
            "Confidential scheduled message"
        } else {
            LithoqRichTextCodec.plainText(rec.content).trim().replace('\n', ' ').take(160)
        }
        val zone = ScheduledRuleCalculator.safeZoneId(rec.zoneId)
        return SavedScheduledUiItem(
            scheduleId = rec.scheduleId,
            conversationId = rec.conversationId,
            peerAccountId = rec.peerAccountId,
            conversationTitle = item.conversationTitle,
            displayPreviewText = preview,
            isConfidential = rec.isConfidential,
            isConfidentialMasked = maskContent,
            isGroup = rec.isGroup,
            repeatType = ScheduledRepeatType.fromWire(rec.repeatType),
            repeatBadge = ScheduledRuleCalculator.formatRepeatBadge(rec),
            nextSendLabel = if (rec.status == ScheduledMessageRecord.STATUS_ACTIVE && rec.nextTriggerAtMs > 0L) {
                "Next send: ${ScheduledRuleCalculator.formatNextSendLabel(rec.nextTriggerAtMs, ZoneId.systemDefault(), nowMs)}"
            } else {
                rec.status.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
            },
            nextTriggerAtMs = rec.nextTriggerAtMs,
            weekdaysMask = rec.weekdaysMask,
            dayOfMonth = rec.dayOfMonth,
            triggerHour = rec.triggerHour,
            triggerMinute = rec.triggerMinute,
            zoneId = rec.zoneId,
            endRule = ScheduledEndRule.fromWire(rec.endRule),
            endDateMs = rec.endDateMs,
            maxCount = rec.maxCount,
            sentCount = rec.sentCount,
            status = rec.status,
            lastResult = rec.lastResult,
            rawEditableContent = if (maskContent) "" else LithoqRichTextCodec.plainText(rec.content)
        )
    }

    private fun formatTimeOnly(epochMs: Long, rawZoneId: String): String {
        val zdt = ZonedDateTime.ofInstant(
            Instant.ofEpochMilli(epochMs),
            ScheduledRuleCalculator.safeZoneId(rawZoneId)
        )
        return zdt.format(DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.getDefault()))
    }
}
