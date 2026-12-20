package app.platform.client.repository

import android.content.Context
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.GroupMemberDao
import app.platform.client.core.database.dao.GroupMemberRecord
import app.platform.client.core.database.dao.GroupPolicyDao
import app.platform.client.core.database.dao.MessageDao
import app.platform.client.core.database.dao.PeerIdentityTrustDao
import app.platform.client.core.database.dao.PollDao
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.polls.PollCloseRule
import app.platform.client.core.database.polls.PollCloseWirePayload
import app.platform.client.core.database.polls.PollEligibility
import app.platform.client.core.database.polls.PollLimits
import app.platform.client.core.database.polls.PollMode
import app.platform.client.core.database.polls.PollOptionRecord
import app.platform.client.core.database.polls.PollOptionWirePayload
import app.platform.client.core.database.polls.PollPolicyEngine
import app.platform.client.core.database.polls.PollRecord
import app.platform.client.core.database.polls.PollShieldMode
import app.platform.client.core.database.polls.PollUiSummary
import app.platform.client.core.database.polls.PollVisibilityRule
import app.platform.client.core.database.polls.PollVoteRecord
import app.platform.client.core.database.polls.PollVoteWirePayload
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.database.polls.PollWirePayload
import app.platform.client.core.database.polls.CreatePollDraft
import app.platform.client.core.database.polls.PollSuggestOptionWirePayload
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.session.ClientSessionState
import app.platform.client.core.session.SessionManager
import app.platform.client.ui.screens.chat.ChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.util.UUID

sealed class PollActionOutcome {
    data class Success(val message: String = "") : PollActionOutcome()
    data class Rejected(val reason: String) : PollActionOutcome()
}

/**
 * Coordinates SQLCipher poll persistence, E2EE poll creation & silent control sync
 * (`[[LQPOLL:1|...]]`, `[[LQVOTE:1|...]]`, `[[LQPOLL_OPT:1|...]]`, `[[LQPOLL_CLOSE:1|...]]`),
 * role-governed privacy, eligibility enforcement, quorum/timer auto-closing, and offline retry.
 */
class PollRepository private constructor() {

    private val flushVotesMutex = Mutex()
    private val messageRepository by lazy { MessageRepository() }

    companion object {
        @Volatile
        private var instance: PollRepository? = null

        private val _pollUpdates = MutableSharedFlow<String>(extraBufferCapacity = 64)
        val pollUpdates: SharedFlow<String> = _pollUpdates.asSharedFlow()

        fun getInstance(): PollRepository {
            return instance ?: synchronized(this) {
                instance ?: PollRepository().also { instance = it }
            }
        }

        fun notifyPollsChanged(conversationId: String = "*") {
            _pollUpdates.tryEmit(conversationId)
        }
    }

