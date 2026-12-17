package app.platform.client.core.database.dao

import android.content.ContentValues
import android.database.Cursor
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class ScheduledMessageRecord(
    val scheduleId: String,
    val conversationId: String,
    val peerAccountId: String,
    val content: String,
    val repeatType: String = "ONCE",
    val weekdaysMask: Int = 0,
    val dayOfMonth: Int = 1,
    val triggerHour: Int = 9,
    val triggerMinute: Int = 0,
    val zoneId: String = "UTC",
    val endRule: String = "NEVER",
    val endDateMs: Long = 0L,
    val maxCount: Int = 0,
    val sentCount: Int = 0,
    val nextTriggerAtMs: Long,
    val lastSentOccurrenceMs: Long = 0L,
    val status: String = STATUS_ACTIVE,
    val lastResult: String = "Pending",
    val isConfidential: Boolean = false,
    val isGroup: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    companion object {
        const val STATUS_ACTIVE = "ACTIVE"
        const val STATUS_PAUSED = "PAUSED"
        const val STATUS_ENDED = "ENDED"
        const val STATUS_FAILED = "FAILED"
    }
}

data class ScheduledMessageDisplayItem(
    val schedule: ScheduledMessageRecord,
    val conversationTitle: String
)

/**
 * SQLCipher DAO for encrypted on-device recurring scheduled messages (`scheduled_messages`).
 * Plaintext message drafts stay strictly inside SQLCipher; Option A pre-sealed E2EE frames are
 * synced separately in [app.platform.client.core.database.scheduled.ScheduledEnvelopeVault].
 */
class ScheduledMessageDao(private val db: SQLiteDatabase) {

