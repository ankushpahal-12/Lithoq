package app.platform.client.core.database.dao

import android.content.ContentValues
import app.platform.client.core.network.api.SovereignChunkCrypto
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class MessageRecord(
    val messageId: String,
    val conversationId: String,
    val senderAccountId: String,
    val recipientAccountId: String,
    val content: String,
    val timestamp: Long,
    val status: String, // "SENDING", "SENT", "DELIVERED", "READ", "FAILED"
    val isOutgoing: Boolean,
    val sequenceNumber: Long,
    val isStarred: Boolean = false,
    val isPinned: Boolean = false,
    val replyToId: String? = null,
    val senderDisplayName: String? = null,
    val messageType: String = "TEXT", // "TEXT", "MEDIA", "SYSTEM"
    val expiresAt: Long = 0L,
    val senderUsername: String? = null,
    val isConfidential: Boolean = false,
    val mentionsMe: Boolean = false
)

data class BlockedUserRecord(
    val accountId: String,
    val displayName: String,
    val username: String,
    val blockedAt: Long
)

data class SearchableMessageRecord(
    val message: MessageRecord,
    val peerAccountId: String,
    val peerUsername: String,
    val peerDisplayName: String
)

data class BackupMessageStats(
    val chatCount: Int,
    val messageCount: Int,
    val estimatedPayloadBytes: Long
)

class MessageDao(private val db: SQLiteDatabase) {

