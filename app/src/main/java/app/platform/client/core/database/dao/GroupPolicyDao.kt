package app.platform.client.core.database.dao

import android.content.ContentValues
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class GroupPolicyRecord(
    val groupId: String,
    val addMemberRole: String = "ALL", // "ALL" or "ADMINS"
    val requireAdminApproval: Boolean = true,
    val sendMessagesRole: String = "ALL", // "ALL" or "ADMINS"
    val sendHistoryRole: String = "ADMINS", // "ADMINS" or "ALL"
    val editSettingsRole: String = "ADMINS", // "ADMINS" or "ALL"
    val isConfidential: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

class GroupPolicyDao(private val db: SQLiteDatabase) {

    fun savePolicies(policies: GroupPolicyRecord) {
        val values = ContentValues().apply {
            put("group_id", policies.groupId)
            put("add_member_role", policies.addMemberRole)
            put("require_admin_approval", if (policies.requireAdminApproval) 1 else 0)
            put("send_messages_role", policies.sendMessagesRole)
            put("send_history_role", policies.sendHistoryRole)
            put("edit_settings_role", policies.editSettingsRole)
            put("is_confidential", if (policies.isConfidential) 1 else 0)
            put("updated_at", policies.updatedAt)
        }
        db.insertWithOnConflict("group_policies", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getPolicies(groupId: String): GroupPolicyRecord {
        val query = "SELECT * FROM group_policies WHERE group_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(groupId)).use { cursor ->
            if (cursor.moveToFirst()) {
                val confCol = cursor.getColumnIndex("is_confidential")
                val isConfidential = confCol >= 0 && !cursor.isNull(confCol) && cursor.getInt(confCol) == 1
                GroupPolicyRecord(
                    groupId = cursor.getString(cursor.getColumnIndexOrThrow("group_id")),
                    addMemberRole = cursor.getString(cursor.getColumnIndexOrThrow("add_member_role")),
                    requireAdminApproval = cursor.getInt(cursor.getColumnIndexOrThrow("require_admin_approval")) == 1,
                    sendMessagesRole = cursor.getString(cursor.getColumnIndexOrThrow("send_messages_role")),
                    sendHistoryRole = cursor.getString(cursor.getColumnIndexOrThrow("send_history_role")),
                    editSettingsRole = cursor.getString(cursor.getColumnIndexOrThrow("edit_settings_role")),
                    isConfidential = isConfidential,
                    updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"))
                )
            } else {
                GroupPolicyRecord(groupId = groupId)
            }
        }
    }
}
