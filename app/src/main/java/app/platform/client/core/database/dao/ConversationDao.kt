package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class ConversationRecord(
    val conversationId: String,
    val peerAccountId: String,
    val peerUsername: String,
    val peerDisplayName: String,
    val lastMessage: String,
    val lastTimestamp: Long,
    val unreadCount: Int,
    val isPinned: Boolean,
    val isMuted: Boolean,
    val safetyNumber: String,
    val isVerified: Boolean,
    val disappearingSeconds: Long = 0L,
    val peerAvatarBlobId: String? = null,
    val peerAvatarVersion: Long = 0L,
    val peerAvatarRootKey: ByteArray? = null,
    val peerAvatarLocalPath: String? = null,
    val peerAvatarSha256: String? = null,
    val isConfidential: Boolean = false,
    val unreadMentionCount: Int = 0
)

class ConversationDao(private val db: SQLiteDatabase) {

    fun saveConversation(record: ConversationRecord) {
        val values = ContentValues().apply {
            put("conversation_id", record.conversationId)
            put("peer_account_id", record.peerAccountId)
            put("peer_username", record.peerUsername)
            put("peer_display_name", record.peerDisplayName)
            put("last_message", record.lastMessage)
            put("last_timestamp", record.lastTimestamp)
            put("unread_count", record.unreadCount)
            put("is_pinned", if (record.isPinned) 1 else 0)
            put("is_muted", if (record.isMuted) 1 else 0)
            put("safety_number", record.safetyNumber)
            put("is_verified", if (record.isVerified) 1 else 0)
            put("disappearing_seconds", record.disappearingSeconds)
            if (record.peerAvatarBlobId != null) put("peer_avatar_blob_id", record.peerAvatarBlobId) else putNull("peer_avatar_blob_id")
            put("peer_avatar_version", record.peerAvatarVersion)
            if (record.peerAvatarRootKey != null) put("peer_avatar_root_key", record.peerAvatarRootKey) else putNull("peer_avatar_root_key")
            if (record.peerAvatarLocalPath != null) put("peer_avatar_local_path", record.peerAvatarLocalPath) else putNull("peer_avatar_local_path")
            if (record.peerAvatarSha256 != null) put("peer_avatar_sha256", record.peerAvatarSha256) else putNull("peer_avatar_sha256")
            put("is_confidential", if (record.isConfidential) 1 else 0)
            put("unread_mention_count", record.unreadMentionCount.coerceAtLeast(0))
        }
        db.insertWithOnConflict("conversations", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getAllConversations(): List<ConversationRecord> {
        val conversations = mutableListOf<ConversationRecord>()
        val query = "SELECT * FROM conversations ORDER BY is_pinned DESC, last_timestamp DESC"
        db.rawQuery(query, null).use { cursor ->
            while (cursor.moveToNext()) {
                conversations.add(mapCursor(cursor))
            }
        }
        return conversations
    }

    fun getConversation(conversationId: String): ConversationRecord? {
        val query = "SELECT * FROM conversations WHERE conversation_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(conversationId)).use { cursor ->
            if (cursor.moveToFirst()) mapCursor(cursor) else null
        }
    }

    private fun mapCursor(cursor: android.database.Cursor): ConversationRecord {
        fun optString(col: String): String? {
            val idx = cursor.getColumnIndex(col)
            return if (idx >= 0 && !cursor.isNull(idx)) cursor.getString(idx) else null
        }
        fun optBlob(col: String): ByteArray? {
            val idx = cursor.getColumnIndex(col)
            return if (idx >= 0 && !cursor.isNull(idx)) cursor.getBlob(idx) else null
        }
        fun optLong(col: String, fallback: Long = 0L): Long {
            val idx = cursor.getColumnIndex(col)
            return if (idx >= 0 && !cursor.isNull(idx)) cursor.getLong(idx) else fallback
        }
        return ConversationRecord(
            conversationId = cursor.getString(cursor.getColumnIndexOrThrow("conversation_id")),
            peerAccountId = cursor.getString(cursor.getColumnIndexOrThrow("peer_account_id")),
            peerUsername = cursor.getString(cursor.getColumnIndexOrThrow("peer_username")),
            peerDisplayName = cursor.getString(cursor.getColumnIndexOrThrow("peer_display_name")),
            lastMessage = cursor.getString(cursor.getColumnIndexOrThrow("last_message")),
            lastTimestamp = cursor.getLong(cursor.getColumnIndexOrThrow("last_timestamp")),
            unreadCount = cursor.getInt(cursor.getColumnIndexOrThrow("unread_count")),
            isPinned = cursor.getInt(cursor.getColumnIndexOrThrow("is_pinned")) == 1,
            isMuted = cursor.getInt(cursor.getColumnIndexOrThrow("is_muted")) == 1,
            safetyNumber = cursor.getString(cursor.getColumnIndexOrThrow("safety_number")),
            isVerified = cursor.getInt(cursor.getColumnIndexOrThrow("is_verified")) == 1,
            disappearingSeconds = optLong("disappearing_seconds"),
            peerAvatarBlobId = optString("peer_avatar_blob_id"),
            peerAvatarVersion = optLong("peer_avatar_version"),
            peerAvatarRootKey = optBlob("peer_avatar_root_key"),
            peerAvatarLocalPath = optString("peer_avatar_local_path"),
            peerAvatarSha256 = optString("peer_avatar_sha256"),
            isConfidential = optLong("is_confidential") == 1L,
            unreadMentionCount = optLong("unread_mention_count").toInt().coerceAtLeast(0)
        )
    }

    fun updatePeerAvatarState(
        peerAccountId: String,
        blobId: String?,
        version: Long,
        rootKey: ByteArray?,
        localPath: String?,
        sha256: String?
    ) {
        val values = ContentValues().apply {
            if (blobId != null) put("peer_avatar_blob_id", blobId) else putNull("peer_avatar_blob_id")
            put("peer_avatar_version", version)
            if (rootKey != null) put("peer_avatar_root_key", rootKey) else putNull("peer_avatar_root_key")
            if (localPath != null) put("peer_avatar_local_path", localPath) else putNull("peer_avatar_local_path")
            if (sha256 != null) put("peer_avatar_sha256", sha256) else putNull("peer_avatar_sha256")
        }
        db.update("conversations", values, "peer_account_id = ? OR conversation_id = ?", arrayOf(peerAccountId, peerAccountId))
    }

    fun updatePeerAvatarLocalPath(peerOrConvId: String, localPath: String?) {
        val values = ContentValues().apply {
            if (localPath != null) put("peer_avatar_local_path", localPath) else putNull("peer_avatar_local_path")
        }
        db.update("conversations", values, "peer_account_id = ? OR conversation_id = ?", arrayOf(peerOrConvId, peerOrConvId))
    }

    fun updateLastMessage(
        conversationId: String,
        lastMessage: String,
        timestamp: Long,
        incrementUnread: Boolean = false,
        incrementMention: Boolean = false
    ) {
        val unreadDelta = if (incrementUnread) 1 else 0
        val mentionDelta = if (incrementUnread && incrementMention) 1 else 0
        val query = "UPDATE conversations SET last_message = ?, last_timestamp = ?, unread_count = unread_count + ?, unread_mention_count = unread_mention_count + ? WHERE conversation_id = ?"
        db.execSQL(query, arrayOf<Any>(lastMessage, timestamp, unreadDelta, mentionDelta, conversationId))
    }

    fun markAsRead(conversationId: String) {
        val values = ContentValues().apply {
            put("unread_count", 0)
            put("unread_mention_count", 0)
        }
        db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
    }

    fun setSafetyNumberVerified(conversationId: String, isVerified: Boolean) {
        val values = ContentValues().apply {
            put("is_verified", if (isVerified) 1 else 0)
        }
        db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
    }

    fun updateSafetyNumberAndVerification(
        conversationId: String,
        safetyNumber: String,
        isVerified: Boolean
    ) {
        val values = ContentValues().apply {
            put("safety_number", safetyNumber)
            put("is_verified", if (isVerified) 1 else 0)
        }
        db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
    }

    fun setPinned(conversationId: String, isPinned: Boolean) {
        val values = ContentValues().apply {
            put("is_pinned", if (isPinned) 1 else 0)
        }
        db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
    }

    fun setMuted(conversationId: String, isMuted: Boolean) {
        val values = ContentValues().apply {
            put("is_muted", if (isMuted) 1 else 0)
        }
        db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
    }

    fun deleteConversation(conversationId: String) {
        db.delete("conversations", "conversation_id = ?", arrayOf(conversationId))
        runCatching { MessageReminderDao(db).deleteByConversationId(conversationId) }
        runCatching { PollDao(db).deleteByConversationId(conversationId) }
    }

    fun updateDisappearingTimer(conversationId: String, seconds: Long) {
        val values = ContentValues().apply {
            put("disappearing_seconds", seconds)
        }
        db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
    }

    fun getDisappearingTimer(conversationId: String): Long {
        val query = "SELECT disappearing_seconds FROM conversations WHERE conversation_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(conversationId)).use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex("disappearing_seconds")
                if (idx >= 0 && !cursor.isNull(idx)) cursor.getLong(idx) else 0L
            } else 0L
        }
    }

    fun setConfidential(conversationId: String, isConfidential: Boolean) {
        val values = ContentValues().apply {
            put("is_confidential", if (isConfidential) 1 else 0)
        }
        db.update("conversations", values, "conversation_id = ?", arrayOf(conversationId))
    }

    fun isConfidential(conversationId: String): Boolean {
        val query = "SELECT is_confidential FROM conversations WHERE conversation_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(conversationId)).use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex("is_confidential")
                idx >= 0 && !cursor.isNull(idx) && cursor.getInt(idx) == 1
            } else {
                false
            }
        }
    }
}
