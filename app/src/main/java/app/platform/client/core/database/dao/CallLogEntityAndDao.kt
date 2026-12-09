package app.platform.client.core.database.dao

import android.content.ContentValues
import android.database.Cursor
import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * SQLCipher-encrypted local call log record (`call_logs` table, DB v11+).
 *
 * Stored solely on-device inside encrypted SQLCipher storage (never synced to `:8084`
 * or any backend service). Can be wiped on demand or disabled globally via Zero-History mode.
 */
data class CallLogEntity(
    val callId: String,
    val peerKey: String,
    val peerAccountId: String?,
    val peerDisplayName: String,
    val peerUsername: String? = null,
    val direction: String,
    val isVideo: Boolean,
    val outcome: String,
    val startedAtEpochMs: Long,
    val connectedAtEpochMs: Long? = null,
    val endedAtEpochMs: Long,
    val durationSeconds: Long = 0L
) {
    val isMissedOrUnanswered: Boolean
        get() = outcome.equals("MISSED", ignoreCase = true) ||
            outcome.equals("NO_ANSWER", ignoreCase = true) ||
            outcome.equals("DECLINED", ignoreCase = true)
}

/**
 * Flat grouped summary per contact/peer for the cardless Calls tab row.
 */
data class CallLogPeerSummary(
    val latestCall: CallLogEntity,
    val totalCallsCount: Int,
    val missedCount: Int
)

class CallLogDao(private val db: SQLiteDatabase) {

    fun insertOrUpdate(entry: CallLogEntity) {
        val values = ContentValues().apply {
            put("call_id", entry.callId)
            put("peer_key", entry.peerKey)
            if (entry.peerAccountId != null) {
                put("peer_account_id", entry.peerAccountId)
            } else {
                putNull("peer_account_id")
            }
            put("peer_display_name", entry.peerDisplayName)
            if (entry.peerUsername != null) {
                put("peer_username", entry.peerUsername)
            } else {
                putNull("peer_username")
            }
            put("direction", entry.direction)
            put("is_video", if (entry.isVideo) 1 else 0)
            put("outcome", entry.outcome)
            put("started_at", entry.startedAtEpochMs)
            if (entry.connectedAtEpochMs != null) {
                put("connected_at", entry.connectedAtEpochMs)
            } else {
                putNull("connected_at")
            }
            put("ended_at", entry.endedAtEpochMs)
            put("duration_seconds", entry.durationSeconds.coerceAtLeast(0L))
        }
        db.insertWithOnConflict("call_logs", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getAllCalls(limit: Int = 200): List<CallLogEntity> {
        val result = mutableListOf<CallLogEntity>()
        val bounded = limit.coerceIn(1, 2000)
        db.rawQuery(
            "SELECT * FROM call_logs ORDER BY started_at DESC LIMIT ?",
            arrayOf(bounded.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(mapCursor(cursor))
            }
        }
        return result
    }

    fun getCallsForPeer(peerKey: String, limit: Int = 250): List<CallLogEntity> {
        val result = mutableListOf<CallLogEntity>()
        val bounded = limit.coerceIn(1, 2000)
        db.rawQuery(
            "SELECT * FROM call_logs WHERE peer_key = ? ORDER BY started_at DESC LIMIT ?",
            arrayOf(peerKey, bounded.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(mapCursor(cursor))
            }
        }
        return result
    }

    fun getCallsForAccount(peerAccountId: String, limit: Int = 250): List<CallLogEntity> {
        val result = mutableListOf<CallLogEntity>()
        val bounded = limit.coerceIn(1, 2000)
        db.rawQuery(
            "SELECT * FROM call_logs WHERE peer_account_id = ? ORDER BY started_at DESC LIMIT ?",
            arrayOf(peerAccountId, bounded.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(mapCursor(cursor))
            }
        }
        return result
    }

    fun getPeerSummaries(limit: Int = 100): List<CallLogPeerSummary> {
        val grouped = LinkedHashMap<String, MutableList<CallLogEntity>>()
        db.rawQuery(
            "SELECT * FROM call_logs ORDER BY started_at DESC LIMIT 1000",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val entry = mapCursor(cursor)
                val list = grouped.getOrPut(entry.peerKey) { mutableListOf() }
                list.add(entry)
            }
        }
        return grouped.values.take(limit.coerceIn(1, 500)).map { calls ->
            val latest = calls.first()
            val missedCount = calls.count { it.direction.equals("INCOMING", ignoreCase = true) && it.isMissedOrUnanswered }
            CallLogPeerSummary(
                latestCall = latest,
                totalCallsCount = calls.size,
                missedCount = missedCount
            )
        }
    }

    fun deleteCall(callId: String): Int {
        return db.delete("call_logs", "call_id = ?", arrayOf(callId))
    }

    fun deletePeerHistory(peerKey: String): Int {
        return db.delete("call_logs", "peer_key = ?", arrayOf(peerKey))
    }

    fun clearAll(): Int {
        return db.delete("call_logs", null, null)
    }

    private fun mapCursor(cursor: Cursor): CallLogEntity {
        val accCol = cursor.getColumnIndex("peer_account_id")
        val userCol = cursor.getColumnIndex("peer_username")
        val connCol = cursor.getColumnIndex("connected_at")
        return CallLogEntity(
            callId = cursor.getString(cursor.getColumnIndexOrThrow("call_id")),
            peerKey = cursor.getString(cursor.getColumnIndexOrThrow("peer_key")),
            peerAccountId = if (accCol >= 0 && !cursor.isNull(accCol)) cursor.getString(accCol) else null,
            peerDisplayName = cursor.getString(cursor.getColumnIndexOrThrow("peer_display_name")),
            peerUsername = if (userCol >= 0 && !cursor.isNull(userCol)) cursor.getString(userCol) else null,
            direction = cursor.getString(cursor.getColumnIndexOrThrow("direction")),
            isVideo = cursor.getInt(cursor.getColumnIndexOrThrow("is_video")) == 1,
            outcome = cursor.getString(cursor.getColumnIndexOrThrow("outcome")),
            startedAtEpochMs = cursor.getLong(cursor.getColumnIndexOrThrow("started_at")),
            connectedAtEpochMs = if (connCol >= 0 && !cursor.isNull(connCol)) cursor.getLong(connCol) else null,
            endedAtEpochMs = cursor.getLong(cursor.getColumnIndexOrThrow("ended_at")),
            durationSeconds = cursor.getLong(cursor.getColumnIndexOrThrow("duration_seconds"))
        )
    }
}
