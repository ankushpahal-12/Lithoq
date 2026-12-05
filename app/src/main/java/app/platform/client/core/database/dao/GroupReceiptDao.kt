package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class GroupReceiptRecord(
    val messageId: String,
    val groupId: String,
    val memberAccountId: String,
    val status: String, // "DELIVERED", "READ"
    val updatedAt: Long
)

/**
 * Encrypted SQLCipher DAO for per-member Group Message Delivery and Read Receipts.
 */
class GroupReceiptDao(private val db: SQLiteDatabase) {

    fun recordReceipt(messageId: String, groupId: String, memberAccountId: String, status: String) {
        val values = ContentValues().apply {
            put("message_id", messageId)
            put("group_id", groupId)
            put("member_account_id", memberAccountId)
            put("status", status)
            put("updated_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("group_message_receipts", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getReceiptsForMessage(messageId: String): List<GroupReceiptRecord> {
        val list = mutableListOf<GroupReceiptRecord>()
        val query = "SELECT * FROM group_message_receipts WHERE message_id = ? ORDER BY updated_at ASC"
        db.rawQuery(query, arrayOf(messageId)).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    GroupReceiptRecord(
                        messageId = cursor.getString(cursor.getColumnIndexOrThrow("message_id")),
                        groupId = cursor.getString(cursor.getColumnIndexOrThrow("group_id")),
                        memberAccountId = cursor.getString(cursor.getColumnIndexOrThrow("member_account_id")),
                        status = cursor.getString(cursor.getColumnIndexOrThrow("status")),
                        updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"))
                    )
                )
            }
        }
        return list
    }

    fun getReadCount(messageId: String): Int {
        val query = "SELECT COUNT(*) FROM group_message_receipts WHERE message_id = ? AND status = 'READ'"
        return db.rawQuery(query, arrayOf(messageId)).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun getDeliveredCount(messageId: String): Int {
        val query = "SELECT COUNT(*) FROM group_message_receipts WHERE message_id = ? AND status IN ('DELIVERED', 'READ')"
        return db.rawQuery(query, arrayOf(messageId)).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }
}
