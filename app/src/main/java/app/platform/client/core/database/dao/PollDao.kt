package app.platform.client.core.database.dao

import android.content.ContentValues
import android.database.Cursor
import app.platform.client.core.database.polls.PollCloseRule
import app.platform.client.core.database.polls.PollEligibility
import app.platform.client.core.database.polls.PollLimits
import app.platform.client.core.database.polls.PollMode
import app.platform.client.core.database.polls.PollOptionRecord
import app.platform.client.core.database.polls.PollRecord
import app.platform.client.core.database.polls.PollShieldMode
import app.platform.client.core.database.polls.PollVisibilityRule
import app.platform.client.core.database.polls.PollVoteRecord
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONArray

/**
 * SQLCipher DAO for encrypted E2EE polls (`polls`, `poll_options`, `poll_votes`).
 * All tallies, role visibility rules, and voter records stay encrypted inside SQLCipher.
 */
class PollDao(private val db: SQLiteDatabase) {

    fun upsertPollWithOptions(poll: PollRecord, options: List<PollOptionRecord>) {
        require(poll.pollId.isNotBlank()) { "pollId must not be blank" }
        require(poll.messageId.isNotBlank()) { "messageId must not be blank" }
        require(poll.conversationId.isNotBlank()) { "conversationId must not be blank" }

        db.beginTransaction()
        try {
            val existing = getPollById(poll.pollId)
            val preserveClosed = existing?.isClosed == true
            val values = ContentValues().apply {
                put("poll_id", poll.pollId)
                put("message_id", poll.messageId)
                put("conversation_id", poll.conversationId)
                put("creator_account_id", poll.creatorAccountId)
                put("creator_role_snapshot", poll.creatorRoleSnapshot)
                put("mode", poll.mode.wireValue)
                put("choice_cap", poll.choiceCap)
                put("question", poll.question)
                put("visibility_rule", poll.visibilityRule.wireValue)
                put("shield_mode", poll.shieldMode.wireValue)
                put("close_rule", poll.closeRule.wireValue)
                put("close_at_ms", poll.closeAtMs)
                put("quorum_target", poll.quorumTarget)
                put("eligibility", poll.eligibility.wireValue)
                put("snapshot_member_ids_json", JSONArray(poll.snapshotMemberIds).toString())
                put("allow_change", if (poll.allowChange) 1 else 0)
                put("allow_suggest_options", if (poll.allowSuggestOptions) 1 else 0)
                put("auto_pin", if (poll.autoPin) 1 else 0)
                put("verified_only", if (poll.verifiedOnly) 1 else 0)
                put("redact_preview", if (poll.redactPreview) 1 else 0)
                put("shuffle_options", if (poll.shuffleOptions) 1 else 0)
                put("allow_note", if (poll.allowNote) 1 else 0)
                put("is_closed", if (preserveClosed || poll.isClosed) 1 else 0)
                val finalClosedBy = if (preserveClosed) existing?.closedByAccountId else poll.closedByAccountId
                if (finalClosedBy != null) put("closed_by_account_id", finalClosedBy) else putNull("closed_by_account_id")
                put("closed_at_ms", if (preserveClosed) (existing?.closedAtMs ?: poll.closedAtMs) else poll.closedAtMs)
                put("created_at_ms", existing?.createdAtMs ?: poll.createdAtMs)
                put("updated_at_ms", maxOf(existing?.updatedAtMs ?: 0L, poll.updatedAtMs))
            }
            db.insertWithOnConflict("polls", null, values, SQLiteDatabase.CONFLICT_REPLACE)

            options.take(PollLimits.MAX_OPTIONS).forEachIndexed { idx, opt ->
                val optValues = ContentValues().apply {
                    put("poll_id", poll.pollId)
                    put("option_id", opt.optionId)
                    put("option_index", opt.optionIndex.takeIf { it >= 0 } ?: idx)
                    put("label", opt.label.trim().take(PollLimits.MAX_OPTION_LEN))
                    put("added_by_account_id", opt.addedByAccountId)
                    put("created_at_ms", opt.createdAtMs)
                }
                db.insertWithOnConflict("poll_options", null, optValues, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getPollById(pollId: String): PollRecord? {
        val query = "SELECT * FROM polls WHERE poll_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(pollId)).use { cursor ->
            if (cursor.moveToFirst()) mapPollCursor(cursor) else null
        }
    }

    fun getPollByMessageId(messageId: String): PollRecord? {
        val query = "SELECT * FROM polls WHERE message_id = ? LIMIT 1"
        return db.rawQuery(query, arrayOf(messageId)).use { cursor ->
            if (cursor.moveToFirst()) mapPollCursor(cursor) else null
        }
    }

    fun getPollsForConversation(conversationId: String): List<PollRecord> {
        val list = mutableListOf<PollRecord>()
        val query = "SELECT * FROM polls WHERE conversation_id = ? ORDER BY created_at_ms ASC"
        db.rawQuery(query, arrayOf(conversationId)).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(mapPollCursor(cursor))
            }
        }
        return list
    }

    fun getOptionsForPoll(pollId: String): List<PollOptionRecord> {
        val list = mutableListOf<PollOptionRecord>()
        val query = "SELECT * FROM poll_options WHERE poll_id = ? ORDER BY option_index ASC, created_at_ms ASC"
        db.rawQuery(query, arrayOf(pollId)).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    PollOptionRecord(
                        pollId = cursor.getString(cursor.getColumnIndexOrThrow("poll_id")),
                        optionId = cursor.getString(cursor.getColumnIndexOrThrow("option_id")),
                        optionIndex = cursor.getInt(cursor.getColumnIndexOrThrow("option_index")),
                        label = cursor.getString(cursor.getColumnIndexOrThrow("label")),
                        addedByAccountId = cursor.getString(cursor.getColumnIndexOrThrow("added_by_account_id")),
                        createdAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("created_at_ms"))
                    )
                )
            }
        }
        return list
    }

    fun getVotesForPoll(pollId: String): List<PollVoteRecord> {
        val list = mutableListOf<PollVoteRecord>()
        val query = "SELECT * FROM poll_votes WHERE poll_id = ? ORDER BY updated_at_ms ASC"
        db.rawQuery(query, arrayOf(pollId)).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(mapVoteCursor(cursor))
            }
        }
        return list
    }

    fun getVoteForVoter(pollId: String, voterAccountId: String): PollVoteRecord? {
        val cleanVoter = voterAccountId.trim()
        if (cleanVoter.isEmpty()) return null
        val query = "SELECT * FROM poll_votes WHERE poll_id = ? AND UPPER(voter_account_id) = UPPER(?) LIMIT 1"
        return db.rawQuery(query, arrayOf(pollId, cleanVoter)).use { cursor ->
            if (cursor.moveToFirst()) mapVoteCursor(cursor) else null
        }
    }

    /**
     * Last-Write-Wins upsert per `(poll_id, voter_account_id)` ordered by `(voteSeq, updatedAtMs)`.
     * Enforces closed-poll freeze, permanent one-shot (`allowChange = false`) immutability,
     * and mode/choiceCap bounds.
     * Returns `true` if the vote was newer and applied, `false` if stale or rejected.
     */
    fun upsertVoteLww(vote: PollVoteRecord): Boolean {
        val cleanVoter = vote.voterAccountId.trim()
        if (vote.pollId.isBlank() || cleanVoter.isBlank()) return false

        db.beginTransaction()
        try {
            val poll = getPollById(vote.pollId)
            if (poll != null && poll.isClosed) return false

            val existing = getVoteForVoter(vote.pollId, cleanVoter)
            if (existing != null) {
                if (vote.voteSeq < existing.voteSeq) return false
                if (vote.voteSeq == existing.voteSeq && vote.updatedAtMs < existing.updatedAtMs) return false
            }

            val normalizedNote = if (poll != null && !poll.allowNote) "" else vote.note.trim().take(PollLimits.MAX_NOTE_LEN)
            var boundedOptionIds = vote.selectedOptionIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (poll != null) {
                val cap = when (poll.mode) {
                    PollMode.PULSE -> 1
                    PollMode.RANKED -> minOf(3, PollLimits.MAX_OPTIONS)
                    PollMode.CHOICE -> if (poll.choiceCap > 0) poll.choiceCap else PollLimits.MAX_OPTIONS
                }
                boundedOptionIds = boundedOptionIds.take(cap)

                if (!poll.allowChange && existing != null && existing.selectedOptionIds.isNotEmpty()) {
                    val picksUnchanged = if (poll.mode == PollMode.RANKED) {
                        boundedOptionIds == existing.selectedOptionIds
                    } else {
                        boundedOptionIds.size == existing.selectedOptionIds.size &&
                            boundedOptionIds.toSet() == existing.selectedOptionIds.toSet()
                    }
                    if (!picksUnchanged) {
                        return false
                    }
                    boundedOptionIds = existing.selectedOptionIds
                }
            }

            db.delete(
                "poll_votes",
                "poll_id = ? AND UPPER(voter_account_id) = UPPER(?)",
                arrayOf(vote.pollId, cleanVoter)
            )

            val arrJson = JSONArray(boundedOptionIds).toString()
            val values = ContentValues().apply {
                put("poll_id", vote.pollId)
                put("voter_account_id", cleanVoter)
                put("selected_option_ids_json", arrJson)
                put("note", normalizedNote)
                put("vote_seq", vote.voteSeq)
                put("updated_at_ms", vote.updatedAtMs)
                put("sync_status", vote.syncStatus)
            }
            db.insertWithOnConflict("poll_votes", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    fun markVoteSynced(pollId: String, voterAccountId: String, expectedSeq: Long) {
        val cleanVoter = voterAccountId.trim()
        if (cleanVoter.isEmpty()) return
        val values = ContentValues().apply {
            put("sync_status", PollVoteRecord.SYNC_SYNCED)
        }
        db.update(
            "poll_votes",
            values,
            "poll_id = ? AND UPPER(voter_account_id) = UPPER(?) AND vote_seq = ?",
            arrayOf(pollId, cleanVoter, expectedSeq.toString())
        )
    }

    fun getPendingVotes(): List<PollVoteRecord> {
        val list = mutableListOf<PollVoteRecord>()
        val query = "SELECT * FROM poll_votes WHERE sync_status = ? ORDER BY updated_at_ms ASC"
        db.rawQuery(query, arrayOf(PollVoteRecord.SYNC_PENDING)).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(mapVoteCursor(cursor))
            }
        }
        return list
    }

    /**
     * Appends a member-suggested option atomically if the poll is open, allows suggestions,
     * has fewer than [PollLimits.MAX_OPTIONS] options, and this user has not already added one.
     */
    fun appendSuggestedOption(option: PollOptionRecord): Boolean {
        db.beginTransaction()
        try {
            val poll = getPollById(option.pollId) ?: return false
            if (poll.isClosed || !poll.allowSuggestOptions || poll.mode == PollMode.PULSE) {
                return false
            }
            val currentOptions = getOptionsForPoll(option.pollId)
            if (currentOptions.size >= PollLimits.MAX_OPTIONS) return false
            if (currentOptions.any { it.optionId == option.optionId }) return true
            val isCreator = poll.creatorAccountId.equals(option.addedByAccountId, ignoreCase = true)
            if (!isCreator && currentOptions.any { it.addedByAccountId.equals(option.addedByAccountId, ignoreCase = true) }) {
                return false
            }
            val nextIndex = (currentOptions.maxOfOrNull { it.optionIndex } ?: -1) + 1
            val values = ContentValues().apply {
                put("poll_id", option.pollId)
                put("option_id", option.optionId)
                put("option_index", nextIndex)
                put("label", option.label.trim().take(PollLimits.MAX_OPTION_LEN))
                put("added_by_account_id", option.addedByAccountId)
                put("created_at_ms", option.createdAtMs)
            }
            db.insertWithOnConflict("poll_options", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    fun markPollClosed(
        pollId: String,
        closedByAccountId: String?,
        closedAtMs: Long
    ): Boolean {
        val values = ContentValues().apply {
            put("is_closed", 1)
            if (closedByAccountId != null) put("closed_by_account_id", closedByAccountId) else putNull("closed_by_account_id")
            put("closed_at_ms", closedAtMs)
            put("updated_at_ms", closedAtMs)
        }
        return db.update("polls", values, "poll_id = ? AND is_closed = 0", arrayOf(pollId)) > 0
    }

    fun getOpenTimedPollsDue(nowMs: Long = System.currentTimeMillis()): List<PollRecord> {
        val list = mutableListOf<PollRecord>()
        val query = """
            SELECT * FROM polls
            WHERE is_closed = 0 AND close_at_ms > 0 AND close_at_ms <= ?
        """.trimIndent()
        db.rawQuery(query, arrayOf(nowMs.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(mapPollCursor(cursor))
            }
        }
        return list
    }

    fun deleteByMessageId(messageId: String) {
        val poll = getPollByMessageId(messageId) ?: return
        deletePollCascade(poll.pollId)
    }

    fun deleteByConversationId(conversationId: String) {
        val ids = mutableListOf<String>()
        db.rawQuery("SELECT poll_id FROM polls WHERE conversation_id = ?", arrayOf(conversationId)).use { cursor ->
            while (cursor.moveToNext()) {
                ids.add(cursor.getString(0))
            }
        }
        db.beginTransaction()
        try {
            ids.forEach { deletePollRows(it) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteAll() {
        db.beginTransaction()
        try {
            db.delete("poll_votes", null, null)
            db.delete("poll_options", null, null)
            db.delete("polls", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun purgeOrphanedAndExpired(nowMs: Long = System.currentTimeMillis()): Int {
        val orphanIds = mutableListOf<String>()
        val query = """
            SELECT p.poll_id FROM polls p
            LEFT JOIN messages m ON m.message_id = p.message_id
            WHERE m.message_id IS NULL
               OR (m.expires_at > 0 AND m.expires_at < ?)
        """.trimIndent()
        db.rawQuery(query, arrayOf(nowMs.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                orphanIds.add(cursor.getString(0))
            }
        }
        if (orphanIds.isEmpty()) return 0
        db.beginTransaction()
        try {
            orphanIds.forEach { deletePollRows(it) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return orphanIds.size
    }

    private fun deletePollCascade(pollId: String) {
        db.beginTransaction()
        try {
            deletePollRows(pollId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun deletePollRows(pollId: String) {
        db.delete("poll_votes", "poll_id = ?", arrayOf(pollId))
        db.delete("poll_options", "poll_id = ?", arrayOf(pollId))
        db.delete("polls", "poll_id = ?", arrayOf(pollId))
    }

    private fun mapPollCursor(cursor: Cursor): PollRecord {
        val closedByIdx = cursor.getColumnIndex("closed_by_account_id")
        val snapIdx = cursor.getColumnIndex("snapshot_member_ids_json")
        val snapshotIds = mutableListOf<String>()
        if (snapIdx >= 0 && !cursor.isNull(snapIdx)) {
            runCatching {
                val arr = JSONArray(cursor.getString(snapIdx).orEmpty())
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotEmpty()) snapshotIds.add(item)
                }
            }
        }
        return PollRecord(
            pollId = cursor.getString(cursor.getColumnIndexOrThrow("poll_id")),
            messageId = cursor.getString(cursor.getColumnIndexOrThrow("message_id")),
            conversationId = cursor.getString(cursor.getColumnIndexOrThrow("conversation_id")),
            creatorAccountId = cursor.getString(cursor.getColumnIndexOrThrow("creator_account_id")),
            creatorRoleSnapshot = cursor.getString(cursor.getColumnIndexOrThrow("creator_role_snapshot")),
            mode = PollMode.fromWire(cursor.getString(cursor.getColumnIndexOrThrow("mode"))),
            choiceCap = cursor.getInt(cursor.getColumnIndexOrThrow("choice_cap")),
            question = cursor.getString(cursor.getColumnIndexOrThrow("question")),
            visibilityRule = PollVisibilityRule.fromWire(cursor.getString(cursor.getColumnIndexOrThrow("visibility_rule"))),
            shieldMode = PollShieldMode.fromWire(cursor.getString(cursor.getColumnIndexOrThrow("shield_mode"))),
            closeRule = PollCloseRule.fromWire(cursor.getString(cursor.getColumnIndexOrThrow("close_rule"))),
            closeAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("close_at_ms")),
            quorumTarget = cursor.getInt(cursor.getColumnIndexOrThrow("quorum_target")),
            eligibility = PollEligibility.fromWire(cursor.getString(cursor.getColumnIndexOrThrow("eligibility"))),
            snapshotMemberIds = snapshotIds.distinct(),
            allowChange = cursor.getInt(cursor.getColumnIndexOrThrow("allow_change")) == 1,
            allowSuggestOptions = cursor.getInt(cursor.getColumnIndexOrThrow("allow_suggest_options")) == 1,
            autoPin = cursor.getInt(cursor.getColumnIndexOrThrow("auto_pin")) == 1,
            verifiedOnly = cursor.getInt(cursor.getColumnIndexOrThrow("verified_only")) == 1,
            redactPreview = cursor.getInt(cursor.getColumnIndexOrThrow("redact_preview")) == 1,
            shuffleOptions = cursor.getInt(cursor.getColumnIndexOrThrow("shuffle_options")) == 1,
            allowNote = cursor.getInt(cursor.getColumnIndexOrThrow("allow_note")) == 1,
            isClosed = cursor.getInt(cursor.getColumnIndexOrThrow("is_closed")) == 1,
            closedByAccountId = if (closedByIdx >= 0 && !cursor.isNull(closedByIdx)) cursor.getString(closedByIdx) else null,
            closedAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("closed_at_ms")),
            createdAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("created_at_ms")),
            updatedAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at_ms"))
        )
    }

    private fun mapVoteCursor(cursor: Cursor): PollVoteRecord {
        val rawJson = cursor.getString(cursor.getColumnIndexOrThrow("selected_option_ids_json")).orEmpty()
        val ids = mutableListOf<String>()
        runCatching {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val item = arr.optString(i).trim()
                if (item.isNotEmpty()) ids.add(item)
            }
        }
        return PollVoteRecord(
            pollId = cursor.getString(cursor.getColumnIndexOrThrow("poll_id")),
            voterAccountId = cursor.getString(cursor.getColumnIndexOrThrow("voter_account_id")),
            selectedOptionIds = ids.distinct(),
            note = cursor.getString(cursor.getColumnIndexOrThrow("note")).orEmpty(),
            voteSeq = cursor.getLong(cursor.getColumnIndexOrThrow("vote_seq")),
            updatedAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at_ms")),
            syncStatus = cursor.getString(cursor.getColumnIndexOrThrow("sync_status")).ifBlank { PollVoteRecord.SYNC_SYNCED }
        )
    }
}
