package app.platform.client.core.database.scheduled

import android.content.Context
import app.platform.client.core.database.dao.ScheduledMessageRecord
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class PreSealedOccurrence(
    val scheduleId: String,
    val occurrenceMs: Long,
    val conversationId: String,
    val peerAccountId: String,
    val isGroup: Boolean,
    val isConfidential: Boolean,
    val targetDeviceId: String,
    val groupMailboxHex: String? = null,
    val groupEpoch: Long = 0L,
    val wireSequenceNumber: Long = 0L,
    val didStepAsymmetricRatchet: Boolean = false,
    val sealedChunksBase64: List<String>,
    val sealedAtMs: Long,
    val repeatType: String = "ONCE",
    val weekdaysMask: Int = 0,
    val dayOfMonth: Int = 1,
    val triggerHour: Int = 9,
    val triggerMinute: Int = 0,
    val zoneId: String = "UTC",
    val endRule: String = "NEVER",
    val endDateMs: Long = 0L,
    val maxCount: Int = 0,
    val sentOrdinalAfterSend: Int = 1
)

@Serializable
data class SentWhileLockedReceipt(
    val scheduleId: String,
    val occurrenceMs: Long,
    val conversationId: String,
    val isGroup: Boolean,
    val isConfidential: Boolean,
    val processedAtMs: Long,
    val outcome: String,
    val resultNote: String,
    val sentOrdinalAfterSend: Int,
    val nextScheduledTriggerMs: Long,
    val nextStatus: String,
    val groupEpoch: Long = 0L,
    val wireSequenceNumber: Long = 0L,
    val didStepAsymmetricRatchet: Boolean = false
) {
    companion object {
        const val OUTCOME_SENT = "SENT"
        const val OUTCOME_SKIPPED_GRACE = "SKIPPED_GRACE"
    }
}

@Serializable
internal data class ScheduledVaultSnapshot(
    val preSealedBySchedule: Map<String, List<PreSealedOccurrence>> = emptyMap(),
    val pendingReceipts: List<SentWhileLockedReceipt> = emptyList(),
    val deliveredDedupeKeys: List<String> = emptyList(),
    val maxProcessedMsBySchedule: Map<String, Long> = emptyMap(),
    val scheduledTriggerHintMs: Long = 0L
)

/**
 * Pure Option A off-database vault stored inside hardware-backed [FailClosedEncryptedPrefs].
 *
 * Security invariants:
 * - Never persists plaintext scheduled message bodies outside SQLCipher (`scheduled_messages`).
 * - Stores ONLY pre-sealed E2EE wire frames (`SealedSenderEnvelope` / `TreeKEM`), non-PII
 *   occurrence metadata, idempotent delivery keys `(scheduleId:occurrenceMs)`, and locked-send
 *   reconciliation receipts (`SentWhileLockedReceipt`).
 * - Accessible in background workers after device unlock without requiring StrongBox's 300s
 *   biometric SQLCipher window.
 */
object ScheduledEnvelopeVault {

    private const val PREFS_FILE = "lithoq_scheduled_envelope_vault_v1"
    private const val KEY_VAULT_JSON = "vault_snapshot_json"
    private const val MAX_DEDUPE_KEYS = 500
    private const val MAX_PENDING_RECEIPTS = 250

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun replaceWindowForSchedule(
        context: Context,
        scheduleId: String,
        occurrences: List<PreSealedOccurrence>
    ) {
        synchronized(lock) {
            val current = readSnapshotLocked(context)
            val updated = reduceReplaceWindow(current, scheduleId, occurrences)
            writeSnapshotLocked(context, updated)
        }
    }

    fun getOccurrencesForSchedule(
        context: Context,
        scheduleId: String
    ): List<PreSealedOccurrence> {
        synchronized(lock) {
            return readSnapshotLocked(context).preSealedBySchedule[scheduleId].orEmpty()
        }
    }

    fun getDueOccurrences(
        context: Context,
        cutoffMs: Long = System.currentTimeMillis()
    ): List<PreSealedOccurrence> {
        synchronized(lock) {
            val snap = readSnapshotLocked(context)
            val dedupeSet = snap.deliveredDedupeKeys.toHashSet()
            return snap.preSealedBySchedule.values
                .flatten()
                .filter { it.occurrenceMs > 0L && it.occurrenceMs <= cutoffMs }
                .filter { it.occurrenceMs > (snap.maxProcessedMsBySchedule[it.scheduleId] ?: 0L) }
                .filter { !dedupeSet.contains(ScheduledRuleCalculator.dedupeKey(it.scheduleId, it.occurrenceMs)) }
                .sortedBy { it.occurrenceMs }
        }
    }

