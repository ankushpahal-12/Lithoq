package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class GroupMemberRecord(
    val groupId: String,
    val accountId: String,
    val displayName: String,
    val username: String,
    val role: String, // "OWNER", "ADMIN", "MEMBER"
    val initials: String = "",
    val avatarBgColor: Long = 0xFFE2E8F0,
    val avatarTextColor: Long = 0xFF334155,
    val joinedAt: Long = System.currentTimeMillis()
)

class GroupMemberDao(private val db: SQLiteDatabase) {

    fun saveMember(record: GroupMemberRecord) {
        val values = ContentValues().apply {
            put("group_id", record.groupId)
            put("account_id", record.accountId)
            put("display_name", record.displayName)
            put("username", record.username)
            put("role", record.role)
            put("initials", record.initials)
            put("avatar_bg", record.avatarBgColor)
            put("avatar_color", record.avatarTextColor)
            put("joined_at", record.joinedAt)
        }
        db.insertWithOnConflict("group_members", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun saveMembers(members: List<GroupMemberRecord>) {
        db.beginTransaction()
        try {
            members.forEach { saveMember(it) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getMembersForGroup(groupId: String): List<GroupMemberRecord> {
        val members = mutableListOf<GroupMemberRecord>()
        val query = "SELECT * FROM group_members WHERE group_id = ? ORDER BY CASE role WHEN 'OWNER' THEN 1 WHEN 'ADMIN' THEN 2 ELSE 3 END, joined_at ASC"
        db.rawQuery(query, arrayOf(groupId)).use { cursor ->
            while (cursor.moveToNext()) {
                members.add(
                    GroupMemberRecord(
                        groupId = cursor.getString(cursor.getColumnIndexOrThrow("group_id")),
                        accountId = cursor.getString(cursor.getColumnIndexOrThrow("account_id")),
                        displayName = cursor.getString(cursor.getColumnIndexOrThrow("display_name")),
                        username = cursor.getString(cursor.getColumnIndexOrThrow("username")),
                        role = cursor.getString(cursor.getColumnIndexOrThrow("role")),
                        initials = cursor.getString(cursor.getColumnIndexOrThrow("initials")),
                        avatarBgColor = cursor.getLong(cursor.getColumnIndexOrThrow("avatar_bg")),
                        avatarTextColor = cursor.getLong(cursor.getColumnIndexOrThrow("avatar_color")),
                        joinedAt = cursor.getLong(cursor.getColumnIndexOrThrow("joined_at"))
                    )
                )
            }
        }
        return members
    }

    fun updateMemberRole(groupId: String, accountId: String, newRole: String) {
        val values = ContentValues().apply {
            put("role", newRole)
        }
        db.update("group_members", values, "group_id = ? AND account_id = ?", arrayOf(groupId, accountId))
    }

    fun updateGroupAdmins(groupId: String, adminAccountIds: Set<String>) {
        db.beginTransaction()
        try {
            val members = getMembersForGroup(groupId)
            for (member in members) {
                if (member.role != "OWNER") {
                    val targetRole = if (adminAccountIds.contains(member.accountId)) "ADMIN" else "MEMBER"
                    if (member.role != targetRole) {
                        updateMemberRole(groupId, member.accountId, targetRole)
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun removeMember(groupId: String, accountId: String) {
        db.delete("group_members", "group_id = ? AND account_id = ?", arrayOf(groupId, accountId))
    }

    fun resolveMemberRoleWithCreatorFallback(groupId: String, accountId: String): String? {
        if (groupId.isBlank() || accountId.isBlank()) return null
        val rosterRole = getMembersForGroup(groupId)
            .firstOrNull { it.accountId.equals(accountId, ignoreCase = true) }
            ?.role
        if (!rosterRole.isNullOrBlank()) return rosterRole
        val creatorId = GroupDao(db).getGroup(groupId)?.creatorAccountId
        return if (creatorId != null && creatorId.equals(accountId, ignoreCase = true)) "OWNER" else null
    }
}