    /**
     * Stages and validates a sealed [PollWirePayload] from [CreatePollDraft] after enforcing
     * local group send permissions and role-based visibility rules.
     */
    suspend fun stageDraftPoll(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        draft: CreatePollDraft
    ): Result<PollWirePayload> = withContext(Dispatchers.IO) {
        try {
            val cleanQuestion = draft.question.trim().take(PollLimits.MAX_QUESTION_LEN)
            if (cleanQuestion.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Enter a poll question first"))
            }

            val isGroup = conversationId.startsWith("group_") || peerAccountId.startsWith("group_")
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val currentAccountId = SessionManager.getInstance(context).getAccountId()?.trim()
                ?.takeIf { it.isNotBlank() } ?: "local_user"
            val members = if (isGroup) GroupMemberDao(db).getMembersForGroup(conversationId) else emptyList()
            val creatorRole = PollPolicyEngine.resolveMemberRole(members, currentAccountId, isGroup)

            if (isGroup && GroupPolicyDao(db).getPolicies(conversationId).sendMessagesRole == "ADMINS") {
                if (creatorRole != "OWNER" && creatorRole != "ADMIN") {
                    return@withContext Result.failure(
                        SecurityException("Only group admins can create polls here")
                    )
                }
            }

            val now = System.currentTimeMillis()
            val options = if (draft.mode == PollMode.PULSE) {
                PollWireCodec.pulseDefaultOptions(currentAccountId)
            } else {
                val cleaned = draft.options.map { it.trim().take(PollLimits.MAX_OPTION_LEN) }.filter { it.isNotEmpty() }
                if (cleaned.size < PollLimits.MIN_OPTIONS) {
                    return@withContext Result.failure(IllegalArgumentException("Fill at least 2 options"))
                }
                cleaned.take(PollLimits.MAX_OPTIONS).mapIndexed { index, label ->
                    PollOptionWirePayload(
                        id = "opt_${index + 1}_${UUID.randomUUID().toString().take(8)}",
                        label = label,
                        addedBy = currentAccountId
                    )
                }
            }

            val sanitizedVis = PollPolicyEngine.sanitizeVisibilityForRole(
                requested = draft.visibilityRule,
                verifiedCreatorRole = creatorRole,
                isGroup = isGroup
            )
            val closeAtMs = PollPolicyEngine.computeAutoCloseAtMs(
                closeRule = draft.closeRule,
                createdAtMs = now,
                customCloseAtMs = draft.customCloseAtMs
            )
            val quorumTarget = if (draft.closeRule == PollCloseRule.QUORUM_CUSTOM) {
                draft.customQuorumTarget.coerceIn(2, 500)
            } else {
                0
            }
            val snapshotIds = if (isGroup && draft.eligibility == PollEligibility.SNAPSHOT_ONLY) {
                members.map { it.accountId.trim() }.filter { it.isNotEmpty() }.distinct()
            } else {
                emptyList()
            }

            val payload = PollWirePayload(
                pollId = UUID.randomUUID().toString(),
                creatorAccountId = currentAccountId,
                creatorRole = creatorRole,
                mode = draft.mode.wireValue,
                choiceCap = when (draft.mode) {
                    PollMode.PULSE -> 1
                    PollMode.RANKED -> minOf(3, options.size)
                    PollMode.CHOICE -> draft.choiceCap.coerceIn(0, options.size)
                },
                question = cleanQuestion,
                visibility = sanitizedVis.wireValue,
                shield = draft.shieldMode.wireValue,
                closeRule = draft.closeRule.wireValue,
                closeAtMs = closeAtMs,
                quorumTarget = quorumTarget,
                eligibility = draft.eligibility.wireValue,
                snapshotMemberIds = snapshotIds,
                allowChange = draft.allowChange,
                allowSuggest = if (draft.mode == PollMode.PULSE) false else draft.allowSuggestOptions,
                autoPin = draft.autoPin,
                verifiedOnly = draft.verifiedOnly,
                redactPreview = draft.redactPreview,
                shuffle = draft.shuffleOptions,
                allowNote = draft.allowNote,
                createdAtMs = now,
                options = options
            )
            Result.success(payload)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Merges updated Poll Settings into a staged [PollWirePayload] cleanly prior to broadcast.
     */
    suspend fun applySettingsAndSendPoll(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        stagedPayload: PollWirePayload,
        updatedDraft: CreatePollDraft
    ): Result<ChatMessage> = withContext(Dispatchers.IO) {
        val isGroup = conversationId.startsWith("group_") || peerAccountId.startsWith("group_")
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val currentAccountId = SessionManager.getInstance(context).getAccountId()?.trim()
            ?.takeIf { it.isNotBlank() } ?: stagedPayload.creatorAccountId
        val members = if (isGroup) GroupMemberDao(db).getMembersForGroup(conversationId) else emptyList()
        val creatorRole = PollPolicyEngine.resolveMemberRole(members, currentAccountId, isGroup)
        if (isGroup && GroupPolicyDao(db).getPolicies(conversationId).sendMessagesRole == "ADMINS") {
            if (creatorRole != "OWNER" && creatorRole != "ADMIN") {
                return@withContext Result.failure(
                    SecurityException("Only group admins can create polls here")
                )
            }
        }
        val resolvedPeerId = resolvePeerAccountId(db, conversationId, peerAccountId)
        if (!isGroup && MessageDao(db).isUserBlocked(resolvedPeerId)) {
            return@withContext Result.failure(
                SecurityException("Unblock this contact before sending a poll")
            )
        }
        val now = System.currentTimeMillis()
        val sanitizedVis = PollPolicyEngine.sanitizeVisibilityForRole(
            requested = updatedDraft.visibilityRule,
            verifiedCreatorRole = creatorRole,
            isGroup = isGroup
        )
        val closeAtMs = PollPolicyEngine.computeAutoCloseAtMs(
            closeRule = updatedDraft.closeRule,
            createdAtMs = now,
            customCloseAtMs = updatedDraft.customCloseAtMs
        )
        val quorumTarget = if (updatedDraft.closeRule == PollCloseRule.QUORUM_CUSTOM) {
            updatedDraft.customQuorumTarget.coerceIn(2, 500)
        } else {
            0
        }
        val snapshotIds = if (isGroup && updatedDraft.eligibility == PollEligibility.SNAPSHOT_ONLY) {
            members.map { it.accountId.trim() }.filter { it.isNotEmpty() }.distinct()
        } else {
            emptyList()
        }
        val finalPayload = stagedPayload.copy(
            creatorAccountId = currentAccountId,
            creatorRole = creatorRole,
            choiceCap = when (PollMode.fromWire(stagedPayload.mode)) {
                PollMode.PULSE -> 1
                PollMode.RANKED -> minOf(3, stagedPayload.options.size)
                PollMode.CHOICE -> updatedDraft.choiceCap.coerceIn(0, stagedPayload.options.size)
            },
            visibility = sanitizedVis.wireValue,
            shield = updatedDraft.shieldMode.wireValue,
            closeRule = updatedDraft.closeRule.wireValue,
            closeAtMs = closeAtMs,
            quorumTarget = quorumTarget,
            eligibility = updatedDraft.eligibility.wireValue,
            snapshotMemberIds = snapshotIds,
            allowChange = updatedDraft.allowChange,
            allowSuggest = if (PollMode.fromWire(stagedPayload.mode) == PollMode.PULSE) {
                false
            } else {
                updatedDraft.allowSuggestOptions
            },
            autoPin = updatedDraft.autoPin,
            verifiedOnly = updatedDraft.verifiedOnly,
            redactPreview = updatedDraft.redactPreview,
            shuffle = updatedDraft.shuffleOptions,
            allowNote = updatedDraft.allowNote,
            createdAtMs = now
        )
        val res = messageRepository.sendPollMessage(
            context = context,
            conversationId = conversationId,
            peerAccountId = resolvePeerAccountId(db, conversationId, peerAccountId),
            pollPayload = finalPayload
        )
        if (res.isSuccess) {
            notifyPollsChanged(conversationId)
        }
        res
    }

    /**
     * Persists a newly created poll inside SQLCipher (used on both outgoing & verified inbound paths).
     */
    fun persistPollRecordInDb(
        db: SQLiteDatabase,
        conversationId: String,
        messageId: String,
        authenticatedSenderId: String,
        isGroup: Boolean,
        senderIsBlocked: Boolean,
        payload: PollWirePayload,
        fallbackTimestampMs: Long,
        applyAutoPin: Boolean = true,
        emitChange: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): PollRecord {
        val members = if (isGroup) GroupMemberDao(db).getMembersForGroup(conversationId) else emptyList()
        val verifiedCreatorId = authenticatedSenderId.trim().ifBlank { payload.creatorAccountId }
        val verifiedRole = PollPolicyEngine.resolveMemberRole(
            members = members,
            accountId = verifiedCreatorId,
            isGroup = isGroup,
            fallbackRole = payload.creatorRole
        )
        val sanitizedVis = PollPolicyEngine.sanitizeVisibilityForRole(
            requested = PollVisibilityRule.fromWire(payload.visibility),
            verifiedCreatorRole = verifiedRole,
            isGroup = isGroup
        )
        val createdAt = payload.createdAtMs.takeIf { it > 0L } ?: fallbackTimestampMs
        val alreadyExpired = payload.closeAtMs > 0L && nowMs >= payload.closeAtMs
        val pollDao = PollDao(db)
        val existingCollision = pollDao.getPollById(payload.pollId)
        val scopedPollId = if (
            existingCollision != null &&
            (!existingCollision.conversationId.equals(conversationId, ignoreCase = true) ||
                existingCollision.messageId != messageId)
        ) {
            "${payload.pollId}:$messageId"
        } else {
            payload.pollId
        }
        val record = PollRecord(
            pollId = scopedPollId,
            messageId = messageId,
            conversationId = conversationId,
            creatorAccountId = verifiedCreatorId,
            creatorRoleSnapshot = verifiedRole,
            mode = PollMode.fromWire(payload.mode),
            choiceCap = payload.choiceCap,
            question = payload.question,
            visibilityRule = sanitizedVis,
            shieldMode = PollShieldMode.fromWire(payload.shield),
            closeRule = PollCloseRule.fromWire(payload.closeRule),
            closeAtMs = payload.closeAtMs,
            quorumTarget = payload.quorumTarget,
            eligibility = PollEligibility.fromWire(payload.eligibility),
            snapshotMemberIds = payload.snapshotMemberIds,
            allowChange = payload.allowChange,
            allowSuggestOptions = payload.allowSuggest && PollMode.fromWire(payload.mode) != PollMode.PULSE,
            autoPin = payload.autoPin,
            verifiedOnly = payload.verifiedOnly,
            redactPreview = payload.redactPreview,
            shuffleOptions = payload.shuffle,
            allowNote = payload.allowNote,
            isClosed = alreadyExpired,
            closedByAccountId = if (alreadyExpired) verifiedCreatorId else null,
            closedAtMs = if (alreadyExpired) payload.closeAtMs else 0L,
            createdAtMs = createdAt,
            updatedAtMs = fallbackTimestampMs
        )
        val optionRecords = payload.options.mapIndexed { idx, opt ->
            PollOptionRecord(
                pollId = scopedPollId,
                optionId = opt.id,
                optionIndex = idx,
                label = opt.label,
                addedByAccountId = opt.addedBy.ifBlank { verifiedCreatorId },
                createdAtMs = createdAt
            )
        }
        pollDao.upsertPollWithOptions(record, optionRecords)
        if (!record.isClosed && record.closeRule == PollCloseRule.QUORUM_CUSTOM) {
            maybeAutoCloseByQuorumInDb(db, record, members, isGroup, nowMs)
        }
        if (applyAutoPin && record.autoPin && !senderIsBlocked) {
            MessageDao(db).setMessagePinned(conversationId, messageId, true)
        }
        if (emitChange) {
            notifyPollsChanged(conversationId)
        }
        return record
    }

    /**
     * Handles incoming silent poll control frames (`[[LQVOTE:1|...]]`, `[[LQPOLL_OPT:1|...]]`,
     * `[[LQPOLL_CLOSE:1|...]]`) verified inside PQ-ratchet / TreeKEM without creating chat bubbles.
     */
    fun handleInboundControlPacketInDb(
        db: SQLiteDatabase,
        conversationId: String,
        authenticatedSenderId: String,
        rawControlContent: String,
        isGroup: Boolean,
        senderIsBlocked: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val cleanSender = authenticatedSenderId.trim()
        if (cleanSender.isBlank()) return false
        val pollDao = PollDao(db)
        val members = if (isGroup) GroupMemberDao(db).getMembersForGroup(conversationId) else emptyList()

        PollWireCodec.decodeVote(rawControlContent)?.let { voteWire ->
            val poll = pollDao.getPollById(voteWire.pollId)
            if (poll != null) {
                if (!poll.conversationId.equals(conversationId, ignoreCase = true)) return true
                if (poll.closeAtMs > 0L && nowMs >= poll.closeAtMs && !poll.isClosed) {
                    pollDao.markPollClosed(poll.pollId, poll.creatorAccountId, poll.closeAtMs)
                    notifyPollsChanged(conversationId)
                    return true
                }
                val isKeyChanged = PeerIdentityTrustDao(db).isKeyChangedUnverified(cleanSender)
                val elig = PollPolicyEngine.checkVoterEligibility(
                    poll = poll,
                    voterAccountId = cleanSender,
                    members = members,
                    isGroup = isGroup,
                    isKeyChangedUnverified = isKeyChanged,
                    isBlocked = senderIsBlocked
                )
                if (!elig.canVote) return true
            } else if (senderIsBlocked) {
                return true
            }

            val applied = pollDao.upsertVoteLww(
                PollVoteRecord(
                    pollId = voteWire.pollId,
                    voterAccountId = cleanSender,
                    selectedOptionIds = voteWire.optionIds,
                    note = voteWire.note,
                    voteSeq = voteWire.voteSeq,
                    updatedAtMs = voteWire.updatedAtMs.takeIf { it > 0L } ?: nowMs,
                    syncStatus = PollVoteRecord.SYNC_SYNCED
                )
            )
            if (applied && poll != null) {
                maybeAutoCloseByQuorumInDb(db, poll, members, isGroup, nowMs)
            }
            notifyPollsChanged(conversationId)
            return true
        }

        PollWireCodec.decodeSuggestOption(rawControlContent)?.let { optWire ->
            val poll = pollDao.getPollById(optWire.pollId) ?: return true
            if (!poll.conversationId.equals(conversationId, ignoreCase = true)) return true
            val isKeyChanged = PeerIdentityTrustDao(db).isKeyChangedUnverified(cleanSender)
            val elig = PollPolicyEngine.checkVoterEligibility(
                poll = poll,
                voterAccountId = cleanSender,
                members = members,
                isGroup = isGroup,
                isKeyChangedUnverified = isKeyChanged,
                isBlocked = senderIsBlocked
            )
            if (!elig.canVote) return true
            val added = pollDao.appendSuggestedOption(
                PollOptionRecord(
                    pollId = optWire.pollId,
                    optionId = optWire.optionId,
                    optionIndex = Int.MAX_VALUE,
                    label = optWire.label,
                    addedByAccountId = cleanSender,
                    createdAtMs = optWire.createdAtMs.takeIf { it > 0L } ?: nowMs
                )
            )
            if (added) notifyPollsChanged(conversationId)
            return true
        }

        PollWireCodec.decodeClose(rawControlContent)?.let { closeWire ->
            val poll = pollDao.getPollById(closeWire.pollId) ?: return true
            if (!poll.conversationId.equals(conversationId, ignoreCase = true)) return true
            if (PollPolicyEngine.canViewerClosePoll(poll, cleanSender, members, isGroup)) {
                pollDao.markPollClosed(
                    pollId = closeWire.pollId,
                    closedByAccountId = cleanSender,
                    closedAtMs = closeWire.closedAtMs.takeIf { it > 0L } ?: nowMs
                )
                notifyPollsChanged(conversationId)
            }
            return true
        }

        return false
    }

    suspend fun castOrUpdateVote(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        pollId: String,
        selectedOptionIds: List<String>,
        noteOverride: String? = null
    ): PollActionOutcome = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val pollDao = PollDao(db)
        val poll = pollDao.getPollById(pollId)
            ?: return@withContext PollActionOutcome.Rejected("Poll not found")
        val now = System.currentTimeMillis()
        if (poll.isClosed || (poll.closeAtMs > 0L && now >= poll.closeAtMs)) {
            if (!poll.isClosed && poll.closeAtMs > 0L) {
                pollDao.markPollClosed(pollId, poll.creatorAccountId, poll.closeAtMs)
                notifyPollsChanged(poll.conversationId)
            }
            return@withContext PollActionOutcome.Rejected("Poll is closed and locked")
        }

        val myAccountId = SessionManager.getInstance(context).getAccountId()?.trim()
            ?.takeIf { it.isNotBlank() } ?: "local_user"
        val isGroup = poll.conversationId.startsWith("group_")
        val members = if (isGroup) GroupMemberDao(db).getMembersForGroup(poll.conversationId) else emptyList()
        val isBlocked = MessageDao(db).isUserBlocked(myAccountId)
        val isKeyChanged = PeerIdentityTrustDao(db).isKeyChangedUnverified(myAccountId)
        val elig = PollPolicyEngine.checkVoterEligibility(
            poll = poll,
            voterAccountId = myAccountId,
            members = members,
            isGroup = isGroup,
            isKeyChangedUnverified = isKeyChanged,
            isBlocked = isBlocked
        )
        if (!elig.canVote) {
            return@withContext PollActionOutcome.Rejected(elig.reason)
        }

        val existing = pollDao.getVoteForVoter(pollId, myAccountId)
        val picksMatchExisting = existing != null && if (poll.mode == PollMode.RANKED) {
            selectedOptionIds == existing.selectedOptionIds
        } else {
            selectedOptionIds.size == existing.selectedOptionIds.size &&
                selectedOptionIds.toSet() == existing.selectedOptionIds.toSet()
        }
        if (!poll.allowChange && existing != null && existing.selectedOptionIds.isNotEmpty()) {
            if (noteOverride == null || !picksMatchExisting) {
                return@withContext PollActionOutcome.Rejected("Final vote mode: your vote is locked")
            }
        }

        val validIds = pollDao.getOptionsForPoll(pollId).map { it.optionId }.toSet()
        val cap = when (poll.mode) {
            PollMode.PULSE -> 1
            PollMode.RANKED -> minOf(3, validIds.size.coerceAtLeast(1))
            PollMode.CHOICE -> if (poll.choiceCap > 0) poll.choiceCap else validIds.size.coerceAtLeast(1)
        }
        val cleanPicks = if (!poll.allowChange && existing != null && existing.selectedOptionIds.isNotEmpty()) {
            existing.selectedOptionIds
        } else {
            selectedOptionIds.filter { it in validIds }.distinct().take(cap)
        }
        val finalNote = if (!poll.allowNote) "" else (noteOverride ?: existing?.note.orEmpty()).trim().take(PollLimits.MAX_NOTE_LEN)
        val nextSeq = (existing?.voteSeq ?: 0L) + 1L

        val applied = pollDao.upsertVoteLww(
            PollVoteRecord(
                pollId = pollId,
                voterAccountId = myAccountId,
                selectedOptionIds = cleanPicks,
                note = finalNote,
                voteSeq = nextSeq,
                updatedAtMs = now,
                syncStatus = PollVoteRecord.SYNC_PENDING
            )
        )
        if (!applied) {
            return@withContext PollActionOutcome.Rejected("Could not save vote")
        }

        val autoClosed = maybeAutoCloseByQuorumInDb(db, poll, members, isGroup, now)
        notifyPollsChanged(poll.conversationId)

        val wireControl = PollWireCodec.encodeVote(
            PollVoteWirePayload(
                pollId = pollId,
                optionIds = cleanPicks,
                note = finalNote,
                voteSeq = nextSeq,
                updatedAtMs = now
            )
        )
        val targetPeerId = resolvePeerAccountId(db, conversationId, peerAccountId)
        val sent = messageRepository.sendSilentPollControl(
            context = context,
            conversationId = conversationId,
            peerAccountId = targetPeerId,
            rawControlPayload = wireControl
        )
        if (sent) {
            pollDao.markVoteSynced(pollId, myAccountId, nextSeq)
        }

        val notice = when {
            autoClosed -> "Quorum reached — Poll decided!"
            !poll.allowChange && cleanPicks.isNotEmpty() && noteOverride == null -> "One-shot vote sealed over E2EE"
            else -> ""
        }
        PollActionOutcome.Success(notice)
    }

    suspend fun suggestOption(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        pollId: String,
        label: String
    ): PollActionOutcome = withContext(Dispatchers.IO) {
        val cleanLabel = label.trim().take(PollLimits.MAX_OPTION_LEN)
        if (cleanLabel.isEmpty()) {
            return@withContext PollActionOutcome.Rejected("Enter an option first")
        }
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val pollDao = PollDao(db)
        val poll = pollDao.getPollById(pollId)
            ?: return@withContext PollActionOutcome.Rejected("Poll not found")
        val now = System.currentTimeMillis()
        if (poll.isClosed || (poll.closeAtMs > 0L && now >= poll.closeAtMs)) {
            return@withContext PollActionOutcome.Rejected("Poll is already closed")
        }
        if (!poll.allowSuggestOptions || poll.mode == PollMode.PULSE) {
            return@withContext PollActionOutcome.Rejected("Suggestions are disabled for this poll")
        }
        val myAccountId = SessionManager.getInstance(context).getAccountId()?.trim()
            ?.takeIf { it.isNotBlank() } ?: "local_user"
        val isGroup = poll.conversationId.startsWith("group_")
        val members = if (isGroup) GroupMemberDao(db).getMembersForGroup(poll.conversationId) else emptyList()
        val elig = PollPolicyEngine.checkVoterEligibility(
            poll = poll,
            voterAccountId = myAccountId,
            members = members,
            isGroup = isGroup,
            isKeyChangedUnverified = PeerIdentityTrustDao(db).isKeyChangedUnverified(myAccountId),
            isBlocked = false
        )
        if (!elig.canVote) {
            return@withContext PollActionOutcome.Rejected(elig.reason)
        }

        val optionId = "sug_${UUID.randomUUID().toString().take(8)}"
        val inserted = pollDao.appendSuggestedOption(
            PollOptionRecord(
                pollId = pollId,
                optionId = optionId,
                optionIndex = Int.MAX_VALUE,
                label = cleanLabel,
                addedByAccountId = myAccountId,
                createdAtMs = now
            )
        )
        if (!inserted) {
            return@withContext PollActionOutcome.Rejected("Option limit reached (12 max or 1 per voter)")
        }
        notifyPollsChanged(poll.conversationId)

        val wire = PollWireCodec.encodeSuggestOption(
            PollSuggestOptionWirePayload(
                pollId = pollId,
                optionId = optionId,
                label = cleanLabel,
                createdAtMs = now
            )
        )
        messageRepository.sendSilentPollControl(
            context = context,
            conversationId = conversationId,
            peerAccountId = resolvePeerAccountId(db, conversationId, peerAccountId),
            rawControlPayload = wire
        )
        PollActionOutcome.Success("Option added to poll")
    }

    suspend fun closePollNow(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        pollId: String
    ): PollActionOutcome = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val pollDao = PollDao(db)
        val poll = pollDao.getPollById(pollId)
            ?: return@withContext PollActionOutcome.Rejected("Poll not found")
        val myAccountId = SessionManager.getInstance(context).getAccountId()?.trim()
            ?.takeIf { it.isNotBlank() } ?: "local_user"
        val isGroup = poll.conversationId.startsWith("group_")
        val members = if (isGroup) GroupMemberDao(db).getMembersForGroup(poll.conversationId) else emptyList()

        if (!PollPolicyEngine.canViewerClosePoll(poll, myAccountId, members, isGroup)) {
            return@withContext PollActionOutcome.Rejected("Only the poll creator or group owner can close this poll")
        }
        val now = System.currentTimeMillis()
        pollDao.markPollClosed(pollId, myAccountId, now)
        notifyPollsChanged(poll.conversationId)

        val wire = PollWireCodec.encodeClose(PollCloseWirePayload(pollId = pollId, closedAtMs = now))
        messageRepository.sendSilentPollControl(
            context = context,
            conversationId = conversationId,
            peerAccountId = resolvePeerAccountId(db, conversationId, peerAccountId),
            rawControlPayload = wire
        )
        PollActionOutcome.Success("Poll locked · Winner finalized")
    }