    fun insertMessage(record: MessageRecord) {
        val values = ContentValues().apply {
            put("message_id", record.messageId)
            put("conversation_id", record.conversationId)
            put("sender_account_id", record.senderAccountId)
            put("recipient_account_id", record.recipientAccountId)
            put("content", record.content)
            put("timestamp", record.timestamp)
            put("status", record.status)
            put("is_outgoing", if (record.isOutgoing) 1 else 0)
            put("sequence_number", record.sequenceNumber)
            put("is_starred", if (record.isStarred) 1 else 0)
            put("is_pinned", if (record.isPinned) 1 else 0)
            put("reply_to_id", record.replyToId)
            put("sender_display_name", record.senderDisplayName)
            put("message_type", record.messageType)
            put("expires_at", record.expiresAt)
            put("sender_username", record.senderUsername)
            put("is_confidential", if (record.isConfidential) 1 else 0)
            put("mentions_me", if (record.mentionsMe) 1 else 0)
        }
        db.insertWithOnConflict("messages", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getMessagesForConversation(conversationId: String, limit: Int = 100): List<MessageRecord> {
        val messages = mutableListOf<MessageRecord>()
        val query = """
            SELECT * FROM messages 
            WHERE conversation_id = ? 
            ORDER BY timestamp ASC, sequence_number ASC 
            LIMIT ?
        """.trimIndent()

        db.rawQuery(query, arrayOf(conversationId, limit.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                messages.add(mapCursorToRecord(cursor))
            }
        }
        return messages
    }

    fun getMessageById(messageId: String): MessageRecord? {
        val query = "SELECT * FROM messages WHERE message_id = ?"
        return db.rawQuery(query, arrayOf(messageId)).use { cursor ->
            if (cursor.moveToFirst()) mapCursorToRecord(cursor) else null
        }
    }

    fun getUnhydratedPollMessages(conversationId: String, limit: Int = 200): List<MessageRecord> {
        val messages = mutableListOf<MessageRecord>()
        val query = """
            SELECT m.* FROM messages m
            LEFT JOIN polls p ON p.message_id = m.message_id
            WHERE m.conversation_id = ?
              AND (m.message_type = 'POLL' OR m.content LIKE '[[LQPOLL:1|%')
              AND p.poll_id IS NULL
            ORDER BY m.timestamp DESC
            LIMIT ?
        """.trimIndent()
        db.rawQuery(query, arrayOf(conversationId, limit.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                messages.add(mapCursorToRecord(cursor))
            }
        }
        return messages
    }

    fun deleteMessage(messageId: String): Boolean {
        val convId = db.rawQuery(
            "SELECT conversation_id FROM messages WHERE message_id = ? LIMIT 1",
            arrayOf(messageId)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

        val deleted = db.delete("messages", "message_id = ?", arrayOf(messageId)) > 0
        if (deleted) {
            runCatching { MessageReminderDao(db).deleteByMessageId(messageId) }
            runCatching { PollDao(db).deleteByMessageId(messageId) }
            if (!convId.isNullOrBlank()) {
                refreshConversationUnreadMentionCount(convId)
            }
        }
        return deleted
    }

    fun setMessageStarred(messageId: String, isStarred: Boolean): Boolean {
        val values = ContentValues().apply {
            put("is_starred", if (isStarred) 1 else 0)
        }
        return db.update("messages", values, "message_id = ?", arrayOf(messageId)) > 0
    }

    fun setMessagePinned(conversationId: String, messageId: String, isPinned: Boolean): Boolean {
        db.beginTransaction()
        try {
            if (isPinned) {
                // Clear any other pinned message in this conversation
                val clearValues = ContentValues().apply { put("is_pinned", 0) }
                db.update("messages", clearValues, "conversation_id = ?", arrayOf(conversationId))
            }
            val values = ContentValues().apply {
                put("is_pinned", if (isPinned) 1 else 0)
            }
            val updated = db.update("messages", values, "message_id = ?", arrayOf(messageId)) > 0
            db.setTransactionSuccessful()
            return updated
        } finally {
            db.endTransaction()
        }
    }

    fun getPinnedMessage(conversationId: String): MessageRecord? {
        val query = "SELECT * FROM messages WHERE conversation_id = ? AND is_pinned = 1 ORDER BY timestamp DESC LIMIT 1"
        return db.rawQuery(query, arrayOf(conversationId)).use { cursor ->
            if (cursor.moveToFirst()) mapCursorToRecord(cursor) else null
        }
    }

    fun getStarredMessages(conversationId: String): List<MessageRecord> {
        val messages = mutableListOf<MessageRecord>()
        val query = "SELECT * FROM messages WHERE conversation_id = ? AND is_starred = 1 ORDER BY timestamp DESC"
        db.rawQuery(query, arrayOf(conversationId)).use { cursor ->
            while (cursor.moveToNext()) {
                messages.add(mapCursorToRecord(cursor))
            }
        }
        return messages
    }

    fun getBlockedIdentifiersSet(): Set<String> {
        val ids = HashSet<String>()
        db.rawQuery("SELECT account_id, username FROM blocked_users", null).use { cursor ->
            while (cursor.moveToNext()) {
                val accountId = cursor.getString(0)?.trim().orEmpty()
                val username = cursor.getString(1)?.trim()?.removePrefix("@").orEmpty()
                if (accountId.isNotBlank()) ids.add(accountId.lowercase())
                if (username.isNotBlank()) ids.add(username.lowercase())
            }
        }
        return ids
    }

    fun isSenderInBlockedSet(
        blockedIdentifiers: Set<String>,
        senderAccountId: String?,
        senderUsername: String?,
        isOutgoing: Boolean = false
    ): Boolean {
        if (isOutgoing || blockedIdentifiers.isEmpty()) return false
        val cleanId = senderAccountId?.trim()?.lowercase().orEmpty()
        val cleanHandle = senderUsername?.trim()?.removePrefix("@")?.lowercase().orEmpty()
        return (cleanId.isNotBlank() && blockedIdentifiers.contains(cleanId)) ||
            (cleanHandle.isNotBlank() && blockedIdentifiers.contains(cleanHandle))
    }

    fun getLastUnblockedMessage(conversationId: String): MessageRecord? {
        val sql = """
            SELECT m.* FROM messages m
            WHERE m.conversation_id = ?
              AND (
                m.is_outgoing = 1
                OR (
                  NOT EXISTS (
                    SELECT 1 FROM blocked_users b
                    WHERE UPPER(b.account_id) = UPPER(m.sender_account_id)
                  )
                  AND NOT EXISTS (
                    SELECT 1 FROM blocked_users b
                    WHERE COALESCE(m.sender_username, '') != ''
                      AND REPLACE(COALESCE(b.username, ''), '@', '') != ''
                      AND LOWER(REPLACE(COALESCE(b.username, ''), '@', '')) = LOWER(REPLACE(COALESCE(m.sender_username, ''), '@', ''))
                  )
                )
              )
            ORDER BY m.timestamp DESC
            LIMIT 1
        """.trimIndent()
        db.rawQuery(sql, arrayOf(conversationId)).use { cursor ->
            if (cursor.moveToFirst()) {
                return mapCursorToRecord(cursor)
            }
        }
        return null
    }

    fun searchMessages(conversationId: String, query: String): List<MessageRecord> {
        val messages = mutableListOf<MessageRecord>()
        val sql = "SELECT * FROM messages WHERE conversation_id = ? AND content LIKE ? ORDER BY timestamp ASC"
        db.rawQuery(sql, arrayOf(conversationId, "%$query%")).use { cursor ->
            while (cursor.moveToNext()) {
                messages.add(mapCursorToRecord(cursor))
            }
        }
        return messages
    }

    /**
     * Queries decrypted non-system, non-burned, unexpired messages for Global Search (when
     * [conversationId] is null) or Scoped Media/Links/Docs Search (when [conversationId] is set).
     */
    fun getSearchableMessages(
        conversationId: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): List<SearchableMessageRecord> {
        val results = mutableListOf<SearchableMessageRecord>()
        val args = mutableListOf<String>()
        val cleanConvId = conversationId?.trim().takeIf { !it.isNullOrBlank() }
        val scopeClause = if (cleanConvId != null) {
            args.add(cleanConvId)
            "m.conversation_id = ? AND "
        } else {
            ""
        }
        args.add(nowMillis.toString())

        val sql = """
            SELECT
                m.*,
                COALESCE(c.peer_account_id, m.conversation_id) AS conv_peer_id,
                COALESCE(c.peer_username, '') AS conv_peer_username,
                COALESCE(c.peer_display_name, m.conversation_id) AS conv_peer_name
            FROM messages m
            LEFT JOIN conversations c ON c.conversation_id = m.conversation_id
            WHERE $scopeClause(m.expires_at = 0 OR m.expires_at >= ?)
              AND m.message_type != 'SYSTEM'
              AND m.message_type != 'VIEW_ONCE_BURNED'
              AND m.content NOT LIKE '[VIEW_ONCE_BURNED:%'
              AND m.content NOT LIKE '[MEDIA_VIEW_ONCE_BURNED:%'
            ORDER BY m.timestamp DESC, m.sequence_number DESC
        """.trimIndent()

        db.rawQuery(sql, args.toTypedArray()).use { cursor ->
            val peerIdIdx = cursor.getColumnIndex("conv_peer_id")
            val peerUserIdx = cursor.getColumnIndex("conv_peer_username")
            val peerNameIdx = cursor.getColumnIndex("conv_peer_name")
            while (cursor.moveToNext()) {
                val record = mapCursorToRecord(cursor)
                val peerAccountId = if (peerIdIdx >= 0 && !cursor.isNull(peerIdIdx)) {
                    cursor.getString(peerIdIdx).orEmpty()
                } else {
                    record.conversationId
                }
                val peerUsername = if (peerUserIdx >= 0 && !cursor.isNull(peerUserIdx)) {
                    cursor.getString(peerUserIdx).orEmpty()
                } else {
                    ""
                }
                val peerDisplayName = if (peerNameIdx >= 0 && !cursor.isNull(peerNameIdx)) {
                    cursor.getString(peerNameIdx).orEmpty()
                } else {
                    record.conversationId
                }
                results.add(
                    SearchableMessageRecord(
                        message = record,
                        peerAccountId = peerAccountId,
                        peerUsername = peerUsername,
                        peerDisplayName = peerDisplayName
                    )
                )
            }
        }
        return results
    }

    fun updateStatus(messageId: String, status: String) {
        val values = ContentValues().apply {
            put("status", status)
        }
        db.update("messages", values, "message_id = ?", arrayOf(messageId))
    }

    fun updateMessageContentAndClearMetadata(
        messageId: String,
        redactedContent: String,
        messageType: String = "VIEW_ONCE_BURNED",
        status: String = "READ"
    ): Boolean {
        val values = ContentValues().apply {
            put("content", redactedContent)
            put("message_type", messageType)
            put("is_starred", 0)
            put("is_pinned", 0)
            put("mentions_me", 0)
            put("status", status)
        }
        val updated = db.update("messages", values, "message_id = ?", arrayOf(messageId)) > 0
        if (updated) {
            if (messageType == "VIEW_ONCE_BURNED" ||
                redactedContent.startsWith("[VIEW_ONCE_BURNED:") ||
                redactedContent.startsWith("[MEDIA_VIEW_ONCE_BURNED:")
            ) {
                runCatching { MessageReminderDao(db).deleteByMessageId(messageId) }
                runCatching { PollDao(db).deleteByMessageId(messageId) }
            }
            val convId = db.rawQuery(
                "SELECT conversation_id FROM messages WHERE message_id = ? LIMIT 1",
                arrayOf(messageId)
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            if (!convId.isNullOrBlank()) {
                refreshConversationUnreadMentionCount(convId)
            }
        }
        return updated
    }

    fun markAllIncomingAsRead(conversationId: String) {
        val values = ContentValues().apply {
            put("status", "READ")
        }
        db.update("messages", values, "conversation_id = ? AND is_outgoing = 0 AND status != 'READ'", arrayOf(conversationId))
    }

    fun getUnreadIncomingMessages(conversationId: String): List<MessageRecord> {
        val messages = mutableListOf<MessageRecord>()
        val query = "SELECT * FROM messages WHERE conversation_id = ? AND is_outgoing = 0 AND status != 'READ'"
        db.rawQuery(query, arrayOf(conversationId)).use { cursor ->
            while (cursor.moveToNext()) {
                messages.add(mapCursorToRecord(cursor))
            }
        }
        return messages
    }

    fun getUnreadMentionMessageIds(
        conversationId: String,
        nowMillis: Long = System.currentTimeMillis()
    ): List<String> {
        val ids = mutableListOf<String>()
        val query = """
            SELECT m.message_id FROM messages m
            WHERE m.conversation_id = ?
              AND m.is_outgoing = 0
              AND m.mentions_me = 1
              AND m.status != 'READ'
              AND (m.expires_at = 0 OR m.expires_at > ?)
              AND m.message_type != 'SYSTEM'
              AND m.message_type != 'VIEW_ONCE_BURNED'
              AND m.content NOT LIKE '[VIEW_ONCE_BURNED:%'
              AND m.content NOT LIKE '[MEDIA_VIEW_ONCE_BURNED:%'
              AND NOT EXISTS (
                SELECT 1 FROM blocked_users b
                WHERE UPPER(b.account_id) = UPPER(m.sender_account_id)
              )
              AND NOT EXISTS (
                SELECT 1 FROM blocked_users b
                WHERE COALESCE(m.sender_username, '') != ''
                  AND REPLACE(COALESCE(b.username, ''), '@', '') != ''
                  AND LOWER(REPLACE(COALESCE(b.username, ''), '@', '')) = LOWER(REPLACE(COALESCE(m.sender_username, ''), '@', ''))
              )
            ORDER BY m.timestamp ASC, m.sequence_number ASC
        """.trimIndent()
        db.rawQuery(query, arrayOf(conversationId, nowMillis.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)?.trim().orEmpty()
                if (id.isNotBlank()) ids.add(id)
            }
        }
        return ids
    }

    fun refreshConversationUnreadMentionCount(
        conversationId: String,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        runCatching {
            val remainingCount = getUnreadMentionMessageIds(conversationId, nowMillis).size
            val values = ContentValues().apply {
                put("unread_mention_count", remainingCount)
            }
            db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
        }
    }

    fun getMediaContentsByConversation(conversationId: String): List<String> {
        val contents = mutableListOf<String>()
        val query = """
            SELECT content FROM messages
            WHERE conversation_id = ?
              AND content NOT LIKE '[VIEW_ONCE_BURNED:%'
              AND (content LIKE '[MEDIA:%' OR message_type = 'MEDIA')
        """.trimIndent()
        db.rawQuery(query, arrayOf(conversationId)).use { cursor ->
            while (cursor.moveToNext()) {
                contents.add(cursor.getString(0))
            }
        }
        return contents
    }

    fun getExpiredMediaContents(nowMillis: Long = System.currentTimeMillis()): List<String> {
        val contents = mutableListOf<String>()
        val query = """
            SELECT content FROM messages
            WHERE expires_at > 0 AND expires_at < ? AND (content LIKE '[MEDIA:%' OR message_type = 'MEDIA')
        """.trimIndent()
        db.rawQuery(query, arrayOf(nowMillis.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                contents.add(cursor.getString(0))
            }
        }
        return contents
    }

    fun deleteMessagesByConversation(conversationId: String) {
        db.delete("messages", "conversation_id = ?", arrayOf(conversationId))
        runCatching { MessageReminderDao(db).deleteByConversationId(conversationId) }
        runCatching { PollDao(db).deleteByConversationId(conversationId) }
        runCatching {
            val values = ContentValues().apply { put("unread_mention_count", 0) }
            db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
        }
    }

    fun deleteAllMessages() {
        db.delete("messages", null, null)
        runCatching { MessageReminderDao(db).deleteAll() }
        runCatching { PollDao(db).deleteAll() }
        runCatching {
            val values = ContentValues().apply { put("unread_mention_count", 0) }
            db.update("conversations", values, null, null)
        }
    }

    fun purgeExpiredMessages(nowMillis: Long = System.currentTimeMillis()): Int {
        val affectedConversations = HashSet<String>()
        runCatching {
            db.rawQuery(
                "SELECT DISTINCT conversation_id FROM messages WHERE expires_at > 0 AND expires_at < ? AND mentions_me = 1",
                arrayOf(nowMillis.toString())
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val convId = cursor.getString(0)?.trim().orEmpty()
                    if (convId.isNotBlank()) affectedConversations.add(convId)
                }
            }
        }
        val deleted = db.delete("messages", "expires_at > 0 AND expires_at < ?", arrayOf(nowMillis.toString()))
        runCatching { MessageReminderDao(db).purgeExpiredAndOrphaned(nowMillis) }
        runCatching { PollDao(db).purgeOrphanedAndExpired(nowMillis) }
        for (convId in affectedConversations) {
            refreshConversationUnreadMentionCount(convId, nowMillis)
        }
        return deleted
    }

    fun getMediaMessagesForConversation(conversationId: String): List<MessageRecord> {
        val messages = mutableListOf<MessageRecord>()
        val query = """
            SELECT * FROM messages 
            WHERE conversation_id = ?
              AND content NOT LIKE '[VIEW_ONCE_BURNED:%'
              AND (content LIKE '[MEDIA:%' OR message_type = 'MEDIA') 
            ORDER BY timestamp DESC
        """.trimIndent()
        db.rawQuery(query, arrayOf(conversationId)).use { cursor ->
            while (cursor.moveToNext()) {
                messages.add(mapCursorToRecord(cursor))
            }
        }
        return messages
    }

    fun blockUser(
        accountId: String,
        displayName: String? = null,
        username: String? = null,
        blockedAt: Long = System.currentTimeMillis()
    ): Boolean {
        val cleanId = accountId.trim()
        if (cleanId.isBlank()) return false
        val normalizedUsername = username?.trim()?.takeIf { it.isNotBlank() }?.let {
            if (it.startsWith("@")) it else "@$it"
        }
        val values = ContentValues().apply {
            put("account_id", cleanId)
            put("blocked_at", blockedAt)
            if (!displayName.isNullOrBlank()) put("display_name", displayName.trim())
            if (normalizedUsername != null) put("username", normalizedUsername)
        }
        return db.insertWithOnConflict("blocked_users", null, values, SQLiteDatabase.CONFLICT_REPLACE) > 0
    }

    fun unblockUser(accountId: String, username: String? = null): Boolean {
        val cleanId = accountId.trim()
        val rawHandle = username?.trim()?.removePrefix("@").orEmpty()
        var deleted = 0
        if (cleanId.isNotBlank()) {
            deleted += db.delete("blocked_users", "UPPER(account_id) = UPPER(?)", arrayOf(cleanId))
        }
        if (rawHandle.isNotBlank()) {
            deleted += db.delete(
                "blocked_users",
                "LOWER(REPLACE(COALESCE(username, ''), '@', '')) = LOWER(?)",
                arrayOf(rawHandle)
            )
        }
        return deleted > 0
    }

    fun isUserBlocked(accountId: String, username: String? = null): Boolean {
        val cleanId = accountId.trim()
        val rawHandle = username?.trim()?.removePrefix("@").orEmpty()
        if (cleanId.isNotBlank()) {
            val query = "SELECT 1 FROM blocked_users WHERE UPPER(account_id) = UPPER(?) LIMIT 1"
            val matched = db.rawQuery(query, arrayOf(cleanId)).use { cursor ->
                cursor.moveToFirst()
            }
            if (matched) return true
        }
        if (rawHandle.isNotBlank()) {
            val handleQuery = "SELECT 1 FROM blocked_users WHERE LOWER(REPLACE(COALESCE(username, ''), '@', '')) = LOWER(?) LIMIT 1"
            return db.rawQuery(handleQuery, arrayOf(rawHandle)).use { cursor ->
                cursor.moveToFirst()
            }
        }
        return false
    }

    fun getAllBlockedUsers(): List<String> {
        val list = mutableListOf<String>()
        db.rawQuery("SELECT account_id FROM blocked_users ORDER BY blocked_at DESC", null).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(cursor.getString(0))
            }
        }
        return list
    }

