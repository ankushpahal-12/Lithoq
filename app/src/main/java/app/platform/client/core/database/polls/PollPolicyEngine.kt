package app.platform.client.core.database.polls

import app.platform.client.core.database.dao.GroupMemberRecord
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class PollEligibilityDecision(
    val canVote: Boolean,
    val reason: String = ""
)

/**
 * Stateless security & tally policy resolver for Lithoq E2EE polls:
 * - Role-based voter identity visibility (`OWNER` > `ADMIN` > `MEMBER`)
 * - Verified group-role clamping (rejects spoofed creator role assertions)
 * - Voter eligibility (`ALL`, `ADMINS_ONLY`, `SNAPSHOT_ONLY`)
 * - PQ-XDH safety-number verification guard (`verifiedOnly`)
 * - Single, Up-to-K, Multi, Pulse, and Ranked (3/2/1 pts) tally math
 * - Deterministic per-voter option shuffling (FNV-1a)
 */
object PollPolicyEngine {

    private const val ONE_HOUR_MS = 3_600_000L
    private const val TWENTY_FOUR_HOURS_MS = 86_400_000L

    private val closeLabelFormatter =
        DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.US)

    fun resolveMemberRole(
        members: List<GroupMemberRecord>,
        accountId: String,
        isGroup: Boolean,
        fallbackRole: String = "MEMBER"
    ): String {
        if (!isGroup) return "OWNER"
        val cleanId = accountId.trim()
        val matched = members.firstOrNull {
            it.accountId.equals(cleanId, ignoreCase = true) ||
                (cleanId == "self" && it.accountId == "self")
        }
        return when (matched?.role?.trim()?.uppercase(Locale.US)) {
            "OWNER" -> "OWNER"
            "ADMIN" -> "ADMIN"
            "MEMBER" -> "MEMBER"
            else -> when (fallbackRole.trim().uppercase(Locale.US)) {
                "OWNER", "ADMIN" -> fallbackRole.trim().uppercase(Locale.US)
                else -> "MEMBER"
            }
        }
    }

    fun allowedVisibilityRules(creatorRole: String, isGroup: Boolean): List<PollVisibilityRule> {
        if (!isGroup) {
            return listOf(PollVisibilityRule.ALL, PollVisibilityRule.OWNER_ONLY)
        }
        return when (creatorRole.trim().uppercase(Locale.US)) {
            "OWNER" -> listOf(
                PollVisibilityRule.OWNER_ONLY,
                PollVisibilityRule.OWNER_AND_ADMINS,
                PollVisibilityRule.ALL
            )
            "ADMIN" -> listOf(
                PollVisibilityRule.OWNER_AND_ADMINS,
                PollVisibilityRule.OWNER_AND_CREATOR,
                PollVisibilityRule.ALL
            )
            else -> listOf(
                PollVisibilityRule.OWNER_AND_ADMINS,
                PollVisibilityRule.ALL
            )
        }
    }

    /**
     * Prevents privilege escalation via crafted wire payloads: a Member cannot choose `OWNER_ONLY`
     * to hide votes from Group Owner/Admins, and an Admin cannot hide votes from the Group Owner.
     */
    fun sanitizeVisibilityForRole(
        requested: PollVisibilityRule,
        verifiedCreatorRole: String,
        isGroup: Boolean
    ): PollVisibilityRule {
        if (!isGroup) {
            return if (requested == PollVisibilityRule.ALL) PollVisibilityRule.ALL else PollVisibilityRule.OWNER_ONLY
        }
        return when (verifiedCreatorRole.trim().uppercase(Locale.US)) {
            "OWNER" -> when (requested) {
                PollVisibilityRule.OWNER_AND_CREATOR -> PollVisibilityRule.OWNER_AND_ADMINS
                else -> requested
            }
            "ADMIN" -> when (requested) {
                PollVisibilityRule.OWNER_ONLY -> PollVisibilityRule.OWNER_AND_CREATOR
                else -> requested
            }
            else -> when (requested) {
                PollVisibilityRule.ALL -> PollVisibilityRule.ALL
                else -> PollVisibilityRule.OWNER_AND_ADMINS
            }
        }
    }

    fun canViewerSeeVoterNames(
        poll: PollRecord,
        viewerAccountId: String,
        members: List<GroupMemberRecord>,
        isGroup: Boolean
    ): Boolean {
        if (poll.visibilityRule == PollVisibilityRule.ALL) return true
        val cleanViewer = viewerAccountId.trim()
        val cleanCreator = poll.creatorAccountId.trim()
        if (!isGroup) {
            return cleanViewer.isNotBlank() && cleanViewer.equals(cleanCreator, ignoreCase = true)
        }
        val creatorRole = resolveMemberRole(
            members = members,
            accountId = cleanCreator,
            isGroup = true,
            fallbackRole = poll.creatorRoleSnapshot
        )
        val viewerRole = resolveMemberRole(
            members = members,
            accountId = cleanViewer,
            isGroup = true
        )
        val effectiveVis = sanitizeVisibilityForRole(poll.visibilityRule, creatorRole, isGroup = true)
        if (effectiveVis == PollVisibilityRule.ALL) return true

        return when (creatorRole) {
            "OWNER" -> when (viewerRole) {
                "OWNER" -> true
                "ADMIN" -> effectiveVis == PollVisibilityRule.OWNER_AND_ADMINS
                else -> false
            }
            "ADMIN" -> when (viewerRole) {
                "OWNER" -> true
                "ADMIN" -> effectiveVis == PollVisibilityRule.OWNER_AND_ADMINS ||
                    (effectiveVis == PollVisibilityRule.OWNER_AND_CREATOR && cleanViewer.equals(cleanCreator, ignoreCase = true))
                else -> false
            }
            else -> viewerRole == "OWNER" || viewerRole == "ADMIN"
        }
    }

    fun canViewerSeeCounts(poll: PollRecord, hasViewerVoted: Boolean): Boolean {
        if (poll.isClosed) return true
        return when (poll.shieldMode) {
            PollShieldMode.NONE -> true
            PollShieldMode.UNTIL_VOTE -> hasViewerVoted
            PollShieldMode.UNTIL_CLOSE -> false
        }
    }

    fun checkVoterEligibility(
        poll: PollRecord,
        voterAccountId: String,
        members: List<GroupMemberRecord>,
        isGroup: Boolean,
        isKeyChangedUnverified: Boolean,
        isBlocked: Boolean
    ): PollEligibilityDecision {
        if (isBlocked) {
            return PollEligibilityDecision(false, "Blocked members cannot vote")
        }
        if (poll.verifiedOnly && isKeyChangedUnverified) {
            return PollEligibilityDecision(false, "Safety number changed — verify contact before voting")
        }
        if (!isGroup) return PollEligibilityDecision(true)

        val cleanVoter = voterAccountId.trim()
        if (poll.eligibility == PollEligibility.SNAPSHOT_ONLY && poll.snapshotMemberIds.isNotEmpty()) {
            val inSnapshot = poll.snapshotMemberIds.any { it.equals(cleanVoter, ignoreCase = true) }
            if (!inSnapshot) {
                return PollEligibilityDecision(false, "Only existing members when the poll started can vote")
            }
            return PollEligibilityDecision(true)
        }

        val member = members.firstOrNull { it.accountId.equals(cleanVoter, ignoreCase = true) }
        if (member == null) {
            return if (poll.eligibility == PollEligibility.ALL && members.isEmpty()) {
                PollEligibilityDecision(true)
            } else {
                PollEligibilityDecision(false, "Only current group members can vote")
            }
        }

        val role = member.role.trim().uppercase(Locale.US)
        if (poll.eligibility == PollEligibility.ADMINS_ONLY && role != "OWNER" && role != "ADMIN") {
            return PollEligibilityDecision(false, "Only Group Owner & Admins can vote on this poll")
        }
        if (poll.eligibility == PollEligibility.SNAPSHOT_ONLY && member.joinedAt > poll.createdAtMs) {
            return PollEligibilityDecision(false, "Only existing members when the poll started can vote")
        }
        return PollEligibilityDecision(true)
    }

    fun canViewerClosePoll(
        poll: PollRecord,
        viewerAccountId: String,
        members: List<GroupMemberRecord>,
        isGroup: Boolean
    ): Boolean {
        if (poll.isClosed) return false
        if (poll.creatorAccountId.equals(viewerAccountId.trim(), ignoreCase = true)) return true
        if (!isGroup) return false
        return resolveMemberRole(members, viewerAccountId, isGroup = true) == "OWNER"
    }

    fun computeAutoCloseAtMs(
        closeRule: PollCloseRule,
        createdAtMs: Long,
        customCloseAtMs: Long
    ): Long = when (closeRule) {
        PollCloseRule.TIMER_1H -> createdAtMs + ONE_HOUR_MS
        PollCloseRule.TIMER_24H -> createdAtMs + TWENTY_FOUR_HOURS_MS
        PollCloseRule.CUSTOM_DT -> customCloseAtMs.coerceAtLeast(createdAtMs + 60_000L)
        PollCloseRule.MANUAL, PollCloseRule.QUORUM_CUSTOM -> 0L
    }

    fun deterministicOptionOrder(
        options: List<PollOptionRecord>,
        seed: String
    ): List<PollOptionRecord> {
        return options.sortedWith(compareBy<PollOptionRecord> {
            fnv1aHash32("$seed:${it.optionId}")
        }.thenBy { it.optionIndex })
    }

    fun buildUiSummary(
        poll: PollRecord,
        options: List<PollOptionRecord>,
        votes: List<PollVoteRecord>,
        viewerAccountId: String,
        members: List<GroupMemberRecord>,
        isGroup: Boolean,
        peerDisplayName: String,
        blockedAccountIds: Set<String> = emptySet(),
        unverifiedKeyAccountIds: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): PollUiSummary {
        val effectiveClosed = poll.isClosed || (poll.closeAtMs > 0L && nowMs >= poll.closeAtMs)
        val effectivePoll = if (effectiveClosed && !poll.isClosed) poll.copy(isClosed = true) else poll

        val cleanViewer = viewerAccountId.trim()
        val memberById = members.associateBy { it.accountId.lowercase(Locale.US) }
        val sortedCanonicalOptions = options.sortedBy { it.optionIndex }
        val optionNumberById = sortedCanonicalOptions.mapIndexed { index, opt -> opt.optionId to (index + 1) }.toMap()
        val selectionCap = when (effectivePoll.mode) {
            PollMode.PULSE -> 1
            PollMode.RANKED -> minOf(3, sortedCanonicalOptions.size.coerceAtLeast(1))
            PollMode.CHOICE -> if (effectivePoll.choiceCap > 0) effectivePoll.choiceCap else sortedCanonicalOptions.size.coerceAtLeast(1)
        }

        val validOptionIds = sortedCanonicalOptions.map { it.optionId }.toSet()
        var unverifiedHeldCount = 0
        val dedupedVotes = votes
            .sortedWith(compareByDescending<PollVoteRecord> { it.voteSeq }.thenByDescending { it.updatedAtMs })
            .distinctBy { it.voterAccountId.trim().lowercase(Locale.US) }

        val acceptedVotes = dedupedVotes.filter { vote ->
            val boundedPicks = vote.selectedOptionIds.filter { it in validOptionIds }.distinct().take(selectionCap)
            if (boundedPicks.isEmpty()) return@filter false
            val voterKey = vote.voterAccountId.trim().lowercase(Locale.US)
            if (blockedAccountIds.any { it.equals(voterKey, ignoreCase = true) }) {
                return@filter false
            }
            if (effectivePoll.verifiedOnly && unverifiedKeyAccountIds.any { it.equals(voterKey, ignoreCase = true) }) {
                unverifiedHeldCount++
                return@filter false
            }
            val elig = checkVoterEligibility(
                poll = effectivePoll,
                voterAccountId = vote.voterAccountId,
                members = members,
                isGroup = isGroup,
                isKeyChangedUnverified = false,
                isBlocked = false
            )
            elig.canVote
        }

        val viewerEligibility = checkVoterEligibility(
            poll = effectivePoll,
            voterAccountId = cleanViewer,
            members = members,
            isGroup = isGroup,
            isKeyChangedUnverified = unverifiedKeyAccountIds.any { it.equals(cleanViewer, ignoreCase = true) },
            isBlocked = blockedAccountIds.any { it.equals(cleanViewer, ignoreCase = true) }
        )

        val viewerVote = acceptedVotes.firstOrNull { it.voterAccountId.equals(cleanViewer, ignoreCase = true) }
            ?: dedupedVotes.firstOrNull { it.voterAccountId.equals(cleanViewer, ignoreCase = true) }
        val viewerPicks = viewerVote?.selectedOptionIds.orEmpty().filter { it in validOptionIds }.distinct().take(selectionCap)
        val hasViewerVoted = viewerPicks.isNotEmpty()

        val canSeeNames = canViewerSeeVoterNames(effectivePoll, cleanViewer, members, isGroup)
        val canSeeCounts = canViewerSeeCounts(effectivePoll, hasViewerVoted)

        val countsByOption = linkedMapOf<String, Int>()
        val scoresByOption = linkedMapOf<String, Int>()
        val votersByOption = linkedMapOf<String, MutableList<Pair<PollVoteRecord, String>>>()
        for (opt in sortedCanonicalOptions) {
            countsByOption[opt.optionId] = 0
            scoresByOption[opt.optionId] = 0
            votersByOption[opt.optionId] = mutableListOf()
        }

        for (vote in acceptedVotes) {
            val cleanPicks = vote.selectedOptionIds.filter { it in validOptionIds }.distinct().take(selectionCap)
            val voterDisplay = resolveDisplayName(vote.voterAccountId, cleanViewer, memberById, peerDisplayName)
            cleanPicks.forEachIndexed { idx, optId ->
                countsByOption[optId] = (countsByOption[optId] ?: 0) + 1
                val points = if (effectivePoll.mode == PollMode.RANKED) maxOf(1, 3 - idx) else 1
                scoresByOption[optId] = (scoresByOption[optId] ?: 0) + points
                votersByOption[optId]?.add(vote to voterDisplay)
            }
        }

        val totalVoters = acceptedVotes.size
        val totalScore = scoresByOption.values.sum()
        val topScore = scoresByOption.values.maxOrNull() ?: 0
        val winningIds = if (effectiveClosed && topScore > 0) {
            sortedCanonicalOptions.filter { (scoresByOption[it.optionId] ?: 0) == topScore }.map { it.optionId }.toSet()
        } else {
            emptySet()
        }

        val orderedDisplayOptions = if (effectivePoll.shuffleOptions && !effectiveClosed && effectivePoll.mode != PollMode.PULSE) {
            deterministicOptionOrder(sortedCanonicalOptions, "$cleanViewer:${effectivePoll.pollId}")
        } else {
            sortedCanonicalOptions
        }

        val uiOptions = orderedDisplayOptions.map { opt ->
            val count = countsByOption[opt.optionId] ?: 0
            val score = scoresByOption[opt.optionId] ?: 0
            val pct = if (effectivePoll.mode == PollMode.RANKED) {
                if (totalScore > 0) ((score * 100f) / totalScore).toInt() else 0
            } else {
                if (totalVoters > 0) ((count * 100f) / totalVoters).toInt() else 0
            }
            val rankIdx = viewerPicks.indexOf(opt.optionId)
            val votersForOpt = votersByOption[opt.optionId].orEmpty()
            val initials = if (canSeeCounts && canSeeNames) {
                votersForOpt.take(4).map { (_, name) -> extractInitials(name) }
            } else {
                emptyList()
            }
            val firstNote = if (canSeeCounts && canSeeNames && effectivePoll.allowNote) {
                votersForOpt.firstOrNull { (v, _) -> v.note.isNotBlank() }?.let { (v, name) ->
                    "$name: \"${v.note}\""
                }.orEmpty()
            } else if (effectivePoll.allowNote && rankIdx >= 0 && !viewerVote?.note.isNullOrBlank()) {
                "Your note: \"${viewerVote?.note}\""
            } else {
                ""
            }

            PollOptionUiSummary(
                optionId = opt.optionId,
                pollNumber = optionNumberById[opt.optionId] ?: 1,
                label = opt.label,
                voteCount = count,
                score = score,
                percent = pct,
                isSelected = rankIdx >= 0,
                selectedRank = if (rankIdx >= 0) rankIdx + 1 else 0,
                isWinner = opt.optionId in winningIds,
                inlineVoterInitials = initials,
                firstNotePreview = firstNote
            )
        }

        val voterDetails = if (canSeeCounts && canSeeNames) {
            acceptedVotes.sortedBy { it.updatedAtMs }.map { vote ->
                val cleanKey = vote.voterAccountId.trim().lowercase(Locale.US)
                val member = memberById[cleanKey]
                val displayName = resolveDisplayName(vote.voterAccountId, cleanViewer, memberById, peerDisplayName)
                val nums = vote.selectedOptionIds.filter { it in validOptionIds }.distinct().take(selectionCap)
                    .mapNotNull { id -> optionNumberById[id]?.let { "#$it" } }
                val chosenLabel = if (effectivePoll.mode == PollMode.RANKED) {
                    nums.joinToString(" → ")
                } else {
                    nums.joinToString(", ")
                }
                PollVoterDetailItem(
                    accountId = vote.voterAccountId,
                    displayName = displayName,
                    username = member?.username.orEmpty(),
                    chosenNumbersLabel = chosenLabel,
                    note = if (effectivePoll.allowNote) vote.note else "",
                    updatedAtMs = vote.updatedAtMs
                )
            }
        } else {
            emptyList()
        }

        val creatorName = resolveDisplayName(effectivePoll.creatorAccountId, cleanViewer, memberById, peerDisplayName)
        val verifiedCreatorRole = resolveMemberRole(
            members = members,
            accountId = effectivePoll.creatorAccountId,
            isGroup = isGroup,
            fallbackRole = effectivePoll.creatorRoleSnapshot
        )
        val creatorRoleLabel = when {
            !isGroup -> ""
            verifiedCreatorRole == "OWNER" -> "OWNER"
            verifiedCreatorRole == "ADMIN" -> "ADMIN"
            else -> "USER"
        }

        val instructionText = when {
            effectiveClosed -> "Poll closed · Final result"
            !viewerEligibility.canVote -> viewerEligibility.reason
            !canSeeCounts -> if (effectivePoll.shieldMode == PollShieldMode.UNTIL_CLOSE) {
                "Results hidden until poll closes"
            } else {
                "Vote to reveal results"
            }
            !effectivePoll.allowChange && hasViewerVoted -> "Final vote saved"
            effectivePoll.mode == PollMode.PULSE -> "Tap your stance"
            effectivePoll.mode == PollMode.RANKED -> "Tap in order (#1, #2, #3)"
            effectivePoll.choiceCap == 1 -> "Select one"
            effectivePoll.choiceCap > 1 -> "Select up to ${effectivePoll.choiceCap}"
            else -> "Select one or more"
        }

        val rightSubtext = when {
            effectivePoll.closeRule == PollCloseRule.QUORUM_CUSTOM && effectivePoll.quorumTarget > 0 ->
                "$totalVoters/${effectivePoll.quorumTarget}"
            effectivePoll.closeAtMs > 0L && !effectiveClosed ->
                formatRemainingOrCloseDate(effectivePoll.closeAtMs, nowMs)
            else -> ""
        }

        val isCreator = effectivePoll.creatorAccountId.equals(cleanViewer, ignoreCase = true)
        val alreadySuggested = sortedCanonicalOptions.any {
            it.addedByAccountId.equals(cleanViewer, ignoreCase = true)
        }
        val canSuggestOption = effectivePoll.allowSuggestOptions &&
            !effectiveClosed &&
            effectivePoll.mode != PollMode.PULSE &&
            sortedCanonicalOptions.size < PollLimits.MAX_OPTIONS &&
            viewerEligibility.canVote &&
            (isCreator || !alreadySuggested)

        val viewerChosenNums = viewerPicks.mapNotNull { optionNumberById[it]?.let { n -> "#$n" } }
            .let { nums ->
                if (effectivePoll.mode == PollMode.RANKED) nums.joinToString(" → ") else nums.joinToString(", ")
            }

        val winners = sortedCanonicalOptions.filter { it.optionId in winningIds }.map { it.label }

        return PollUiSummary(
            poll = effectivePoll,
            creatorName = creatorName,
            creatorRoleLabel = creatorRoleLabel,
            instructionText = instructionText,
            rightSubtext = rightSubtext,
            canViewerSeeNames = canSeeNames,
            canViewerSeeCounts = canSeeCounts,
            canViewerVote = !effectiveClosed && viewerEligibility.canVote && (effectivePoll.allowChange || !hasViewerVoted),
            eligibilityReason = viewerEligibility.reason,
            canViewerClose = canViewerClosePoll(effectivePoll, cleanViewer, members, isGroup),
            canViewerSuggestOption = canSuggestOption,
            hasViewerVoted = hasViewerVoted,
            viewerNote = if (effectivePoll.allowNote) viewerVote?.note.orEmpty() else "",
            viewerChosenNumbersLabel = viewerChosenNums,
            totalVoters = totalVoters,
            unverifiedHeldCount = unverifiedHeldCount,
            options = uiOptions,
            winningOptionLabels = winners,
            voterDetails = voterDetails
        )
    }

    private fun resolveDisplayName(
        accountId: String,
        viewerAccountId: String,
        memberById: Map<String, GroupMemberRecord>,
        peerDisplayName: String
    ): String {
        val cleanId = accountId.trim()
        if (cleanId.equals(viewerAccountId, ignoreCase = true) || cleanId == "self") {
            return "You"
        }
        val member = memberById[cleanId.lowercase(Locale.US)]
        if (member != null) {
            return member.displayName.takeIf { it.isNotBlank() }
                ?: member.username.takeIf { it.isNotBlank() }
                ?: cleanId
        }
        return peerDisplayName.takeIf { it.isNotBlank() } ?: cleanId
    }

    private fun extractInitials(name: String): String {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return "?"
        if (parts.size == 1) return parts[0].take(2).uppercase(Locale.US)
        return (parts[0].take(1) + parts[1].take(1)).uppercase(Locale.US)
    }

    fun formatCloseDateTime(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        if (epochMs <= 0L) return ""
        return Instant.ofEpochMilli(epochMs).atZone(zoneId).format(closeLabelFormatter)
    }

    private fun formatRemainingOrCloseDate(closeAtMs: Long, nowMs: Long): String {
        val diffMs = closeAtMs - nowMs
        if (diffMs <= 0L) return "Closing"
        val totalMinutes = (diffMs / 60_000L).coerceAtLeast(1L)
        return when {
            totalMinutes < 60L -> "${totalMinutes}m left"
            totalMinutes < 24L * 60L -> "${totalMinutes / 60L}h left"
            else -> "Closes ${formatCloseDateTime(closeAtMs)}"
        }
    }

    private fun fnv1aHash32(input: String): Int {
        var hash = 0x811c9dc5.toInt()
        for (ch in input) {
            hash = hash xor ch.code
            hash *= 0x01000193
        }
        return hash
    }
}
