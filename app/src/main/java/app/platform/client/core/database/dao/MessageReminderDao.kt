package app.platform.client.core.database.dao

import android.content.ContentValues
import android.database.Cursor
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class MessageReminderRecord(
    val reminderId: String,
    val messageId: String,
    val conversationId: String,
    val repeatType: String = "ONCE",
    val intervalHours: Int = 1,
    val triggerHour: Int = 9,
    val triggerMinute: Int = 0,
    val weekdaysMask: Int = 0,
    val nextTriggerAtMs: Long,
    val expiresAtMs: Long = 0L,
    val isConfidential: Boolean = false,
    val isEnabled: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class MessageReminderDisplayItem(
    val reminder: MessageReminderRecord,
    val messageContent: String?,
    val senderDisplayName: String?,
    val isOutgoing: Boolean,
    val conversationTitle: String?
)

/**
 * SQLCipher DAO for encrypted on-device chat message reminders.
 * Never persists plaintext message snippets outside the encrypted `messages` table.
 */
class MessageReminderDao(private val db: SQLiteDatabase) {

    fun upsert(record: MessageReminderRecord) {
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("reminder_id", record.reminderId)
                put("message_id", record.messageId)
                put("conversation_id", record.conversationId)
                put("repeat_type", record.repeatType)
                put("interval_hours", record.intervalHours)
                put("trigger_hour", record.triggerHour)
                put("trigger_minute", record.triggerMinute)
                put("weekdays_mask", record.weekdaysMask)
                put("next_trigger_at_ms", record.nextTriggerAtMs)
                put("expires_at_ms", record.expiresAtMs)
                put("is_confidential", if (record.isConfidential) 1 else 0)
                put("is_enabled", if (record.isEnabled) 1 else 0)
                put("created_at_ms", record.createdAtMs)
                put("updated_at_ms", record.updatedAtMs)
            }
            db.delete("message_reminders", "message_id = ? AND reminder_id != ?", arrayOf(record.messageId, record.reminderId))
            db.insertWithOnConflict("message_reminders", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getById(reminderId: String): MessageReminderRecord? {
        val query = "SELECT * FROM message_reminders WHERE reminder_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(reminderId)).use { cursor ->
            if (cursor.moveToFirst()) mapReminderCursor(cursor) else null
        }
    }

    fun getByMessageId(messageId: String): MessageReminderRecord? {
        val query = "SELECT * FROM message_reminders WHERE message_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(messageId)).use { cursor ->
            if (cursor.moveToFirst()) mapReminderCursor(cursor) else null
        }
    }

    companion object {
        private const val ACTIVE_REMINDER_PREDICATE = """
            r.is_enabled = 1
            AND (r.expires_at_ms = 0 OR r.expires_at_ms > ?)
            AND (m.expires_at = 0 OR m.expires_at > ?)
            AND COALESCE(m.message_type, '') != 'VIEW_ONCE_BURNED'
            AND m.content NOT LIKE '[VIEW_ONCE_BURNED:%'
            AND m.content NOT LIKE '[MEDIA_VIEW_ONCE_BURNED:%'
            AND m.content NOT LIKE '[VIEW_ONCE:%'
            AND m.content NOT LIKE '[MEDIA_VIEW_ONCE:%'
        """

        private const val NON_ORPHAN_ACTIVE_MESSAGE_PREDICATE = """
            (m.expires_at = 0 OR m.expires_at > ?)
            AND COALESCE(m.message_type, '') != 'VIEW_ONCE_BURNED'
            AND m.content NOT LIKE '[VIEW_ONCE_BURNED:%'
            AND m.content NOT LIKE '[MEDIA_VIEW_ONCE_BURNED:%'
            AND m.content NOT LIKE '[VIEW_ONCE:%'
            AND m.content NOT LIKE '[MEDIA_VIEW_ONCE:%'
        """
    }

    fun getActiveReminders(nowMs: Long = System.currentTimeMillis()): List<MessageReminderRecord> {
        val list = mutableListOf<MessageReminderRecord>()
        val query = """
            SELECT r.* FROM message_reminders r
            INNER JOIN messages m ON m.message_id = r.message_id
            WHERE $ACTIVE_REMINDER_PREDICATE
            ORDER BY r.next_trigger_at_ms ASC
        """.trimIndent()
        val nowArg = nowMs.toString()
        db.rawQuery(query, arrayOf(nowArg, nowArg)).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(mapReminderCursor(cursor))
            }
        }
        return list
    }

    fun getActiveMessageIdsForConversation(
        conversationId: String,
        nowMs: Long = System.currentTimeMillis()
    ): Set<String> {
        val ids = HashSet<String>()
        val query = """
            SELECT r.message_id FROM message_reminders r
            INNER JOIN messages m ON m.message_id = r.message_id
            WHERE r.conversation_id = ?
              AND $ACTIVE_REMINDER_PREDICATE
        """.trimIndent()
        val nowArg = nowMs.toString()
        db.rawQuery(query, arrayOf(conversationId, nowArg, nowArg)).use { cursor ->
            while (cursor.moveToNext()) {
                ids.add(cursor.getString(0))
            }
        }
        return ids
    }

    fun getRemindersForConversation(
        conversationId: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<MessageReminderRecord> {
        val list = mutableListOf<MessageReminderRecord>()
        val query = """
            SELECT r.* FROM message_reminders r
            INNER JOIN messages m ON m.message_id = r.message_id
            WHERE r.conversation_id = ?
              AND $ACTIVE_REMINDER_PREDICATE
            ORDER BY r.next_trigger_at_ms ASC
        """.trimIndent()
        val nowArg = nowMs.toString()
        db.rawQuery(query, arrayOf(conversationId, nowArg, nowArg)).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(mapReminderCursor(cursor))
            }
        }
        return list
    }

    fun getDisplayById(
        reminderId: String,
        nowMs: Long = System.currentTimeMillis()
    ): MessageReminderDisplayItem? {
        val nowArg = nowMs.toString()
        val query = buildDisplaySelect("WHERE r.reminder_id = ? AND $ACTIVE_REMINDER_PREDICATE LIMIT 1")
        return db.rawQuery(query, arrayOf(reminderId, nowArg, nowArg)).use { cursor ->
            if (cursor.moveToFirst()) mapDisplayCursor(cursor) else null
        }
    }

    fun getSavedDisplayItems(
        conversationIdFilter: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): List<MessageReminderDisplayItem> {
        val items = mutableListOf<MessageReminderDisplayItem>()
        val nowArg = nowMs.toString()
        val whereClause = if (!conversationIdFilter.isNullOrBlank()) {
            "WHERE r.conversation_id = ? AND $ACTIVE_REMINDER_PREDICATE"
        } else {
            "WHERE $ACTIVE_REMINDER_PREDICATE"
        }
        val query = buildDisplaySelect("$whereClause ORDER BY r.next_trigger_at_ms ASC")
        val args = if (!conversationIdFilter.isNullOrBlank()) {
            arrayOf(conversationIdFilter, nowArg, nowArg)
        } else {
            arrayOf(nowArg, nowArg)
        }
        db.rawQuery(query, args).use { cursor ->
            while (cursor.moveToNext()) {
                items.add(mapDisplayCursor(cursor))
            }
        }
        return items
    }

    fun updateNextTrigger(
        reminderId: String,
        nextTriggerAtMs: Long,
        updatedAtMs: Long = System.currentTimeMillis()
    ): Boolean {
        val values = ContentValues().apply {
            put("next_trigger_at_ms", nextTriggerAtMs)
            put("is_enabled", 1)
            put("updated_at_ms", updatedAtMs)
        }
        return db.update("message_reminders", values, "reminder_id = ?", arrayOf(reminderId)) > 0
    }

    fun setEnabled(
        reminderId: String,
        enabled: Boolean,
        updatedAtMs: Long = System.currentTimeMillis()
    ): Boolean {
        val values = ContentValues().apply {
            put("is_enabled", if (enabled) 1 else 0)
            put("updated_at_ms", updatedAtMs)
        }
        return db.update("message_reminders", values, "reminder_id = ?", arrayOf(reminderId)) > 0
    }

    fun deleteById(reminderId: String): Boolean {
        return db.delete("message_reminders", "reminder_id = ?", arrayOf(reminderId)) > 0
    }

    fun deleteByMessageId(messageId: String): Boolean {
        return db.delete("message_reminders", "message_id = ?", arrayOf(messageId)) > 0
    }

    fun deleteByConversationId(conversationId: String): Int {
        return db.delete("message_reminders", "conversation_id = ?", arrayOf(conversationId))
    }

    fun deleteAll(): Int {
        return db.delete("message_reminders", null, null)
    }

    fun getExpiredOrOrphanedReminderIds(nowMs: Long = System.currentTimeMillis()): List<String> {
        val ids = mutableListOf<String>()
        val query = """
            SELECT r.reminder_id FROM message_reminders r
            LEFT JOIN messages m ON m.message_id = r.message_id
            WHERE (r.expires_at_ms > 0 AND r.expires_at_ms <= ?)
               OR m.message_id IS NULL
               OR NOT ($NON_ORPHAN_ACTIVE_MESSAGE_PREDICATE)
        """.trimIndent()
        val nowArg = nowMs.toString()
        db.rawQuery(query, arrayOf(nowArg, nowArg)).use { cursor ->
            while (cursor.moveToNext()) {
                ids.add(cursor.getString(0))
            }
        }
        return ids
    }

    fun purgeExpiredAndOrphaned(nowMs: Long = System.currentTimeMillis()): Int {
        val nowArg = nowMs.toString()
        return db.delete(
            "message_reminders",
            """
            (expires_at_ms > 0 AND expires_at_ms <= ?)
            OR NOT EXISTS (
                SELECT 1 FROM messages m
                WHERE m.message_id = message_reminders.message_id
                  AND $NON_ORPHAN_ACTIVE_MESSAGE_PREDICATE
            )
            """.trimIndent(),
            arrayOf(nowArg, nowArg)
        )
    }

    private fun buildDisplaySelect(tailClause: String): String {
        return """
            SELECT r.*,
                   m.content AS msg_content,
                   m.sender_display_name AS msg_sender_name,
                   m.is_outgoing AS msg_is_outgoing,
                   COALESCE(NULLIF(c.peer_display_name, ''), NULLIF(g.group_name, ''), r.conversation_id) AS conv_title,
                   CASE
                       WHEN COALESCE(r.is_confidential, 0) = 1
                         OR COALESCE(m.is_confidential, 0) = 1
                         OR COALESCE(c.is_confidential, 0) = 1
                         OR COALESCE(gp.is_confidential, 0) = 1 THEN 1
                       ELSE 0
                   END AS effective_confidential
            FROM message_reminders r
            INNER JOIN messages m ON m.message_id = r.message_id
            LEFT JOIN conversations c ON c.conversation_id = r.conversation_id
            LEFT JOIN groups g ON g.group_id = r.conversation_id
            LEFT JOIN group_policies gp ON gp.group_id = r.conversation_id
            $tailClause
        """.trimIndent()
    }

    private fun mapReminderCursor(cursor: Cursor): MessageReminderRecord {
        return MessageReminderRecord(
            reminderId = cursor.getString(cursor.getColumnIndexOrThrow("reminder_id")),
            messageId = cursor.getString(cursor.getColumnIndexOrThrow("message_id")),
            conversationId = cursor.getString(cursor.getColumnIndexOrThrow("conversation_id")),
            repeatType = cursor.getString(cursor.getColumnIndexOrThrow("repeat_type")),
            intervalHours = cursor.getInt(cursor.getColumnIndexOrThrow("interval_hours")),
            triggerHour = cursor.getInt(cursor.getColumnIndexOrThrow("trigger_hour")),
            triggerMinute = cursor.getInt(cursor.getColumnIndexOrThrow("trigger_minute")),
            weekdaysMask = cursor.getInt(cursor.getColumnIndexOrThrow("weekdays_mask")),
            nextTriggerAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("next_trigger_at_ms")),
            expiresAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("expires_at_ms")),
            isConfidential = cursor.getInt(cursor.getColumnIndexOrThrow("is_confidential")) == 1,
            isEnabled = cursor.getInt(cursor.getColumnIndexOrThrow("is_enabled")) == 1,
            createdAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("created_at_ms")),
            updatedAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at_ms"))
        )
    }

    private fun mapDisplayCursor(cursor: Cursor): MessageReminderDisplayItem {
        val rawReminder = mapReminderCursor(cursor)
        val effConfIdx = cursor.getColumnIndex("effective_confidential")
        val effectivelyConfidential = rawReminder.isConfidential ||
            (effConfIdx >= 0 && !cursor.isNull(effConfIdx) && cursor.getInt(effConfIdx) == 1)
        val reminder = if (effectivelyConfidential != rawReminder.isConfidential) {
            rawReminder.copy(isConfidential = effectivelyConfidential)
        } else {
            rawReminder
        }
        val contentIdx = cursor.getColumnIndex("msg_content")
        val senderIdx = cursor.getColumnIndex("msg_sender_name")
        val outgoingIdx = cursor.getColumnIndex("msg_is_outgoing")
        val titleIdx = cursor.getColumnIndex("conv_title")
        return MessageReminderDisplayItem(
            reminder = reminder,
            messageContent = if (contentIdx >= 0 && !cursor.isNull(contentIdx)) cursor.getString(contentIdx) else null,
            senderDisplayName = if (senderIdx >= 0 && !cursor.isNull(senderIdx)) cursor.getString(senderIdx) else null,
            isOutgoing = outgoingIdx >= 0 && !cursor.isNull(outgoingIdx) && cursor.getInt(outgoingIdx) == 1,
            conversationTitle = if (titleIdx >= 0 && !cursor.isNull(titleIdx)) cursor.getString(titleIdx) else null
        )
    }
}