    fun getBlockedUserDetails(): List<BlockedUserRecord> {
        val list = mutableListOf<BlockedUserRecord>()
        val contactNamesByAccount = mutableMapOf<String, Pair<String, String>>()
        try {
            db.rawQuery("SELECT recipient_account_id, encrypted_payload FROM contacts WHERE recipient_account_id IS NOT NULL", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val accId = cursor.getString(0)?.trim().orEmpty()
                    val payloadBytes = cursor.getBlob(1) ?: continue
                    val parts = String(payloadBytes, Charsets.UTF_8).split("|")
                    val cName = parts.getOrNull(0)?.trim().orEmpty()
                    val cUser = parts.getOrNull(1)?.trim().orEmpty()
                    if (accId.isNotBlank() && (cName.isNotBlank() || cUser.isNotBlank())) {
                        contactNamesByAccount[accId.uppercase()] = cName to cUser
                    }
                }
            }
        } catch (_: Exception) {}

        val query = """
            SELECT
                b.account_id,
                b.display_name,
                b.username,
                b.blocked_at,
                c.peer_display_name,
                c.peer_username
            FROM blocked_users b
            LEFT JOIN conversations c
              ON (UPPER(b.account_id) = UPPER(c.peer_account_id) OR UPPER(b.account_id) = UPPER(c.conversation_id))
            ORDER BY b.blocked_at DESC
        """.trimIndent()