    fun isOccurrenceAlreadyDelivered(
        context: Context,
        scheduleId: String,
        occurrenceMs: Long
    ): Boolean {
        val key = ScheduledRuleCalculator.dedupeKey(scheduleId, occurrenceMs)
        synchronized(lock) {
            val snap = readSnapshotLocked(context)
            val highWaterMs = snap.maxProcessedMsBySchedule[scheduleId] ?: 0L
            return occurrenceMs <= highWaterMs || snap.deliveredDedupeKeys.contains(key)
        }
    }

    fun markOccurrenceDeliveredOrSkipped(
        context: Context,
        occurrence: PreSealedOccurrence,
        outcome: String,
        resultNote: String,
        processedAtMs: Long = System.currentTimeMillis(),
        recordReceiptForUnlockSync: Boolean = true
    ) {
        synchronized(lock) {
            val current = readSnapshotLocked(context)
            val updated = reduceConsumeOccurrence(
                state = current,
                occurrence = occurrence,
                outcome = outcome,
                resultNote = resultNote,
                processedAtMs = processedAtMs,
                recordReceiptForUnlockSync = recordReceiptForUnlockSync
            )
            writeSnapshotLocked(context, updated)
        }
    }

    fun markDedupeKeyDelivered(
        context: Context,
        scheduleId: String,
        occurrenceMs: Long
    ) {
        synchronized(lock) {
            val current = readSnapshotLocked(context)
            val key = ScheduledRuleCalculator.dedupeKey(scheduleId, occurrenceMs)
            val nextHighWater = current.maxProcessedMsBySchedule.toMutableMap()
            val prevHigh = nextHighWater[scheduleId] ?: 0L
            if (occurrenceMs > prevHigh) {
                nextHighWater[scheduleId] = occurrenceMs
            }
            val updated = current.copy(
                deliveredDedupeKeys = appendCappedDedupeKey(current.deliveredDedupeKeys, key),
                maxProcessedMsBySchedule = nextHighWater
            )
            writeSnapshotLocked(context, updated)
        }
    }

    fun drainPendingReceipts(context: Context): List<SentWhileLockedReceipt> {
        synchronized(lock) {
            val current = readSnapshotLocked(context)
            if (current.pendingReceipts.isEmpty()) return emptyList()
            val drained = current.pendingReceipts
            writeSnapshotLocked(context, current.copy(pendingReceipts = emptyList()))
            return drained
        }
    }

    fun peekPendingReceipts(context: Context): List<SentWhileLockedReceipt> {
        synchronized(lock) {
            return readSnapshotLocked(context).pendingReceipts
        }
    }

    fun removePendingReceipts(context: Context, committedDedupeKeys: Set<String>) {
        if (committedDedupeKeys.isEmpty()) return
        synchronized(lock) {
            val current = readSnapshotLocked(context)
            val remaining = current.pendingReceipts.filterNot {
                committedDedupeKeys.contains(ScheduledRuleCalculator.dedupeKey(it.scheduleId, it.occurrenceMs))
            }
            if (remaining.size != current.pendingReceipts.size) {
                writeSnapshotLocked(context, current.copy(pendingReceipts = remaining))
            }
        }
    }

    fun hasMorePreSealedAfter(context: Context, scheduleId: String, occurrenceMs: Long): Boolean {
        synchronized(lock) {
            val remaining = readSnapshotLocked(context).preSealedBySchedule[scheduleId].orEmpty()
            return remaining.any { it.occurrenceMs > occurrenceMs }
        }
    }

    fun removeSchedule(context: Context, scheduleId: String) {
        synchronized(lock) {
            val current = readSnapshotLocked(context)
            val hasPreSealed = current.preSealedBySchedule.containsKey(scheduleId)
            val hasHighWater = current.maxProcessedMsBySchedule.containsKey(scheduleId)
            if (!hasPreSealed && !hasHighWater) return
            val map = current.preSealedBySchedule.toMutableMap().apply { remove(scheduleId) }
            val highMap = current.maxProcessedMsBySchedule.toMutableMap().apply { remove(scheduleId) }
            writeSnapshotLocked(
                context,
                current.copy(preSealedBySchedule = map, maxProcessedMsBySchedule = highMap)
            )
        }
    }

    /**
     * Clamps the high-water processed timestamp if a user explicitly edits an existing rule
     * to a new future time earlier than an old deleted occurrence.
     */
    fun resetScheduleForEdit(context: Context, scheduleId: String, newNextTriggerAtMs: Long) {
        synchronized(lock) {
            val current = readSnapshotLocked(context)
            val map = current.preSealedBySchedule.toMutableMap().apply { remove(scheduleId) }
            val highMap = current.maxProcessedMsBySchedule.toMutableMap()
            val prevHigh = highMap[scheduleId]
            if (prevHigh != null && newNextTriggerAtMs > 0L && newNextTriggerAtMs <= prevHigh) {
                val clamped = (newNextTriggerAtMs - 1L).coerceAtLeast(0L)
                if (clamped == 0L) highMap.remove(scheduleId) else highMap[scheduleId] = clamped
            }
            writeSnapshotLocked(
                context,
                current.copy(preSealedBySchedule = map, maxProcessedMsBySchedule = highMap)
            )
        }
    }

