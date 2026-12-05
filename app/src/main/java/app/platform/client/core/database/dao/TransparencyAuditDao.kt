package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class TransparencyAuditRecord(
    val treeSize: Long,
    val rootHash: ByteArray,
    val lastAuditTimestamp: Long,
    val consistencyVerified: Boolean
)

data class GossipObservationResult(
    val equivocationDetected: Boolean,
    val isNewerTreeSize: Boolean,
    val previousCachedTreeSize: Long,
    val observedTreeSize: Long,
    val epochId: Long,
    val alertMessage: String? = null
)

class TransparencyAuditDao(private val db: SQLiteDatabase) {

    fun saveTreeHead(record: TransparencyAuditRecord) {
        val values = ContentValues().apply {
            put("id", 1) // singleton record
            put("tree_size", record.treeSize)
            put("root_hash", record.rootHash)
            put("last_audit_timestamp", record.lastAuditTimestamp)
            put("consistency_verified", if (record.consistencyVerified) 1 else 0)
        }
        db.insertWithOnConflict("transparency_audits", null, values, SQLiteDatabase.CONFLICT_REPLACE)

        // Pin verified tree_size -> root_hash in gossip history as ground truth
        val gossipValues = ContentValues().apply {
            put("tree_size", record.treeSize)
            put("epoch_id", 0L)
            put("root_hash", record.rootHash)
            put("source", "SELF_AUDIT")
            put("equivocation_detected", 0)
            put("observed_at", record.lastAuditTimestamp)
        }
        db.insertWithOnConflict("kt_gossip_history", null, gossipValues, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun getLatestTreeHead(): TransparencyAuditRecord? {
        val query = "SELECT * FROM transparency_audits WHERE id = 1"
        return db.rawQuery(query, null).use { cursor ->
            if (cursor.moveToFirst()) {
                TransparencyAuditRecord(
                    treeSize = cursor.getLong(cursor.getColumnIndexOrThrow("tree_size")),
                    rootHash = cursor.getBlob(cursor.getColumnIndexOrThrow("root_hash")),
                    lastAuditTimestamp = cursor.getLong(cursor.getColumnIndexOrThrow("last_audit_timestamp")),
                    consistencyVerified = cursor.getInt(cursor.getColumnIndexOrThrow("consistency_verified")) == 1
                )
            } else {
                null
            }
        }
    }

    /**
     * Records a gossiped or audited Signed Tree Head (STH) and checks for cryptographic equivocation:
     * if the same tree_size was previously observed with a different Merkle rootHash, a split-view attack is flagged.
     */
    fun recordAndCheckObservedTreeHead(
        epochId: Long,
        treeSize: Long,
        rootHash: ByteArray,
        source: String
    ): GossipObservationResult {
        val cached = getLatestTreeHead()
        val previousCachedSize = cached?.treeSize ?: 0L

        if (cached != null && cached.treeSize == treeSize && !cached.rootHash.contentEquals(rootHash)) {
            val alert = "CRITICAL: Key Transparency split-view / equivocation detected at treeSize=$treeSize from $source!"
            recordConflictFlag(epochId, treeSize, rootHash, source, alert)
            return GossipObservationResult(
                equivocationDetected = true,
                isNewerTreeSize = false,
                previousCachedTreeSize = previousCachedSize,
                observedTreeSize = treeSize,
                epochId = epochId,
                alertMessage = alert
            )
        }

        val existingRoot = db.rawQuery(
            "SELECT root_hash FROM kt_gossip_history WHERE tree_size = ?",
            arrayOf(treeSize.toString())
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getBlob(cursor.getColumnIndexOrThrow("root_hash")) else null
        }

        if (existingRoot != null && !existingRoot.contentEquals(rootHash)) {
            val alert = "CRITICAL: Peer STH gossip contradicts locally pinned Merkle root at treeSize=$treeSize!"
            recordConflictFlag(epochId, treeSize, rootHash, source, alert)
            return GossipObservationResult(
                equivocationDetected = true,
                isNewerTreeSize = false,
                previousCachedTreeSize = previousCachedSize,
                observedTreeSize = treeSize,
                epochId = epochId,
                alertMessage = alert
            )
        }

        if (existingRoot == null) {
            val values = ContentValues().apply {
                put("tree_size", treeSize)
                put("epoch_id", epochId)
                put("root_hash", rootHash)
                put("source", source)
                put("equivocation_detected", 0)
                putNull("alert_message")
                put("observed_at", System.currentTimeMillis())
            }
            db.insertWithOnConflict("kt_gossip_history", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        }

        return GossipObservationResult(
            equivocationDetected = false,
            isNewerTreeSize = treeSize > previousCachedSize,
            previousCachedTreeSize = previousCachedSize,
            observedTreeSize = treeSize,
            epochId = epochId,
            alertMessage = null
        )
    }

    fun recordConflictFlag(
        epochId: Long,
        treeSize: Long,
        rootHash: ByteArray,
        source: String,
        alertMessage: String
    ) {
        val values = ContentValues().apply {
            put("tree_size", treeSize)
            put("epoch_id", epochId)
            put("root_hash", rootHash)
            put("source", source)
            put("equivocation_detected", 1)
            put("alert_message", alertMessage)
            put("observed_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("kt_gossip_history", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getLatestEquivocationAlert(): String? {
        return db.rawQuery(
            "SELECT alert_message FROM kt_gossip_history WHERE equivocation_detected = 1 ORDER BY observed_at DESC LIMIT 1",
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }
}