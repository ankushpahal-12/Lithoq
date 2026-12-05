package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class GroupTreeKemRecord(
    val groupId: String,
    val epoch: Long,
    val messageCounter: Long,
    val groupRendezvousSeed: ByteArray,
    val treeSnapshot: ByteArray,
    val confirmationTag: ByteArray,
    val updatedAt: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GroupTreeKemRecord) return false
        return groupId == other.groupId &&
                epoch == other.epoch &&
                messageCounter == other.messageCounter &&
                groupRendezvousSeed.contentEquals(other.groupRendezvousSeed) &&
                treeSnapshot.contentEquals(other.treeSnapshot) &&
                confirmationTag.contentEquals(other.confirmationTag) &&
                updatedAt == other.updatedAt
    }

    override fun hashCode(): Int {
        var result = groupId.hashCode()
        result = 31 * result + epoch.hashCode()
        result = 31 * result + messageCounter.hashCode()
        result = 31 * result + groupRendezvousSeed.contentHashCode()
        result = 31 * result + treeSnapshot.contentHashCode()
        result = 31 * result + confirmationTag.contentHashCode()
        result = 31 * result + updatedAt.hashCode()
        return result
    }
}

/**
 * Encrypted SQLCipher DAO for TreeKEM MLS Ratchet Sessions and Group Epoch Cryptographic State.
 */
class GroupTreeKemDao(private val db: SQLiteDatabase) {

    fun saveEpochSession(record: GroupTreeKemRecord) {
        val values = ContentValues().apply {
            put("group_id", record.groupId)
            put("epoch", record.epoch)
            put("message_counter", record.messageCounter)
            put("group_rendezvous_seed", record.groupRendezvousSeed)
            put("tree_snapshot", record.treeSnapshot)
            put("confirmation_tag", record.confirmationTag)
            put("updated_at", record.updatedAt)
        }
        db.insertWithOnConflict("group_treekem_epochs", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getEpochSession(groupId: String): GroupTreeKemRecord? {
        val query = "SELECT * FROM group_treekem_epochs WHERE group_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(groupId)).use { cursor ->
            if (cursor.moveToFirst()) {
                GroupTreeKemRecord(
                    groupId = cursor.getString(cursor.getColumnIndexOrThrow("group_id")),
                    epoch = cursor.getLong(cursor.getColumnIndexOrThrow("epoch")),
                    messageCounter = cursor.getLong(cursor.getColumnIndexOrThrow("message_counter")),
                    groupRendezvousSeed = cursor.getBlob(cursor.getColumnIndexOrThrow("group_rendezvous_seed")),
                    treeSnapshot = cursor.getBlob(cursor.getColumnIndexOrThrow("tree_snapshot")),
                    confirmationTag = cursor.getBlob(cursor.getColumnIndexOrThrow("confirmation_tag")),
                    updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"))
                )
            } else null
        }
    }

    fun deleteEpochSession(groupId: String): Boolean {
        return db.delete("group_treekem_epochs", "group_id = ?", arrayOf(groupId)) > 0
    }
}