    suspend fun loadSummariesForConversation(
        context: Context,
        conversationId: String,
        peerDisplayName: String
    ): Map<String, PollUiSummary> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val pollDao = PollDao(db)
        val messageDao = MessageDao(db)
        val now = System.currentTimeMillis()

        // 1. Close overdue timed polls
        pollDao.getOpenTimedPollsDue(now).forEach { overdue ->
            pollDao.markPollClosed(overdue.pollId, overdue.creatorAccountId, overdue.closeAtMs)
        }

        // 2. Lazily hydrate any POLL messages restored from backups or imported archives
        val isGroup = conversationId.startsWith("group_")
        val blockedIds = messageDao.getBlockedIdentifiersSet()
        val unhydratedPolls = messageDao.getUnhydratedPollMessages(conversationId)
        for (msg in unhydratedPolls) {
            val decoded = PollWireCodec.decodePoll(msg.content) ?: continue
            val isSenderBlocked = msg.status == "QUARANTINED" ||
                blockedIds.any { it.equals(msg.senderAccountId, ignoreCase = true) }
            persistPollRecordInDb(
                db = db,
                conversationId = conversationId,
                messageId = msg.messageId,
                authenticatedSenderId = msg.senderAccountId,
                isGroup = isGroup,
                senderIsBlocked = isSenderBlocked,
                payload = decoded,
                fallbackTimestampMs = msg.timestamp,
                applyAutoPin = false,
                emitChange = false,
                nowMs = now
            )
        }

