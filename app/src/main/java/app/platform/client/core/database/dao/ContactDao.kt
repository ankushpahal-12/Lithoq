package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class ContactRecord(
    val lookupHash: ByteArray, // 32 bytes OPRF lookup hash
    val encryptedPayload: ByteArray,
    val recipientAccountId: String?,
    val safetyNumber: String?,
    val isVerified: Boolean,
    val updatedAt: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ContactRecord) return false
        return lookupHash.contentEquals(other.lookupHash) &&
                encryptedPayload.contentEquals(other.encryptedPayload) &&
                recipientAccountId == other.recipientAccountId &&
                safetyNumber == other.safetyNumber &&
                isVerified == other.isVerified &&
                updatedAt == other.updatedAt
    }

    override fun hashCode(): Int {
        var result = lookupHash.contentHashCode()
        result = 31 * result + encryptedPayload.contentHashCode()
        result = 31 * result + (recipientAccountId?.hashCode() ?: 0)
        result = 31 * result + (safetyNumber?.hashCode() ?: 0)
        result = 31 * result + isVerified.hashCode()
        result = 31 * result + updatedAt.hashCode()
        return result
    }
}

class ContactDao(private val db: SQLiteDatabase) {

    fun saveContact(contact: ContactRecord) {
        val values = ContentValues().apply {
            put("lookup_hash", contact.lookupHash)
            put("encrypted_payload", contact.encryptedPayload)
            put("recipient_account_id", contact.recipientAccountId)
            put("safety_number", contact.safetyNumber)
            put("is_verified", if (contact.isVerified) 1 else 0)
            put("updated_at", contact.updatedAt)
        }
        db.insertWithOnConflict("contacts", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun findContactByLookupHash(lookupHash: ByteArray): ContactRecord? {
        val hex = lookupHash.joinToString("") { "%02X".format(it) }
        return findContactByLookupHash(hex)
    }

    fun findContactByLookupHash(lookupHashHex: String): ContactRecord? {
        val query = "SELECT * FROM contacts WHERE hex(lookup_hash) = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(lookupHashHex.uppercase())).use { cursor ->
            if (cursor.moveToFirst()) {
                ContactRecord(
                    lookupHash = cursor.getBlob(cursor.getColumnIndexOrThrow("lookup_hash")),
                    encryptedPayload = cursor.getBlob(cursor.getColumnIndexOrThrow("encrypted_payload")),
                    recipientAccountId = cursor.getString(cursor.getColumnIndexOrThrow("recipient_account_id")),
                    safetyNumber = cursor.getString(cursor.getColumnIndexOrThrow("safety_number")),
                    isVerified = cursor.getInt(cursor.getColumnIndexOrThrow("is_verified")) == 1,
                    updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"))
                )
            } else {
                null
            }
        }
    }

    fun deleteContact(lookupHash: ByteArray) {
        val hex = lookupHash.joinToString("") { "%02X".format(it) }
        db.delete("contacts", "hex(lookup_hash) = ?", arrayOf(hex))
    }

    fun getAllContacts(): List<ContactRecord> {
        val contacts = mutableListOf<ContactRecord>()
        val query = "SELECT * FROM contacts ORDER BY updated_at DESC"
        db.rawQuery(query, null).use { cursor ->
            while (cursor.moveToNext()) {
                contacts.add(
                    ContactRecord(
                        lookupHash = cursor.getBlob(cursor.getColumnIndexOrThrow("lookup_hash")),
                        encryptedPayload = cursor.getBlob(cursor.getColumnIndexOrThrow("encrypted_payload")),
                        recipientAccountId = cursor.getString(cursor.getColumnIndexOrThrow("recipient_account_id")),
                        safetyNumber = cursor.getString(cursor.getColumnIndexOrThrow("safety_number")),
                        isVerified = cursor.getInt(cursor.getColumnIndexOrThrow("is_verified")) == 1,
                        updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"))
                    )
                )
            }
        }
        return contacts
    }
}
