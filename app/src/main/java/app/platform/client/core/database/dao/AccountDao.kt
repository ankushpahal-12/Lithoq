package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class AccountRecord(
    val accountId: String,
    val username: String,
    val displayName: String,
    val recoveryEmail: String?,
    val masterRecoveryPublicKey: ByteArray,
    val argon2PinSalt: ByteArray,
    val createdAt: Long,
    val isPanicLocked: Boolean,
    val avatarBlobId: String? = null,
    val avatarVersion: Long = 0L,
    val avatarVisibility: String = "CONTACTS_ONLY",
    val avatarRootKey: ByteArray? = null,
    val avatarShredToken: String? = null,
    val avatarLocalPath: String? = null,
    val avatarRotateDays: Int = 0,
    val avatarNextRotationAt: Long = 0L
)

class AccountDao(private val db: SQLiteDatabase) {

    fun saveAccount(account: AccountRecord) {
        val values = ContentValues().apply {
            put("account_id", account.accountId)
            put("username", account.username)
            put("display_name", account.displayName)
            put("recovery_email", account.recoveryEmail)
            put("master_recovery_public_key", account.masterRecoveryPublicKey)
            put("argon2_pin_salt", account.argon2PinSalt)
            put("created_at", account.createdAt)
            put("is_panic_locked", if (account.isPanicLocked) 1 else 0)
            put("avatar_blob_id", account.avatarBlobId)
            put("avatar_version", account.avatarVersion)
            put("avatar_visibility", account.avatarVisibility)
            if (account.avatarRootKey != null) {
                put("avatar_root_key", account.avatarRootKey)
            } else {
                putNull("avatar_root_key")
            }
            put("avatar_shred_token", account.avatarShredToken)
            put("avatar_local_path", account.avatarLocalPath)
            put("avatar_rotate_days", account.avatarRotateDays)
            put("avatar_next_rotation_at", account.avatarNextRotationAt)
        }
        db.insertWithOnConflict("accounts", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getAccount(): AccountRecord? {
        val query = "SELECT * FROM accounts LIMIT 1"
        return db.rawQuery(query, null).use { cursor ->
            if (cursor.moveToFirst()) {
                val recoveryCol = cursor.getColumnIndexOrThrow("recovery_email")
                fun optString(col: String): String? {
                    val idx = cursor.getColumnIndex(col)
                    return if (idx >= 0 && !cursor.isNull(idx)) cursor.getString(idx) else null
                }
                fun optBlob(col: String): ByteArray? {
                    val idx = cursor.getColumnIndex(col)
                    return if (idx >= 0 && !cursor.isNull(idx)) cursor.getBlob(idx) else null
                }
                fun optLong(col: String, fallback: Long = 0L): Long {
                    val idx = cursor.getColumnIndex(col)
                    return if (idx >= 0 && !cursor.isNull(idx)) cursor.getLong(idx) else fallback
                }
                fun optInt(col: String, fallback: Int = 0): Int {
                    val idx = cursor.getColumnIndex(col)
                    return if (idx >= 0 && !cursor.isNull(idx)) cursor.getInt(idx) else fallback
                }
                AccountRecord(
                    accountId = cursor.getString(cursor.getColumnIndexOrThrow("account_id")),
                    username = cursor.getString(cursor.getColumnIndexOrThrow("username")),
                    displayName = cursor.getString(cursor.getColumnIndexOrThrow("display_name")),
                    recoveryEmail = if (cursor.isNull(recoveryCol)) null else cursor.getString(recoveryCol),
                    masterRecoveryPublicKey = cursor.getBlob(cursor.getColumnIndexOrThrow("master_recovery_public_key")),
                    argon2PinSalt = cursor.getBlob(cursor.getColumnIndexOrThrow("argon2_pin_salt")),
                    createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
                    isPanicLocked = cursor.getInt(cursor.getColumnIndexOrThrow("is_panic_locked")) == 1,
                    avatarBlobId = optString("avatar_blob_id"),
                    avatarVersion = optLong("avatar_version"),
                    avatarVisibility = optString("avatar_visibility") ?: "CONTACTS_ONLY",
                    avatarRootKey = optBlob("avatar_root_key"),
                    avatarShredToken = optString("avatar_shred_token"),
                    avatarLocalPath = optString("avatar_local_path"),
                    avatarRotateDays = optInt("avatar_rotate_days"),
                    avatarNextRotationAt = optLong("avatar_next_rotation_at")
                )
            } else {
                null
            }
        }
    }

    fun updateAvatarState(
        accountId: String,
        blobId: String?,
        version: Long,
        visibility: String,
        rootKey: ByteArray?,
        shredToken: String?,
        localPath: String?,
        rotateDays: Int,
        nextRotationAt: Long
    ) {
        val values = ContentValues().apply {
            if (blobId != null) put("avatar_blob_id", blobId) else putNull("avatar_blob_id")
            put("avatar_version", version)
            put("avatar_visibility", visibility)
            if (rootKey != null) put("avatar_root_key", rootKey) else putNull("avatar_root_key")
            if (shredToken != null) put("avatar_shred_token", shredToken) else putNull("avatar_shred_token")
            if (localPath != null) put("avatar_local_path", localPath) else putNull("avatar_local_path")
            put("avatar_rotate_days", rotateDays)
            put("avatar_next_rotation_at", nextRotationAt)
        }
        db.update("accounts", values, "account_id = ?", arrayOf(accountId))
    }

    fun clearLocalAvatarVisualOnly() {
        val values = ContentValues().apply {
            putNull("avatar_local_path")
            putNull("avatar_root_key")
            putNull("avatar_shred_token")
            putNull("avatar_blob_id")
            put("avatar_rotate_days", 0)
            put("avatar_next_rotation_at", 0L)
        }
        db.update("accounts", values, null, null)
    }

    fun setPanicLock(accountId: String, isLocked: Boolean) {
        val values = ContentValues().apply {
            put("is_panic_locked", if (isLocked) 1 else 0)
        }
        db.update("accounts", values, "account_id = ?", arrayOf(accountId))
    }

    fun updateProfile(accountId: String, displayName: String?, recoveryEmail: String?) {
        val values = ContentValues().apply {
            if (displayName != null) put("display_name", displayName)
            if (recoveryEmail != null) put("recovery_email", recoveryEmail)
        }
        if (values.size() > 0) {
            db.update("accounts", values, "account_id = ?", arrayOf(accountId))
        }
    }

    fun deleteAccount() {
        db.delete("accounts", null, null)
    }
}