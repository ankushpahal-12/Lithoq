package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class RatchetSessionRecord(
    val peerAccountId: String,
    val peerDeviceId: String,
    val serializedSnapshot: ByteArray,
    val updatedAt: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RatchetSessionRecord) return false
        return peerAccountId == other.peerAccountId &&
                peerDeviceId == other.peerDeviceId &&
                serializedSnapshot.contentEquals(other.serializedSnapshot) &&
                updatedAt == other.updatedAt
    }

    override fun hashCode(): Int {
        var result = peerAccountId.hashCode()
        result = 31 * result + peerDeviceId.hashCode()
        result = 31 * result + serializedSnapshot.contentHashCode()
        result = 31 * result + updatedAt.hashCode()
        return result
    }
}

class RatchetSessionDao(private val db: SQLiteDatabase) {

    fun saveSession(record: RatchetSessionRecord) {
        val values = ContentValues().apply {
            put("peer_account_id", record.peerAccountId)
            put("peer_device_id", record.peerDeviceId)
            put("serialized_snapshot", record.serializedSnapshot)
            put("updated_at", record.updatedAt)
        }
        db.insertWithOnConflict("ratchet_sessions", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getSession(peerAccountId: String): RatchetSessionRecord? {
        val query = "SELECT * FROM ratchet_sessions WHERE peer_account_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(peerAccountId)).use { cursor ->
            if (cursor.moveToFirst()) {
                RatchetSessionRecord(
                    peerAccountId = cursor.getString(cursor.getColumnIndexOrThrow("peer_account_id")),
                    peerDeviceId = cursor.getString(cursor.getColumnIndexOrThrow("peer_device_id")),
                    serializedSnapshot = cursor.getBlob(cursor.getColumnIndexOrThrow("serialized_snapshot")),
                    updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"))
                )
            } else {
                null
            }
        }
    }

    fun deleteSession(peerAccountId: String) {
        db.delete("ratchet_sessions", "peer_account_id = ?", arrayOf(peerAccountId))
    }

    fun deleteAllSessions() {
        db.delete("ratchet_sessions", null, null)
    }
}
