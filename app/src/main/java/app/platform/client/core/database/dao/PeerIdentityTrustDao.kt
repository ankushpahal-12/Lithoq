package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class PeerIdentityTrustRecord(
    val peerAccountId: String,
    val peerDeviceId: String?,
    val identityKeyPublic: ByteArray,
    val kyberIdentityKeyPublic: ByteArray,
    val masterRecoveryPublicKey: ByteArray?,
    val continuityVerified: Boolean,
    val keyChangedUnverified: Boolean,
    val continuityNotice: String?,
    val updatedAt: Long,
    val pqcIdentityKeyPublic: ByteArray? = null
)

class PeerIdentityTrustDao(private val db: SQLiteDatabase) {

    fun getPeerTrust(peerAccountId: String): PeerIdentityTrustRecord? {
        return db.rawQuery(
            "SELECT * FROM peer_identity_trust WHERE peer_account_id = ?",
            arrayOf(peerAccountId)
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val deviceCol = cursor.getColumnIndexOrThrow("peer_device_id")
                val masterCol = cursor.getColumnIndexOrThrow("master_recovery_public_key")
                val noticeCol = cursor.getColumnIndexOrThrow("continuity_notice")
                val pqcCol = cursor.getColumnIndex("pqc_identity_key_public")
                PeerIdentityTrustRecord(
                    peerAccountId = cursor.getString(cursor.getColumnIndexOrThrow("peer_account_id")),
                    peerDeviceId = if (cursor.isNull(deviceCol)) null else cursor.getString(deviceCol),
                    identityKeyPublic = cursor.getBlob(cursor.getColumnIndexOrThrow("identity_key_public")),
                    kyberIdentityKeyPublic = cursor.getBlob(cursor.getColumnIndexOrThrow("kyber_identity_key_public")),
                    masterRecoveryPublicKey = if (cursor.isNull(masterCol)) null else cursor.getBlob(masterCol),
                    continuityVerified = cursor.getInt(cursor.getColumnIndexOrThrow("continuity_verified")) == 1,
                    keyChangedUnverified = cursor.getInt(cursor.getColumnIndexOrThrow("key_changed_unverified")) == 1,
                    continuityNotice = if (cursor.isNull(noticeCol)) null else cursor.getString(noticeCol),
                    updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at")),
                    pqcIdentityKeyPublic = if (pqcCol >= 0 && !cursor.isNull(pqcCol)) cursor.getBlob(pqcCol) else null
                )
            } else {
                null
            }
        }
    }

    fun savePeerTrust(record: PeerIdentityTrustRecord) {
        val values = ContentValues().apply {
            put("peer_account_id", record.peerAccountId)
            put("peer_device_id", record.peerDeviceId)
            put("identity_key_public", record.identityKeyPublic)
            put("kyber_identity_key_public", record.kyberIdentityKeyPublic)
            if (record.masterRecoveryPublicKey != null) {
                put("master_recovery_public_key", record.masterRecoveryPublicKey)
            } else {
                putNull("master_recovery_public_key")
            }
            put("continuity_verified", if (record.continuityVerified) 1 else 0)
            put("key_changed_unverified", if (record.keyChangedUnverified) 1 else 0)
            if (record.continuityNotice != null) {
                put("continuity_notice", record.continuityNotice)
            } else {
                putNull("continuity_notice")
            }
            put("updated_at", record.updatedAt)
            if (record.pqcIdentityKeyPublic != null) {
                put("pqc_identity_key_public", record.pqcIdentityKeyPublic)
            } else {
                putNull("pqc_identity_key_public")
            }
        }
        db.insertWithOnConflict("peer_identity_trust", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun clearWarningOnManualVerification(peerAccountId: String) {
        val values = ContentValues().apply {
            put("key_changed_unverified", 0)
            put("continuity_verified", 1)
            putNull("continuity_notice")
            put("updated_at", System.currentTimeMillis())
        }
        db.update("peer_identity_trust", values, "peer_account_id = ?", arrayOf(peerAccountId))
    }

    fun dismissNotice(peerAccountId: String) {
        val values = ContentValues().apply {
            putNull("continuity_notice")
        }
        db.update("peer_identity_trust", values, "peer_account_id = ?", arrayOf(peerAccountId))
    }

    fun getAllTrustedPeerAccountIds(): List<String> {
        val ids = LinkedHashSet<String>()
        db.rawQuery("SELECT peer_account_id FROM peer_identity_trust", null).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)?.trim()
                if (!id.isNullOrBlank()) ids.add(id)
            }
        }
        return ids.toList()
    }

    fun getUnverifiedKeyChangedPeerIds(): Set<String> {
        val ids = LinkedHashSet<String>()
        db.rawQuery("SELECT peer_account_id FROM peer_identity_trust WHERE key_changed_unverified = 1", null).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)?.trim()
                if (!id.isNullOrBlank()) ids.add(id)
            }
        }
        return ids
    }

    fun isKeyChangedUnverified(peerAccountId: String): Boolean {
        val clean = peerAccountId.trim()
        if (clean.isEmpty()) return false
        return db.rawQuery(
            "SELECT 1 FROM peer_identity_trust WHERE UPPER(peer_account_id) = UPPER(?) AND key_changed_unverified = 1 LIMIT 1",
            arrayOf(clean)
        ).use { cursor -> cursor.moveToFirst() }
    }
}
