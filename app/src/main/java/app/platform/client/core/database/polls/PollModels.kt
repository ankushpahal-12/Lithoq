package app.platform.client.core.database.polls

import androidx.compose.runtime.Immutable

object PollLimits {
    const val MIN_OPTIONS = 2
    const val MAX_OPTIONS = 12
    const val MAX_QUESTION_LEN = 240
    const val MAX_OPTION_LEN = 100
    const val MAX_NOTE_LEN = 40
    const val DEFAULT_QUORUM = 4
}

enum class PollMode(val wireValue: String) {
    CHOICE("CHOICE"),
    PULSE("PULSE"),
    RANKED("RANKED");

    companion object {
        fun fromWire(raw: String?): PollMode =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: CHOICE
    }
}

enum class PollVisibilityRule(val wireValue: String) {
    OWNER_ONLY("OWNER_ONLY"),
    OWNER_AND_ADMINS("OWNER_AND_ADMINS"),
    OWNER_AND_CREATOR("OWNER_AND_CREATOR"),
    ALL("ALL");

    companion object {
        fun fromWire(raw: String?): PollVisibilityRule =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: OWNER_AND_ADMINS
    }
}

enum class PollShieldMode(val wireValue: String) {
    NONE("NONE"),
    UNTIL_VOTE("UNTIL_VOTE"),
    UNTIL_CLOSE("UNTIL_CLOSE");

    companion object {
        fun fromWire(raw: String?): PollShieldMode =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: NONE
    }
}

enum class PollCloseRule(val wireValue: String) {
    MANUAL("MANUAL"),
    TIMER_1H("TIMER_1H"),
    TIMER_24H("TIMER_24H"),
    QUORUM_CUSTOM("QUORUM_CUSTOM"),
    CUSTOM_DT("CUSTOM_DT");

    companion object {
        fun fromWire(raw: String?): PollCloseRule =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: MANUAL
    }
}

enum class PollEligibility(val wireValue: String) {
    ALL("ALL"),
    ADMINS_ONLY("ADMINS_ONLY"),
    SNAPSHOT_ONLY("SNAPSHOT_ONLY");

    companion object {
        fun fromWire(raw: String?): PollEligibility =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: ALL
    }
}

data class PollRecord(
    val pollId: String,
    val messageId: String,
    val conversationId: String,
    val creatorAccountId: String,
    val creatorRoleSnapshot: String = "MEMBER",
    val mode: PollMode = PollMode.CHOICE,
    val choiceCap: Int = 1,
    val question: String,
    val visibilityRule: PollVisibilityRule = PollVisibilityRule.OWNER_AND_ADMINS,
    val shieldMode: PollShieldMode = PollShieldMode.NONE,
    val closeRule: PollCloseRule = PollCloseRule.MANUAL,
    val closeAtMs: Long = 0L,
    val quorumTarget: Int = 0,
    val eligibility: PollEligibility = PollEligibility.ALL,
    val snapshotMemberIds: List<String> = emptyList(),
    val allowChange: Boolean = true,
    val allowSuggestOptions: Boolean = false,
    val autoPin: Boolean = false,
    val verifiedOnly: Boolean = false,
    val redactPreview: Boolean = false,
    val shuffleOptions: Boolean = false,
    val allowNote: Boolean = true,
    val isClosed: Boolean = false,
    val closedByAccountId: String? = null,
    val closedAtMs: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class PollOptionRecord(
    val pollId: String,
    val optionId: String,
    val optionIndex: Int,
    val label: String,
    val addedByAccountId: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class PollVoteRecord(
    val pollId: String,
    val voterAccountId: String,
    val selectedOptionIds: List<String>,
    val note: String = "",
    val voteSeq: Long = 1L,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val syncStatus: String = SYNC_SYNCED
) {
    companion object {
        const val SYNC_SYNCED = "SYNCED"
        const val SYNC_PENDING = "PENDING"
    }
}

@Immutable
data class CreatePollDraft(
    val mode: PollMode = PollMode.CHOICE,
    val choiceCap: Int = 1,
    val question: String = "",
    val options: List<String> = listOf("", ""),
    val visibilityRule: PollVisibilityRule = PollVisibilityRule.OWNER_AND_ADMINS,
    val shieldMode: PollShieldMode = PollShieldMode.NONE,
    val closeRule: PollCloseRule = PollCloseRule.MANUAL,
    val customCloseAtMs: Long = 0L,
    val customQuorumTarget: Int = PollLimits.DEFAULT_QUORUM,
    val eligibility: PollEligibility = PollEligibility.ALL,
    val allowChange: Boolean = true,
    val allowSuggestOptions: Boolean = false,
    val autoPin: Boolean = false,
    val verifiedOnly: Boolean = false,
    val redactPreview: Boolean = false,
    val shuffleOptions: Boolean = false,
    val allowNote: Boolean = true
)

@Immutable
data class PollVoterDetailItem(
    val accountId: String,
    val displayName: String,
    val username: String,
    val chosenNumbersLabel: String,
    val note: String,
    val updatedAtMs: Long
)

@Immutable
data class PollOptionUiSummary(
    val optionId: String,
    val pollNumber: Int,
    val label: String,
    val voteCount: Int,
    val score: Int,
    val percent: Int,
    val isSelected: Boolean,
    val selectedRank: Int,
    val isWinner: Boolean,
    val inlineVoterInitials: List<String>,
    val firstNotePreview: String
)

@Immutable
data class PollUiSummary(
    val poll: PollRecord,
    val creatorName: String,
    val creatorRoleLabel: String,
    val instructionText: String,
    val rightSubtext: String,
    val canViewerSeeNames: Boolean,
    val canViewerSeeCounts: Boolean,
    val canViewerVote: Boolean,
    val eligibilityReason: String,
    val canViewerClose: Boolean,
    val canViewerSuggestOption: Boolean,
    val hasViewerVoted: Boolean,
    val viewerNote: String,
    val viewerChosenNumbersLabel: String,
    val totalVoters: Int,
    val unverifiedHeldCount: Int,
    val options: List<PollOptionUiSummary>,
    val winningOptionLabels: List<String>,
    val voterDetails: List<PollVoterDetailItem>
)