    fun removeConversation(context: Context, conversationId: String) {
        synchronized(lock) {
            val current = readSnapshotLocked(context)
            val filteredPreSealed = current.preSealedBySchedule
                .mapValues { (_, list) -> list.filterNot { it.conversationId == conversationId } }
                .filterValues { it.isNotEmpty() }
            val filteredReceipts = current.pendingReceipts.filterNot { it.conversationId == conversationId }
            writeSnapshotLocked(
                context,
                current.copy(
                    preSealedBySchedule = filteredPreSealed,
                    pendingReceipts = filteredReceipts
                )
            )
        }
    }

    fun earliestPendingOccurrenceMs(context: Context): Long? {
        synchronized(lock) {
            val snap = readSnapshotLocked(context)
            val dedupeSet = snap.deliveredDedupeKeys.toHashSet()
            return snap.preSealedBySchedule.values
                .flatten()
                .asSequence()
                .filter { it.occurrenceMs > 0L }
                .filter { it.occurrenceMs > (snap.maxProcessedMsBySchedule[it.scheduleId] ?: 0L) }
                .filter { !dedupeSet.contains(ScheduledRuleCalculator.dedupeKey(it.scheduleId, it.occurrenceMs)) }
                .map { it.occurrenceMs }
                .minOrNull()
        }
    }

    fun getScheduledTriggerHintMs(context: Context): Long {
        synchronized(lock) {
            return readSnapshotLocked(context).scheduledTriggerHintMs
        }
    }

    fun setScheduledTriggerHintMs(context: Context, triggerAtMs: Long) {
        synchronized(lock) {
            val current = readSnapshotLocked(context)
            writeSnapshotLocked(
                context,
                current.copy(scheduledTriggerHintMs = triggerAtMs.coerceAtLeast(0L))
            )
        }
    }

    fun wipeAll(context: Context) {
        val appCtx = context.applicationContext
        synchronized(lock) {
            try {
                FailClosedEncryptedPrefs.open(appCtx, PREFS_FILE)
                    .edit()
                    .clear()
                    .commit()
            } catch (_: Exception) {
            }
            runCatching { appCtx.deleteSharedPreferences(PREFS_FILE) }
        }
    }

    internal fun reduceReplaceWindow(
        state: ScheduledVaultSnapshot,
        scheduleId: String,
        occurrences: List<PreSealedOccurrence>
    ): ScheduledVaultSnapshot {
        val dedupeSet = state.deliveredDedupeKeys.toHashSet()
        val highWaterMs = state.maxProcessedMsBySchedule[scheduleId] ?: 0L
        val cleanList = occurrences
            .filter { it.scheduleId == scheduleId && it.sealedChunksBase64.isNotEmpty() }
            .filter { it.occurrenceMs > highWaterMs }
            .filter { !dedupeSet.contains(ScheduledRuleCalculator.dedupeKey(it.scheduleId, it.occurrenceMs)) }
            .distinctBy { it.occurrenceMs }
            .sortedBy { it.occurrenceMs }
        val nextMap = state.preSealedBySchedule.toMutableMap()
        if (cleanList.isEmpty()) {
            nextMap.remove(scheduleId)
        } else {
            nextMap[scheduleId] = cleanList
        }
        return state.copy(preSealedBySchedule = nextMap)
    }

