package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class GroupRecord(
    val groupId: String,
    val groupName: String,
    val groupDescription: String = "",
    val groupAvatarUri: String? = null,
    val creatorAccountId: String,
    val currentEpoch: Long = 0L,
    val treeKemRootFingerprint: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val isArchived: Boolean = false,
    val groupAvatarBlobId: String? = null,
    val groupAvatarVersion: Long = 0L,
    val groupAvatarRootKey: ByteArray? = null,
    val groupAvatarShredToken: String? = null,
    val groupAvatarSha256: String? = null,
    val groupAvatarRotateDays: Int = 0,
    val groupAvatarNextRotationAt: Long = 0L
)

/**
 * Encrypted SQLCipher DAO for Group Chat Metadata and TreeKEM MLS Identity.
 */
class GroupDao(private val db: SQLiteDatabase) {

    fun saveGroup(record: GroupRecord) {
        val values = ContentValues().apply {
            put("group_id", record.groupId)
            put("group_name", record.groupName)
            put("group_description", record.groupDescription)
            put("group_avatar_uri", record.groupAvatarUri)
            put("creator_account_id", record.creatorAccountId)
            put("current_epoch", record.currentEpoch)
            put("tree_kem_root_fingerprint", record.treeKemRootFingerprint)
            put("created_at", record.createdAt)
            put("updated_at", record.updatedAt)
            put("is_archived", if (record.isArchived) 1 else 0)
            if (record.groupAvatarBlobId != null) put("group_avatar_blob_id", record.groupAvatarBlobId) else putNull("group_avatar_blob_id")
            put("group_avatar_version", record.groupAvatarVersion)
            if (record.groupAvatarRootKey != null) put("group_avatar_root_key", record.groupAvatarRootKey) else putNull("group_avatar_root_key")
            if (record.groupAvatarShredToken != null) put("group_avatar_shred_token", record.groupAvatarShredToken) else putNull("group_avatar_shred_token")
            if (record.groupAvatarSha256 != null) put("group_avatar_sha256", record.groupAvatarSha256) else putNull("group_avatar_sha256")
            put("group_avatar_rotate_days", record.groupAvatarRotateDays)
            put("group_avatar_next_rotation_at", record.groupAvatarNextRotationAt)
        }
        db.insertWithOnConflict("groups", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getGroup(groupId: String): GroupRecord? {
        val query = "SELECT * FROM groups WHERE group_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(groupId)).use { cursor ->
            if (cursor.moveToFirst()) mapCursorToRecord(cursor) else null
        }
    }

    fun getAllActiveGroups(): List<GroupRecord> {
        val list = mutableListOf<GroupRecord>()
        val query = "SELECT * FROM groups WHERE is_archived = 0 ORDER BY updated_at DESC"
        db.rawQuery(query, null).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(mapCursorToRecord(cursor))
            }
        }
        return list
    }

    fun updateGroupInfo(groupId: String, name: String, description: String, avatarUri: String? = null) {
        val values = ContentValues().apply {
            put("group_name", name)
            put("group_description", description)
            if (avatarUri != null) put("group_avatar_uri", avatarUri)
            put("updated_at", System.currentTimeMillis())
        }
        db.update("groups", values, "group_id = ?", arrayOf(groupId))
    }

    fun updateEpoch(groupId: String, newEpoch: Long, rootFingerprint: String) {
        val values = ContentValues().apply {
            put("current_epoch", newEpoch)
            put("tree_kem_root_fingerprint", rootFingerprint)
            put("updated_at", System.currentTimeMillis())
        }
        db.update("groups", values, "group_id = ?", arrayOf(groupId))
    }

    fun setArchived(groupId: String, isArchived: Boolean) {
        val values = ContentValues().apply {
            put("is_archived", if (isArchived) 1 else 0)
            put("updated_at", System.currentTimeMillis())
        }
        db.update("groups", values, "group_id = ?", arrayOf(groupId))
    }

    fun deleteGroup(groupId: String): Boolean {
        return db.delete("groups", "group_id = ?", arrayOf(groupId)) > 0
    }

    fun updateGroupAvatarState(
        groupId: String,
        avatarUri: String?,
        blobId: String?,
        version: Long,
        rootKey: ByteArray?,
        shredToken: String?,
        sha256: String?,
        rotateDays: Int,
        nextRotationAt: Long
    ) {
        val values = ContentValues().apply {
            if (avatarUri != null) put("group_avatar_uri", avatarUri) else putNull("group_avatar_uri")
            if (blobId != null) put("group_avatar_blob_id", blobId) else putNull("group_avatar_blob_id")
            put("group_avatar_version", version)
            if (rootKey != null) put("group_avatar_root_key", rootKey) else putNull("group_avatar_root_key")
            if (shredToken != null) put("group_avatar_shred_token", shredToken) else putNull("group_avatar_shred_token")
            if (sha256 != null) put("group_avatar_sha256", sha256) else putNull("group_avatar_sha256")
            put("group_avatar_rotate_days", rotateDays)
            put("group_avatar_next_rotation_at", nextRotationAt)
            put("updated_at", System.currentTimeMillis())
        }
        db.update("groups", values, "group_id = ?", arrayOf(groupId))
    }

    fun updateGroupAvatarLocalPath(groupId: String, avatarUri: String?) {
        val values = ContentValues().apply {
            if (avatarUri != null) put("group_avatar_uri", avatarUri) else putNull("group_avatar_uri")
            put("updated_at", System.currentTimeMillis())
        }
        db.update("groups", values, "group_id = ?", arrayOf(groupId))
    }

    private fun mapCursorToRecord(cursor: android.database.Cursor): GroupRecord {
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
        return GroupRecord(
            groupId = cursor.getString(cursor.getColumnIndexOrThrow("group_id")),
            groupName = cursor.getString(cursor.getColumnIndexOrThrow("group_name")),
            groupDescription = cursor.getString(cursor.getColumnIndexOrThrow("group_description")),
            groupAvatarUri = cursor.getString(cursor.getColumnIndexOrThrow("group_avatar_uri")),
            creatorAccountId = cursor.getString(cursor.getColumnIndexOrThrow("creator_account_id")),
            currentEpoch = cursor.getLong(cursor.getColumnIndexOrThrow("current_epoch")),
            treeKemRootFingerprint = cursor.getString(cursor.getColumnIndexOrThrow("tree_kem_root_fingerprint")),
            createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
            updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at")),
            isArchived = cursor.getInt(cursor.getColumnIndexOrThrow("is_archived")) == 1,
            groupAvatarBlobId = optString("group_avatar_blob_id"),
            groupAvatarVersion = optLong("group_avatar_version"),
            groupAvatarRootKey = optBlob("group_avatar_root_key"),
            groupAvatarShredToken = optString("group_avatar_shred_token"),
            groupAvatarSha256 = optString("group_avatar_sha256"),
            groupAvatarRotateDays = optInt("group_avatar_rotate_days"),
            groupAvatarNextRotationAt = optLong("group_avatar_next_rotation_at")
        )
    }
}