        // 3. Build UI summaries keyed by messageId
        val myAccountId = SessionManager.getInstance(context).getAccountId()?.trim()
            ?.takeIf { it.isNotBlank() } ?: "local_user"
        val members = if (isGroup) GroupMemberDao(db).getMembersForGroup(conversationId) else emptyList()
        val unverifiedIds = PeerIdentityTrustDao(db).getUnverifiedKeyChangedPeerIds()

        val polls = pollDao.getPollsForConversation(conversationId)
        val map = LinkedHashMap<String, PollUiSummary>(polls.size)
        for (poll in polls) {
            val options = pollDao.getOptionsForPoll(poll.pollId)
            val votes = pollDao.getVotesForPoll(poll.pollId)
            map[poll.messageId] = PollPolicyEngine.buildUiSummary(
                poll = poll,
                options = options,
                votes = votes,
                viewerAccountId = myAccountId,
                members = members,
                isGroup = isGroup,
                peerDisplayName = peerDisplayName,
                blockedAccountIds = blockedIds,
                unverifiedKeyAccountIds = unverifiedIds,
                nowMs = now
            )
        }
        map
    }

    suspend fun flushPendingVotes(context: Context): Int = withContext(Dispatchers.IO) {
        if (!NetworkModule.isOnline(context)) return@withContext 0
        if (SessionManager.getInstance(context).currentClientState(context) != ClientSessionState.ACTIVE) {
            return@withContext 0
        }
        flushVotesMutex.withLock {
            if (!NetworkModule.isOnline(context)) return@withLock 0
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            val pollDao = PollDao(db)
            val pending = pollDao.getPendingVotes()
            var flushed = 0
            for (vote in pending) {
                val poll = pollDao.getPollById(vote.pollId) ?: continue
                val keepQuorumVote = poll.closeRule == PollCloseRule.QUORUM_CUSTOM &&
                    poll.closedAtMs > 0L &&
                    vote.updatedAtMs <= poll.closedAtMs
                if (poll.isClosed && !keepQuorumVote) {
                    pollDao.markVoteSynced(vote.pollId, vote.voterAccountId, vote.voteSeq)
                    continue
                }
                val peerId = resolvePeerAccountId(db, poll.conversationId, poll.conversationId)
                val wire = PollWireCodec.encodeVote(
                    PollVoteWirePayload(
                        pollId = vote.pollId,
                        optionIds = vote.selectedOptionIds,
                        note = vote.note,
                        voteSeq = vote.voteSeq,
                        updatedAtMs = vote.updatedAtMs
                    )
                )
                val ok = messageRepository.sendSilentPollControl(
                    context = context,
                    conversationId = poll.conversationId,
                    peerAccountId = peerId,
                    rawControlPayload = wire
                )
                if (ok) {
                    pollDao.markVoteSynced(vote.pollId, vote.voterAccountId, vote.voteSeq)
                    flushed++
                }
            }
            flushed
        }
    }

    private fun resolvePeerAccountId(
        db: SQLiteDatabase,
        conversationId: String,
        requestedPeerId: String
    ): String {
        if (conversationId.startsWith("group_")) return conversationId
        val cleanReq = requestedPeerId.trim()
        if (cleanReq.isNotEmpty() &&
            !cleanReq.equals(conversationId, ignoreCase = true) &&
            !cleanReq.startsWith("peer_", ignoreCase = true)
        ) {
            return cleanReq
        }
        val convPeer = ConversationDao(db).getConversation(conversationId)?.peerAccountId?.trim()
        return convPeer?.takeIf { it.isNotEmpty() } ?: cleanReq.ifEmpty { conversationId }
    }

    private fun maybeAutoCloseByQuorumInDb(
        db: SQLiteDatabase,
        poll: PollRecord,
        members: List<GroupMemberRecord>,
        isGroup: Boolean,
        nowMs: Long
    ): Boolean {
        if (poll.isClosed || poll.closeRule != PollCloseRule.QUORUM_CUSTOM || poll.quorumTarget <= 0) {
            return false
        }
        val pollDao = PollDao(db)
        val validOptionIds = pollDao.getOptionsForPoll(poll.pollId).map { it.optionId }.toSet()
        val blockedIds = MessageDao(db).getBlockedIdentifiersSet()
        val unverifiedIds = if (poll.verifiedOnly) {
            PeerIdentityTrustDao(db).getUnverifiedKeyChangedPeerIds()
        } else {
            emptySet()
        }
        val acceptedCount = pollDao.getVotesForPoll(poll.pollId).count { vote ->
            val hasPick = vote.selectedOptionIds.any { it in validOptionIds }
            if (!hasPick) return@count false
            val voterKey = vote.voterAccountId.trim().lowercase()
            if (blockedIds.any { it.equals(voterKey, ignoreCase = true) }) return@count false
            if (poll.verifiedOnly && unverifiedIds.any { it.equals(voterKey, ignoreCase = true) }) return@count false
            PollPolicyEngine.checkVoterEligibility(
                poll = poll,
                voterAccountId = vote.voterAccountId,
                members = members,
                isGroup = isGroup,
                isKeyChangedUnverified = false,
                isBlocked = false
            ).canVote
        }
        return if (acceptedCount >= poll.quorumTarget) {
            pollDao.markPollClosed(poll.pollId, poll.creatorAccountId, nowMs)
        } else {
            false
        }
    }
}
