package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class PrekeyRecord(
    val keyId: Int,
    val keyType: String, // 'SIGNED_PREKEY', 'KYBER_SIGNED_PREKEY', 'OTPK'
    val curve25519PublicKey: ByteArray,
    val curve25519PrivateKey: ByteArray,
    val kyberPublicKey: ByteArray,
    val kyberPrivateKey: ByteArray,
    val signature: ByteArray?,
    val isConsumed: Boolean,
    val createdAt: Long,
    val pqcSignature: ByteArray? = null
)

class PrekeyDao(private val db: SQLiteDatabase) {

    fun savePrekeys(prekeys: List<PrekeyRecord>) {
        db.beginTransaction()
        try {
            for (pk in prekeys) {
                val values = ContentValues().apply {
                    put("key_id", pk.keyId)
                    put("key_type", pk.keyType)
                    put("curve25519_public_key", pk.curve25519PublicKey)
                    put("curve25519_private_key", pk.curve25519PrivateKey)
                    put("kyber_public_key", pk.kyberPublicKey)
                    put("kyber_private_key", pk.kyberPrivateKey)
                    put("signature", pk.signature)
                    if (pk.pqcSignature != null) {
                        put("pqc_signature", pk.pqcSignature)
                    } else {
                        putNull("pqc_signature")
                    }
                    put("is_consumed", if (pk.isConsumed) 1 else 0)
                    put("created_at", pk.createdAt)
                }
                db.insertWithOnConflict("prekeys", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getActiveSignedPrekey(): PrekeyRecord? {
        val query = "SELECT * FROM prekeys WHERE key_type = 'SIGNED_PREKEY' ORDER BY key_id DESC LIMIT 1"
        return db.rawQuery(query, null).use { cursor ->
            if (cursor.moveToFirst()) mapCursorToRecord(cursor) else null
        }
    }

    fun getSignedPrekey(keyId: Int): PrekeyRecord? {
        val query = "SELECT * FROM prekeys WHERE key_type = 'SIGNED_PREKEY' AND key_id = ?"
        return db.rawQuery(query, arrayOf(keyId.toString())).use { cursor ->
            if (cursor.moveToFirst()) mapCursorToRecord(cursor) else null
        }
    }

    fun getActiveKyberSignedPrekey(): PrekeyRecord? {
        val query = "SELECT * FROM prekeys WHERE key_type = 'KYBER_SIGNED_PREKEY' ORDER BY key_id DESC LIMIT 1"
        return db.rawQuery(query, null).use { cursor ->
            if (cursor.moveToFirst()) mapCursorToRecord(cursor) else null
        }
    }

    fun getKyberSignedPrekey(keyId: Int): PrekeyRecord? {
        val query = "SELECT * FROM prekeys WHERE key_type = 'KYBER_SIGNED_PREKEY' AND key_id = ?"
        return db.rawQuery(query, arrayOf(keyId.toString())).use { cursor ->
            if (cursor.moveToFirst()) mapCursorToRecord(cursor) else null
        }
    }

    fun getOtpk(keyId: Int): PrekeyRecord? {
        val query = "SELECT * FROM prekeys WHERE key_type = 'OTPK' AND key_id = ?"
        return db.rawQuery(query, arrayOf(keyId.toString())).use { cursor ->
            if (cursor.moveToFirst()) mapCursorToRecord(cursor) else null
        }
    }

    fun getAvailableOtpkCount(): Long {
        val query = "SELECT COUNT(*) FROM prekeys WHERE key_type = 'OTPK' AND is_consumed = 0"
        return db.rawQuery(query, null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        }
    }

    fun getMaxOtpkKeyId(): Int {
        val query = "SELECT COALESCE(MAX(key_id), 0) FROM prekeys WHERE key_type = 'OTPK'"
        return db.rawQuery(query, null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun markPrekeyConsumed(keyId: Int, keyType: String) {
        val values = ContentValues().apply {
            put("is_consumed", 1)
        }
        db.update("prekeys", values, "key_id = ? AND key_type = ?", arrayOf(keyId.toString(), keyType))
    }

    /**
     * Purges expired historical prekey private material beyond the 14-day transition window while
     * guaranteeing:
     * 1. At least the latest 2 Signed Prekey pairs (SIGNED_PREKEY & KYBER_SIGNED_PREKEY) are always
     *    retained so active sessions and delayed offline PQXDH handshakes never break.
     * 2. The highest OTPK key_id row is preserved so getMaxOtpkKeyId() stays strictly monotonic.
     * 3. Unconsumed OTPKs (is_consumed = 0) are never removed.
     */
    fun purgeExpiredHistoricalPrekeys(cutoffEpochMs: Long): Int {
        var totalDeleted = 0
        val cutoffArg = cutoffEpochMs.toString()
        val spkWhereClause =
            "key_type = ? AND created_at < ? AND key_id NOT IN (" +
                "SELECT key_id FROM prekeys WHERE key_type = ? ORDER BY key_id DESC LIMIT 2" +
                ")"
        val otpkWhereClause =
            "key_type = 'OTPK' AND is_consumed = 1 AND created_at < ? AND " +
                "key_id < (SELECT COALESCE(MAX(key_id), 0) FROM prekeys WHERE key_type = 'OTPK')"

        db.beginTransaction()
        try {
            totalDeleted += db.delete(
                "prekeys",
                spkWhereClause,
                arrayOf("SIGNED_PREKEY", cutoffArg, "SIGNED_PREKEY")
            )
            totalDeleted += db.delete(
                "prekeys",
                spkWhereClause,
                arrayOf("KYBER_SIGNED_PREKEY", cutoffArg, "KYBER_SIGNED_PREKEY")
            )
            totalDeleted += db.delete(
                "prekeys",
                otpkWhereClause,
                arrayOf(cutoffArg)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return totalDeleted
    }

    fun deleteAllPrekeys(): Int {
        return db.delete("prekeys", null, null)
    }

    private fun mapCursorToRecord(cursor: android.database.Cursor): PrekeyRecord {
        val pqcSigCol = cursor.getColumnIndex("pqc_signature")
        val pqcSig = if (pqcSigCol >= 0 && !cursor.isNull(pqcSigCol)) cursor.getBlob(pqcSigCol) else null
        return PrekeyRecord(
            keyId = cursor.getInt(cursor.getColumnIndexOrThrow("key_id")),
            keyType = cursor.getString(cursor.getColumnIndexOrThrow("key_type")),
            curve25519PublicKey = cursor.getBlob(cursor.getColumnIndexOrThrow("curve25519_public_key")),
            curve25519PrivateKey = cursor.getBlob(cursor.getColumnIndexOrThrow("curve25519_private_key")),
            kyberPublicKey = cursor.getBlob(cursor.getColumnIndexOrThrow("kyber_public_key")),
            kyberPrivateKey = cursor.getBlob(cursor.getColumnIndexOrThrow("kyber_private_key")),
            signature = cursor.getBlob(cursor.getColumnIndexOrThrow("signature")),
            isConsumed = cursor.getInt(cursor.getColumnIndexOrThrow("is_consumed")) == 1,
            createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
            pqcSignature = pqcSig
        )
    }
}