    fun upsert(record: ScheduledMessageRecord) {
        require(record.scheduleId.isNotBlank()) { "scheduleId must not be blank" }
        require(record.conversationId.isNotBlank()) { "conversationId must not be blank" }
        require(record.peerAccountId.isNotBlank()) { "peerAccountId must not be blank" }
        val values = ContentValues().apply {
            put("schedule_id", record.scheduleId)
            put("conversation_id", record.conversationId)
            put("peer_account_id", record.peerAccountId)
            put("content", record.content)
            put("repeat_type", record.repeatType)
            put("weekdays_mask", record.weekdaysMask)
            put("day_of_month", record.dayOfMonth)
            put("trigger_hour", record.triggerHour)
            put("trigger_minute", record.triggerMinute)
            put("zone_id", record.zoneId)
            put("end_rule", record.endRule)
            put("end_date_ms", record.endDateMs)
            put("max_count", record.maxCount)
            put("sent_count", record.sentCount)
            put("next_trigger_at_ms", record.nextTriggerAtMs)
            put("last_sent_occurrence_ms", record.lastSentOccurrenceMs)
            put("status", record.status)
            put("last_result", record.lastResult)
            put("is_confidential", if (record.isConfidential) 1 else 0)
            put("is_group", if (record.isGroup) 1 else 0)
            put("created_at_ms", record.createdAtMs)
            put("updated_at_ms", record.updatedAtMs)
        }
        db.insertWithOnConflict("scheduled_messages", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getById(scheduleId: String): ScheduledMessageRecord? {
        val query = "SELECT * FROM scheduled_messages WHERE schedule_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(scheduleId)).use { cursor ->
            if (cursor.moveToFirst()) mapScheduleCursor(cursor) else null
        }
    }

    fun getActiveSchedules(): List<ScheduledMessageRecord> {
        val list = mutableListOf<ScheduledMessageRecord>()
        val query = """
            SELECT * FROM scheduled_messages
            WHERE status = ?
            ORDER BY next_trigger_at_ms ASC
        """.trimIndent()
        db.rawQuery(query, arrayOf(ScheduledMessageRecord.STATUS_ACTIVE)).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(mapScheduleCursor(cursor))
            }
        }
        return list
    }

    fun getDueActiveSchedules(cutoffMs: Long = System.currentTimeMillis()): List<ScheduledMessageRecord> {
        val list = mutableListOf<ScheduledMessageRecord>()
        val query = """
            SELECT * FROM scheduled_messages
            WHERE status = ? AND next_trigger_at_ms > 0 AND next_trigger_at_ms <= ?
            ORDER BY next_trigger_at_ms ASC
        """.trimIndent()
        db.rawQuery(query, arrayOf(ScheduledMessageRecord.STATUS_ACTIVE, cutoffMs.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(mapScheduleCursor(cursor))
            }
        }
        return list
    }

    fun getEarliestActiveTriggerMs(): Long? {
        val query = """
            SELECT MIN(next_trigger_at_ms) FROM scheduled_messages
            WHERE status = ? AND next_trigger_at_ms > 0
        """.trimIndent()
        return db.rawQuery(query, arrayOf(ScheduledMessageRecord.STATUS_ACTIVE)).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                cursor.getLong(0).takeIf { it > 0L }
            } else {
                null
            }
        }
    }

    fun getActiveCountForConversation(conversationId: String): Int {
        val query = """
            SELECT COUNT(*) FROM scheduled_messages
            WHERE conversation_id = ? AND status IN (?, ?)
        """.trimIndent()
        return db.rawQuery(
            query,
            arrayOf(
                conversationId,
                ScheduledMessageRecord.STATUS_ACTIVE,
                ScheduledMessageRecord.STATUS_PAUSED
            )
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun getSchedulesForConversation(
        conversationId: String,
        activeOnly: Boolean = false
    ): List<ScheduledMessageRecord> {
        val list = mutableListOf<ScheduledMessageRecord>()
        val query = if (activeOnly) {
            """
            SELECT * FROM scheduled_messages
            WHERE conversation_id = ? AND status = ?
            ORDER BY next_trigger_at_ms ASC
            """.trimIndent()
        } else {
            """
            SELECT * FROM scheduled_messages
            WHERE conversation_id = ?
            ORDER BY $STATUS_ORDER_SQL, next_trigger_at_ms ASC
            """.trimIndent()
        }
        val args = if (activeOnly) {
            arrayOf(conversationId, ScheduledMessageRecord.STATUS_ACTIVE)
        } else {
            arrayOf(conversationId)
        }
        db.rawQuery(query, args).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(mapScheduleCursor(cursor))
            }
        }
        return list
    }

    fun getDisplayItems(conversationIdFilter: String? = null): List<ScheduledMessageDisplayItem> {
        val items = mutableListOf<ScheduledMessageDisplayItem>()
        val tail = if (!conversationIdFilter.isNullOrBlank()) {
            "WHERE s.conversation_id = ? ORDER BY $ALIAS_STATUS_ORDER_SQL, s.next_trigger_at_ms ASC"
        } else {
            "ORDER BY $ALIAS_STATUS_ORDER_SQL, s.next_trigger_at_ms ASC"
        }
        val query = buildDisplaySelect(tail)
        val args = if (!conversationIdFilter.isNullOrBlank()) {
            arrayOf(conversationIdFilter)
        } else {
            emptyArray()
        }
        db.rawQuery(query, args).use { cursor ->
            while (cursor.moveToNext()) {
                items.add(mapDisplayCursor(cursor))
            }
        }
        return items
    }

    fun getDisplayById(scheduleId: String): ScheduledMessageDisplayItem? {
        val query = buildDisplaySelect("WHERE s.schedule_id = ? LIMIT 1")
        return db.rawQuery(query, arrayOf(scheduleId)).use { cursor ->
            if (cursor.moveToFirst()) mapDisplayCursor(cursor) else null
        }
    }

    /**
     * Atomically records delivery for [occurrenceMs] only if `last_sent_occurrence_ms < occurrenceMs`,
     * preventing duplicate state advancement if workers retry or race.
     */
    fun recordOccurrenceDelivery(
        scheduleId: String,
        occurrenceMs: Long,
        newSentCount: Int,
        nextTriggerAtMs: Long,
        newStatus: String,
        lastResult: String,
        updatedAtMs: Long = System.currentTimeMillis()
    ): Boolean {
        val values = ContentValues().apply {
            put("sent_count", newSentCount)
            put("next_trigger_at_ms", nextTriggerAtMs)
            put("last_sent_occurrence_ms", occurrenceMs)
            put("status", newStatus)
            put("last_result", lastResult)
            put("updated_at_ms", updatedAtMs)
        }
        return db.update(
            "scheduled_messages",
            values,
            "schedule_id = ? AND last_sent_occurrence_ms < ?",
            arrayOf(scheduleId, occurrenceMs.toString())
        ) > 0
    }

    fun updateScheduleState(
        scheduleId: String,
        status: String,
        lastResult: String,
        nextTriggerAtMs: Long? = null,
        updatedAtMs: Long = System.currentTimeMillis()
    ): Boolean {
        val values = ContentValues().apply {
            put("status", status)
            put("last_result", lastResult)
            if (nextTriggerAtMs != null) {
                put("next_trigger_at_ms", nextTriggerAtMs)
            }
            put("updated_at_ms", updatedAtMs)
        }
        return db.update("scheduled_messages", values, "schedule_id = ?", arrayOf(scheduleId)) > 0
    }

    fun pauseActiveSchedulesForConversation(
        conversationId: String,
        reasonResult: String = "Paused: safety number changed",
        updatedAtMs: Long = System.currentTimeMillis()
    ): Int {
        val values = ContentValues().apply {
            put("status", ScheduledMessageRecord.STATUS_PAUSED)
            put("last_result", reasonResult)
            put("updated_at_ms", updatedAtMs)
        }
        return db.update(
            "scheduled_messages",
            values,
            "conversation_id = ? AND status = ?",
            arrayOf(conversationId, ScheduledMessageRecord.STATUS_ACTIVE)
        )
    }

    fun failActiveSchedulesForConversation(
        conversationId: String,
        reasonResult: String = "Failed: chat blocked or left group",
        updatedAtMs: Long = System.currentTimeMillis()
    ): Int {
        val values = ContentValues().apply {
            put("status", ScheduledMessageRecord.STATUS_FAILED)
            put("last_result", reasonResult)
            put("updated_at_ms", updatedAtMs)
        }
        return db.update(
            "scheduled_messages",
            values,
            "conversation_id = ? AND status IN (?, ?)",
            arrayOf(
                conversationId,
                ScheduledMessageRecord.STATUS_ACTIVE,
                ScheduledMessageRecord.STATUS_PAUSED
            )
        )
    }

    fun updateConfidentialForConversation(
        conversationId: String,
        isConfidential: Boolean,
        updatedAtMs: Long = System.currentTimeMillis()
    ): Int {
        val values = ContentValues().apply {
            put("is_confidential", if (isConfidential) 1 else 0)
            put("updated_at_ms", updatedAtMs)
        }
        return db.update("scheduled_messages", values, "conversation_id = ?", arrayOf(conversationId))
    }

    fun deleteById(scheduleId: String): Boolean {
        return db.delete("scheduled_messages", "schedule_id = ?", arrayOf(scheduleId)) > 0
    }

    fun deleteByConversationId(conversationId: String): Int {
        return db.delete("scheduled_messages", "conversation_id = ?", arrayOf(conversationId))
    }

    fun deleteAll(): Int {
        return db.delete("scheduled_messages", null, null)
    }

    private fun buildDisplaySelect(tailClause: String): String {
        return """
            SELECT s.*,
                   COALESCE(NULLIF(c.peer_display_name, ''), NULLIF(g.group_name, ''), s.conversation_id) AS conv_title,
                   CASE
                       WHEN COALESCE(s.is_confidential, 0) = 1
                         OR COALESCE(c.is_confidential, 0) = 1
                         OR COALESCE(gp.is_confidential, 0) = 1 THEN 1
                       ELSE 0
                   END AS effective_confidential
            FROM scheduled_messages s
            LEFT JOIN conversations c ON c.conversation_id = s.conversation_id
            LEFT JOIN groups g ON g.group_id = s.conversation_id
            LEFT JOIN group_policies gp ON gp.group_id = s.conversation_id
            $tailClause
        """.trimIndent()
    }

    private fun mapScheduleCursor(cursor: Cursor): ScheduledMessageRecord {
        return ScheduledMessageRecord(
            scheduleId = cursor.getString(cursor.getColumnIndexOrThrow("schedule_id")),
            conversationId = cursor.getString(cursor.getColumnIndexOrThrow("conversation_id")),
            peerAccountId = cursor.getString(cursor.getColumnIndexOrThrow("peer_account_id")),
            content = cursor.getString(cursor.getColumnIndexOrThrow("content")),
            repeatType = cursor.getString(cursor.getColumnIndexOrThrow("repeat_type")),
            weekdaysMask = cursor.getInt(cursor.getColumnIndexOrThrow("weekdays_mask")),
            dayOfMonth = cursor.getInt(cursor.getColumnIndexOrThrow("day_of_month")),
            triggerHour = cursor.getInt(cursor.getColumnIndexOrThrow("trigger_hour")),
            triggerMinute = cursor.getInt(cursor.getColumnIndexOrThrow("trigger_minute")),
            zoneId = cursor.getString(cursor.getColumnIndexOrThrow("zone_id")),
            endRule = cursor.getString(cursor.getColumnIndexOrThrow("end_rule")),
            endDateMs = cursor.getLong(cursor.getColumnIndexOrThrow("end_date_ms")),
            maxCount = cursor.getInt(cursor.getColumnIndexOrThrow("max_count")),
            sentCount = cursor.getInt(cursor.getColumnIndexOrThrow("sent_count")),
            nextTriggerAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("next_trigger_at_ms")),
            lastSentOccurrenceMs = cursor.getLong(cursor.getColumnIndexOrThrow("last_sent_occurrence_ms")),
            status = cursor.getString(cursor.getColumnIndexOrThrow("status")),
            lastResult = cursor.getString(cursor.getColumnIndexOrThrow("last_result")),
            isConfidential = cursor.getInt(cursor.getColumnIndexOrThrow("is_confidential")) == 1,
            isGroup = cursor.getInt(cursor.getColumnIndexOrThrow("is_group")) == 1,
            createdAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("created_at_ms")),
            updatedAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at_ms"))
        )
    }

    private fun mapDisplayCursor(cursor: Cursor): ScheduledMessageDisplayItem {
        val raw = mapScheduleCursor(cursor)
        val effConfIdx = cursor.getColumnIndex("effective_confidential")
        val effectivelyConfidential = raw.isConfidential ||
            (effConfIdx >= 0 && !cursor.isNull(effConfIdx) && cursor.getInt(effConfIdx) == 1)
        val resolvedRecord = if (effectivelyConfidential != raw.isConfidential) {
            raw.copy(isConfidential = effectivelyConfidential)
        } else {
            raw
        }
        val titleIdx = cursor.getColumnIndex("conv_title")
        val title = if (titleIdx >= 0 && !cursor.isNull(titleIdx)) {
            cursor.getString(titleIdx)
        } else {
            raw.conversationId
        }
        return ScheduledMessageDisplayItem(
            schedule = resolvedRecord,
            conversationTitle = title
        )
    }

    companion object {
        private const val STATUS_ORDER_SQL =
            "CASE status WHEN 'ACTIVE' THEN 0 WHEN 'PAUSED' THEN 1 WHEN 'FAILED' THEN 2 ELSE 3 END"
        private const val ALIAS_STATUS_ORDER_SQL =
            "CASE s.status WHEN 'ACTIVE' THEN 0 WHEN 'PAUSED' THEN 1 WHEN 'FAILED' THEN 2 ELSE 3 END"
    }
}