    internal fun reduceConsumeOccurrence(
        state: ScheduledVaultSnapshot,
        occurrence: PreSealedOccurrence,
        outcome: String,
        resultNote: String,
        processedAtMs: Long,
        recordReceiptForUnlockSync: Boolean
    ): ScheduledVaultSnapshot {
        val key = ScheduledRuleCalculator.dedupeKey(occurrence.scheduleId, occurrence.occurrenceMs)
        val nextDedupe = appendCappedDedupeKey(state.deliveredDedupeKeys, key)
        val nextHighWater = state.maxProcessedMsBySchedule.toMutableMap()
        val prevHigh = nextHighWater[occurrence.scheduleId] ?: 0L
        if (occurrence.occurrenceMs > prevHigh) {
            nextHighWater[occurrence.scheduleId] = occurrence.occurrenceMs
        }

        val isSent = outcome == SentWhileLockedReceipt.OUTCOME_SENT
        val remainingRaw = state.preSealedBySchedule[occurrence.scheduleId]
            .orEmpty()
            .filter { it.occurrenceMs > maxOf(occurrence.occurrenceMs, prevHigh) }
            .sortedBy { it.occurrenceMs }
        // If this occurrence was skipped over the 1h grace window, adjust subsequent pre-sealed
        // ordinals down by 1 so COUNT end rules accurately track real sends rather than skips.
        val remainingList = if (isSent) {
            remainingRaw
        } else {
            remainingRaw.map { item ->
                item.copy(sentOrdinalAfterSend = (item.sentOrdinalAfterSend - 1).coerceAtLeast(1))
            }
        }

        val nextMap = state.preSealedBySchedule.toMutableMap()
        if (remainingList.isEmpty()) {
            nextMap.remove(occurrence.scheduleId)
        } else {
            nextMap[occurrence.scheduleId] = remainingList
        }

        val sentAfter = if (isSent) {
            occurrence.sentOrdinalAfterSend
        } else {
            (occurrence.sentOrdinalAfterSend - 1).coerceAtLeast(0)
        }

        val nextTriggerInWindow = remainingList.firstOrNull()?.occurrenceMs ?: 0L
        val computedNextTrigger = nextTriggerInWindow.takeIf { it > 0L } ?: run {
            val repeat = ScheduledRepeatType.fromWire(occurrence.repeatType)
            val endRule = ScheduledEndRule.fromWire(occurrence.endRule)
            ScheduledRuleCalculator.computeNextOccurrenceAfter(
                repeatType = repeat,
                weekdaysMask = occurrence.weekdaysMask,
                dayOfMonth = occurrence.dayOfMonth,
                hour = occurrence.triggerHour,
                minute = occurrence.triggerMinute,
                zoneId = ScheduledRuleCalculator.safeZoneId(occurrence.zoneId),
                endRule = endRule,
                endDateMs = occurrence.endDateMs,
                maxCount = occurrence.maxCount,
                newSentCountAfterOccurrence = sentAfter,
                anchorMs = maxOf(occurrence.occurrenceMs, processedAtMs)
            ) ?: 0L
        }

        val nextStatus = if (computedNextTrigger > 0L) {
            ScheduledMessageRecord.STATUS_ACTIVE
        } else {
            ScheduledMessageRecord.STATUS_ENDED
        }

        val nextReceipts = if (recordReceiptForUnlockSync) {
            val receipt = SentWhileLockedReceipt(
                scheduleId = occurrence.scheduleId,
                occurrenceMs = occurrence.occurrenceMs,
                conversationId = occurrence.conversationId,
                isGroup = occurrence.isGroup,
                isConfidential = occurrence.isConfidential,
                processedAtMs = processedAtMs,
                outcome = outcome,
                resultNote = resultNote,
                sentOrdinalAfterSend = sentAfter,
                nextScheduledTriggerMs = computedNextTrigger,
                nextStatus = nextStatus,
                groupEpoch = occurrence.groupEpoch,
                wireSequenceNumber = occurrence.wireSequenceNumber,
                didStepAsymmetricRatchet = occurrence.didStepAsymmetricRatchet
            )
            (state.pendingReceipts.filterNot {
                it.scheduleId == occurrence.scheduleId && it.occurrenceMs == occurrence.occurrenceMs
            } + receipt).takeLast(MAX_PENDING_RECEIPTS)
        } else {
            state.pendingReceipts
        }

        return state.copy(
            preSealedBySchedule = nextMap,
            pendingReceipts = nextReceipts,
            deliveredDedupeKeys = nextDedupe,
            maxProcessedMsBySchedule = nextHighWater
        )
    }

    private fun appendCappedDedupeKey(existing: List<String>, key: String): List<String> {
        if (existing.contains(key)) return existing
        val updated = existing + key
        return if (updated.size > MAX_DEDUPE_KEYS) updated.takeLast(MAX_DEDUPE_KEYS) else updated
    }

    private fun readSnapshotLocked(context: Context): ScheduledVaultSnapshot {
        val prefs = FailClosedEncryptedPrefs.open(context.applicationContext, PREFS_FILE)
        val raw = prefs.getString(KEY_VAULT_JSON, null)?.takeIf { it.isNotBlank() }
            ?: return ScheduledVaultSnapshot()
        return try {
            json.decodeFromString<ScheduledVaultSnapshot>(raw)
        } catch (_: SerializationException) {
            ScheduledVaultSnapshot()
        } catch (_: IllegalArgumentException) {
            ScheduledVaultSnapshot()
        }
    }

    private fun writeSnapshotLocked(context: Context, snapshot: ScheduledVaultSnapshot) {
        val encoded = json.encodeToString(snapshot)
        FailClosedEncryptedPrefs.open(context.applicationContext, PREFS_FILE)
            .edit()
            .putString(KEY_VAULT_JSON, encoded)
            .commit()
    }
}