        db.rawQuery(query, null).use { cursor ->
            while (cursor.moveToNext()) {
                val accountId = cursor.getString(0)
                val storedName = cursor.getString(1)?.trim().orEmpty()
                val storedUsername = cursor.getString(2)?.trim().orEmpty()
                val blockedAt = cursor.getLong(3)
                val convName = cursor.getString(4)?.trim().orEmpty()
                val convUsername = cursor.getString(5)?.trim().orEmpty()
                val contactFallback = contactNamesByAccount[accountId.uppercase()]

                val resolvedName = storedName
                    .ifBlank { convName }
                    .ifBlank { contactFallback?.first.orEmpty() }
                    .ifBlank { storedUsername.removePrefix("@") }
                    .ifBlank { accountId }

                val rawHandle = storedUsername
                    .ifBlank { convUsername }
                    .ifBlank { contactFallback?.second.orEmpty() }
                    .ifBlank { accountId }
                val normalizedHandle = if (rawHandle.startsWith("@")) rawHandle else "@$rawHandle"

                list.add(
                    BlockedUserRecord(
                        accountId = accountId,
                        displayName = resolvedName,
                        username = normalizedHandle,
                        blockedAt = blockedAt
                    )
                )
            }
        }
        return list
    }

    fun replaceBlockedUsers(records: List<BlockedUserRecord>) {
        db.beginTransaction()
        try {
            db.delete("blocked_users", null, null)
            for (item in records) {
                val cleanId = item.accountId.trim()
                if (cleanId.isNotBlank()) {
                    val values = ContentValues().apply {
                        put("account_id", cleanId)
                        if (item.displayName.isNotBlank()) put("display_name", item.displayName.trim())
                        if (item.username.isNotBlank()) {
                            val handle = if (item.username.startsWith("@")) item.username else "@${item.username}"
                            put("username", handle)
                        }
                        put("blocked_at", item.blockedAt)
                    }
                    db.insertWithOnConflict("blocked_users", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getAllMessagesForBackup(): List<MessageRecord> =
        getMessagesForBackupInRange(minTimestampMs = null, maxTimestampMs = null)

    fun getMessagesForBackupInRange(
        minTimestampMs: Long? = null,
        maxTimestampMs: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ): List<MessageRecord> {
        val (whereClause, args) = buildBackupFilter(minTimestampMs, maxTimestampMs, nowMs)
        val sql = "SELECT * FROM messages $whereClause ORDER BY timestamp ASC, sequence_number ASC"
        val messages = mutableListOf<MessageRecord>()
        db.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                val record = mapCursorToRecord(cursor)
                if (SovereignChunkCrypto.isViewOnceSealed(record.content)) {
                    continue
                }
                messages.add(record)
            }
        }
        return messages
    }

    fun estimateBackupStatsInRange(
        minTimestampMs: Long? = null,
        maxTimestampMs: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ): BackupMessageStats {
        val (whereClause, args) = buildBackupFilter(minTimestampMs, maxTimestampMs, nowMs)
        val sql = """
            SELECT
                conversation_id,
                CASE WHEN substr(content, 1, 7) = '[MEDIA:' THEN content ELSE '' END,
                LENGTH(content)
            FROM messages
            $whereClause
        """.trimIndent()
        val conversationIds = HashSet<String>()
        var msgs = 0
        var rawBytes = 0L
        db.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                val mediaContent = cursor.getString(1).orEmpty()
                if (mediaContent.isNotEmpty() && SovereignChunkCrypto.isViewOnceSealed(mediaContent)) {
                    continue
                }
                conversationIds.add(cursor.getString(0).orEmpty())
                msgs++
                val contentLen = cursor.getLong(2).coerceAtLeast(0L)
                rawBytes += if (contentLen * 2L > 180L) contentLen * 2L else 180L
            }
        }
        val chats = conversationIds.size
        val totalEstimate = if (msgs > 0 || chats > 0) {
            rawBytes + (chats * 240L) + 16_384L
        } else {
            0L
        }
        return BackupMessageStats(chats, msgs, totalEstimate)
    }

    internal fun buildBackupFilter(
        minTimestampMs: Long?,
        maxTimestampMs: Long?,
        nowMs: Long
    ): Pair<String, Array<String>> = Companion.buildBackupFilter(minTimestampMs, maxTimestampMs, nowMs)

    private fun mapCursorToRecord(cursor: android.database.Cursor): MessageRecord {
        val isStarred = try {
            cursor.getInt(cursor.getColumnIndexOrThrow("is_starred")) == 1
        } catch (_: Exception) {
            false
        }
        val isPinned = try {
            cursor.getInt(cursor.getColumnIndexOrThrow("is_pinned")) == 1
        } catch (_: Exception) {
            false
        }
        val replyToId = try {
            cursor.getString(cursor.getColumnIndexOrThrow("reply_to_id"))
        } catch (_: Exception) {
            null
        }
        val senderDisplayName = try {
            cursor.getString(cursor.getColumnIndexOrThrow("sender_display_name"))
        } catch (_: Exception) {
            null
        }
        val messageType = try {
            cursor.getString(cursor.getColumnIndexOrThrow("message_type")) ?: "TEXT"
        } catch (_: Exception) {
            "TEXT"
        }
        val expiresAt = try {
            cursor.getLong(cursor.getColumnIndexOrThrow("expires_at"))
        } catch (_: Exception) {
            0L
        }
        val senderUsername = try {
            val col = cursor.getColumnIndex("sender_username")
            if (col >= 0 && !cursor.isNull(col)) cursor.getString(col) else null
        } catch (_: Exception) {
            null
        }
        val isConfidential = try {
            val col = cursor.getColumnIndex("is_confidential")
            col >= 0 && !cursor.isNull(col) && cursor.getInt(col) == 1
        } catch (_: Exception) {
            false
        }
        val mentionsMe = try {
            val col = cursor.getColumnIndex("mentions_me")
            col >= 0 && !cursor.isNull(col) && cursor.getInt(col) == 1
        } catch (_: Exception) {
            false
        }

        return MessageRecord(
            messageId = cursor.getString(cursor.getColumnIndexOrThrow("message_id")),
            conversationId = cursor.getString(cursor.getColumnIndexOrThrow("conversation_id")),
            senderAccountId = cursor.getString(cursor.getColumnIndexOrThrow("sender_account_id")),
            recipientAccountId = cursor.getString(cursor.getColumnIndexOrThrow("recipient_account_id")),
            content = cursor.getString(cursor.getColumnIndexOrThrow("content")),
            timestamp = cursor.getLong(cursor.getColumnIndexOrThrow("timestamp")),
            status = cursor.getString(cursor.getColumnIndexOrThrow("status")),
            isOutgoing = cursor.getInt(cursor.getColumnIndexOrThrow("is_outgoing")) == 1,
            sequenceNumber = cursor.getLong(cursor.getColumnIndexOrThrow("sequence_number")),
            isStarred = isStarred,
            isPinned = isPinned,
            replyToId = replyToId,
            senderDisplayName = senderDisplayName,
            messageType = messageType,
            expiresAt = expiresAt,
            senderUsername = senderUsername,
            isConfidential = isConfidential,
            mentionsMe = mentionsMe
        )
    }

    companion object {
        fun buildBackupFilter(
            minTimestampMs: Long?,
            maxTimestampMs: Long?,
            nowMs: Long
        ): Pair<String, Array<String>> {
            val burnedPrefix = SovereignChunkCrypto.VIEW_ONCE_BURNED_PREFIX
            val clauses = mutableListOf(
                "(expires_at IS NULL OR expires_at <= 0 OR expires_at > ?)",
                "COALESCE(substr(content, 1, ${burnedPrefix.length}), '') != ?"
            )
            val args = mutableListOf(nowMs.toString(), burnedPrefix)
            if (minTimestampMs != null) {
                clauses.add("timestamp >= ?")
                args.add(minTimestampMs.toString())
            }
            if (maxTimestampMs != null) {
                clauses.add("timestamp <= ?")
                args.add(maxTimestampMs.toString())
            }
            val where = "WHERE " + clauses.joinToString(" AND ")
            return where to args.toTypedArray()
        }

        fun isMessageIncludedInBackup(
            content: String,
            expiresAt: Long,
            nowMs: Long
        ): Boolean = (expiresAt <= 0L || expiresAt > nowMs) &&
            !SovereignChunkCrypto.isViewOnceDescriptor(content)
    }
}
