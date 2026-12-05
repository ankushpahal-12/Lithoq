package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class IdentityKeyRecord(
    val ed25519PublicKey: ByteArray,
    val ed25519PrivateKey: ByteArray,
    val kyberPublicKey: ByteArray,
    val kyberPrivateKey: ByteArray,
    val createdAt: Long,
    val continuitySignature: ByteArray? = null,
    val mldsaPublicKey: ByteArray? = null,
    val mldsaPrivateKey: ByteArray? = null
)

class IdentityKeyDao(private val db: SQLiteDatabase) {
  
    fun saveIdentityKeys(record: IdentityKeyRecord) {
        val values = ContentValues().apply {
            put("id", 1) // singleton record
            put("ed25519_public_key", record.ed25519PublicKey)
            put("ed25519_private_key", record.ed25519PrivateKey)
            put("kyber_public_key", record.kyberPublicKey)
            put("kyber_private_key", record.kyberPrivateKey)
            put("created_at", record.createdAt)
            if (record.continuitySignature != null) {
                put("continuity_signature", record.continuitySignature)
            } else {
                putNull("continuity_signature")
            }
            if (record.mldsaPublicKey != null) {
                put("mldsa_public_key", record.mldsaPublicKey)
            } else {
                putNull("mldsa_public_key")
            }
            if (record.mldsaPrivateKey != null) {
                put("mldsa_private_key", record.mldsaPrivateKey)
            } else {
                putNull("mldsa_private_key")
            }
        }
        db.insertWithOnConflict("identity_keys", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getIdentityKeys(): IdentityKeyRecord? {
        val query = "SELECT * FROM identity_keys WHERE id = 1"
        return db.rawQuery(query, null).use { cursor ->
            if (cursor.moveToFirst()) {
                val sigCol = cursor.getColumnIndex("continuity_signature")
                val sigBytes = if (sigCol >= 0 && !cursor.isNull(sigCol)) cursor.getBlob(sigCol) else null
                val mldsaPubCol = cursor.getColumnIndex("mldsa_public_key")
                val mldsaPubBytes = if (mldsaPubCol >= 0 && !cursor.isNull(mldsaPubCol)) cursor.getBlob(mldsaPubCol) else null
                val mldsaPrivCol = cursor.getColumnIndex("mldsa_private_key")
                val mldsaPrivBytes = if (mldsaPrivCol >= 0 && !cursor.isNull(mldsaPrivCol)) cursor.getBlob(mldsaPrivCol) else null
                IdentityKeyRecord(
                    ed25519PublicKey = cursor.getBlob(cursor.getColumnIndexOrThrow("ed25519_public_key")),
                    ed25519PrivateKey = cursor.getBlob(cursor.getColumnIndexOrThrow("ed25519_private_key")),
                    kyberPublicKey = cursor.getBlob(cursor.getColumnIndexOrThrow("kyber_public_key")),
                    kyberPrivateKey = cursor.getBlob(cursor.getColumnIndexOrThrow("kyber_private_key")),
                    createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
                    continuitySignature = sigBytes,
                    mldsaPublicKey = mldsaPubBytes,
                    mldsaPrivateKey = mldsaPrivBytes
                )
            } else {
                null
            }
        }
    }

    fun updateContinuitySignature(signature: ByteArray) {
        val values = ContentValues().apply {
            put("continuity_signature", signature)
        }
        db.update("identity_keys", values, "id = 1", null)
    }

    fun deleteIdentityKeys() {
        db.delete("identity_keys", null, null)
    }
}