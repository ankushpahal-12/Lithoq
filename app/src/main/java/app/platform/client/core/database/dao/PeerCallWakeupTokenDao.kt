package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class PeerCallWakeupTokenRecord(
    val peerAccountId: String,
    val deviceTag: String,
    val wakeupToken: String,
    val issuedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val pqCallPushKey: ByteArray? = null
)

class PeerCallWakeupTokenDao(private val db: SQLiteDatabase) {

    fun upsertToken(record: PeerCallWakeupTokenRecord) {
        val existingIssued = db.rawQuery(
            "SELECT issued_at FROM peer_call_wakeup_tokens WHERE peer_account_id = ? AND device_tag = ? LIMIT 1",
            arrayOf(record.peerAccountId, record.deviceTag)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else null
        }
        if (existingIssued != null && record.issuedAtEpochMs < existingIssued) {
            return // Monotonic anti-rollback protection per (peerAccountId, deviceTag)
        }

        val values = ContentValues().apply {
            put("peer_account_id", record.peerAccountId)
            put("device_tag", record.deviceTag)
            put("wakeup_token", record.wakeupToken)
            put("issued_at", record.issuedAtEpochMs)
            put("expires_at", record.expiresAtEpochMs)
            put("updated_at", record.updatedAtEpochMs)
            if (record.pqCallPushKey != null && record.pqCallPushKey.size == 32) {
                put("pq_call_push_key", record.pqCallPushKey)
            } else {
                putNull("pq_call_push_key")
            }
        }
        db.insertWithOnConflict(
            "peer_call_wakeup_tokens",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )

        // Bound multi-device aliases per peer to :8084 InitiateCallRequest limit (16).
        db.execSQL(
            """
            DELETE FROM peer_call_wakeup_tokens
            WHERE peer_account_id = ? AND device_tag NOT IN (
                SELECT device_tag FROM peer_call_wakeup_tokens
                WHERE peer_account_id = ?
                ORDER BY issued_at DESC, updated_at DESC
                LIMIT 16
            )
            """.trimIndent(),
            arrayOf(record.peerAccountId, record.peerAccountId)
        )
    }

    fun getValidTokensForPeer(
        peerAccountId: String,
        nowMs: Long = System.currentTimeMillis(),
        maxCount: Int = 16
    ): List<String> {
        db.delete(
            "peer_call_wakeup_tokens",
            "peer_account_id = ? AND expires_at < ?",
            arrayOf(peerAccountId, nowMs.toString())
        )
        val tokens = LinkedHashSet<String>()
        db.rawQuery(
            """
            SELECT wakeup_token FROM peer_call_wakeup_tokens
            WHERE peer_account_id = ? AND expires_at >= ?
            ORDER BY issued_at DESC, updated_at DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(peerAccountId, nowMs.toString(), maxCount.coerceIn(1, 16).toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val tok = cursor.getString(0)?.trim()
                if (!tok.isNullOrBlank()) {
                    tokens.add(tok)
                }
            }
        }
        return tokens.toList()
    }

    fun getLatestPqCallPushKeyForPeer(
        peerAccountId: String,
        nowMs: Long = System.currentTimeMillis()
    ): ByteArray? {
        return db.rawQuery(
            """
            SELECT pq_call_push_key FROM peer_call_wakeup_tokens
            WHERE peer_account_id = ? AND expires_at >= ? AND pq_call_push_key IS NOT NULL
            ORDER BY issued_at DESC, updated_at DESC
            LIMIT 1
            """.trimIndent(),
            arrayOf(peerAccountId, nowMs.toString())
        ).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                cursor.getBlob(0)?.takeIf { it.size == 32 }
            } else null
        }
    }

    fun hasDevicePqCallPushKey(
        peerAccountId: String,
        deviceTag: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        return db.rawQuery(
            """
            SELECT 1 FROM peer_call_wakeup_tokens
            WHERE peer_account_id = ? AND device_tag = ? AND expires_at >= ? AND pq_call_push_key IS NOT NULL
            LIMIT 1
            """.trimIndent(),
            arrayOf(peerAccountId, deviceTag, nowMs.toString())
        ).use { cursor -> cursor.moveToFirst() }
    }

    fun countDistinctPeersWithValidTokens(nowMs: Long = System.currentTimeMillis()): Int {
        db.delete("peer_call_wakeup_tokens", "expires_at < ?", arrayOf(nowMs.toString()))
        return db.rawQuery(
            "SELECT COUNT(DISTINCT peer_account_id) FROM peer_call_wakeup_tokens WHERE expires_at >= ?",
            arrayOf(nowMs.toString())
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun deleteTokensForPeer(peerAccountId: String) {
        db.delete("peer_call_wakeup_tokens", "peer_account_id = ?", arrayOf(peerAccountId))
    }

    fun clearAll() {
        db.delete("peer_call_wakeup_tokens", null, null)
    }
}
