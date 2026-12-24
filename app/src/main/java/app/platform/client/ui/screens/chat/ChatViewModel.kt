package app.platform.client.ui.screens.chat

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.audio.ConversationSoundEngine
import app.platform.client.core.audio.CrystalDropTone
import app.platform.client.core.audio.InAppSecureAudioPlayer
import app.platform.client.core.audio.InMemoryVoiceRecorder
import app.platform.client.core.crypto.AvatarSyncManager
import app.platform.client.core.crypto.SovereignAvatarCrypto
import app.platform.client.core.database.dao.ConversationDao
import app.platform.client.core.database.dao.GroupDao
import app.platform.client.core.database.dao.GroupMemberDao
import app.platform.client.core.database.dao.GroupPolicyRecord
import app.platform.client.core.database.dao.MessageReminderRecord
import app.platform.client.core.database.dao.ScheduledMessageRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.polls.CreatePollDraft
import app.platform.client.core.database.polls.PollCloseRule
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
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.database.polls.PollWirePayload
import app.platform.client.core.database.remainders.ReminderRepeatType
import app.platform.client.core.database.remainders.ReminderRuleCalculator
import app.platform.client.core.database.remainders.ReminderScheduleSpec
import app.platform.client.core.database.remainders.ReminderSuggestion
import app.platform.client.core.database.remainders.ReminderValidationResult
import app.platform.client.core.database.scheduled.ScheduledEndRule
import app.platform.client.core.database.scheduled.ScheduledRepeatType
import app.platform.client.core.database.scheduled.ScheduledRuleCalculator
import app.platform.client.core.database.scheduled.ScheduledRuleSpec
import app.platform.client.core.database.scheduled.ScheduledValidationResult
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.FileTransferException
import app.platform.client.core.network.api.FileTransferFailureReason
import app.platform.client.core.network.api.FileTransferRateLimiter
import app.platform.client.core.network.api.MediaTransferProgress
import app.platform.client.core.network.api.SovereignChunkCrypto
import app.platform.client.core.network.api.TransferDirection
import app.platform.client.core.network.api.TransferStatus
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.notifications.BlockedGroupMessageMode
import app.platform.client.core.notifications.BlockedGroupPolicyManager
import app.platform.client.core.notifications.ChatNotificationSettingsManager
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.privacy.ConfidentialChatPolicy
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import app.platform.client.core.security.privacy.SenderFileAliasStore
import app.platform.client.core.security.privacy.SovereignFileSanitizer
import app.platform.client.core.security.storage.SovereignMediaCache
import app.platform.client.core.session.SessionManager
import app.platform.client.core.text.LithoqMentionMatcher
import app.platform.client.core.text.LithoqMentionSpan
import app.platform.client.core.text.LithoqRichTextCodec
import app.platform.client.core.text.LithoqTextSpan
import app.platform.client.core.text.MentionQueryMatch
import app.platform.client.core.text.MentionSuggestion
import app.platform.client.core.text.MentionTargetType
import app.platform.client.repository.ContactRepository
import app.platform.client.repository.MessageRepository
import app.platform.client.repository.PollActionOutcome
import app.platform.client.repository.PollRepository
import app.platform.client.repository.ReminderRepository
import app.platform.client.repository.SaveReminderOutcome
import app.platform.client.repository.SaveScheduledOutcome
import app.platform.client.repository.SavedReminderUiItem
import app.platform.client.repository.SavedScheduledUiItem
import app.platform.client.repository.ScheduledMessageRepository
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import app.platform.client.ui.screens.chat.components.FileTransferErrorMapper
import app.platform.client.ui.screens.chat.components.FileTransferUiError
import app.platform.client.ui.screens.chat.components.group.GroupMemberItem
import app.platform.client.ui.screens.chat.components.group.GroupRole
import app.platform.client.ui.screens.chat.remainders.SetReminderSheetTarget
import app.platform.client.ui.screens.chat.scheduled.ScheduleMessageSheetTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class ChatViewModel(
    private val messageRepository: MessageRepository = MessageRepository()
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var currentChat: ChatItem? = null
    private val voiceRecorder = InMemoryVoiceRecorder(viewModelScope)
    private val secureAudioPlayer = InAppSecureAudioPlayer(viewModelScope)
    private val demoThreads = mutableMapOf<String, List<ChatMessage>>()
    private val demoBlockedPeers = mutableSetOf<String>()
    private val demoDisappearingTimers = mutableMapOf<String, Long>()
    private val demoConfidentialChats = mutableMapOf<String, Boolean>()
    private val demoGroupPolicies = mutableMapOf<String, GroupPolicyRecord>()
    private var demoAudioJob: Job? = null
    private var policyObserverJob: Job? = null
    private var conversationLoadJob: Job? = null
    private var realtimeObserverJob: Job? = null
    private val reminderRepository = ReminderRepository.getInstance()
    private val demoReminders = mutableMapOf<String, MessageReminderRecord>()
    private val scheduledRepository = ScheduledMessageRepository.getInstance()
    private val demoScheduledRecords = LinkedHashMap<String, ScheduledMessageRecord>()
    private val pollRepository = PollRepository.getInstance()
    private val demoPollsById = LinkedHashMap<String, PollRecord>()
    private val demoPollOptionsById = LinkedHashMap<String, MutableList<PollOptionRecord>>()
    private val demoPollVotesById = LinkedHashMap<String, MutableMap<String, PollVoteRecord>>()
    private var pollExpiryTimerJob: Job? = null
    private var createPollStageJob: Job? = null
    private var mentionFocusClearJob: Job? = null
    private var currentInputCursorIndex: Int = 0

    @Volatile
    private var boundAppContext: Context? = null

    private fun normalizedDemoBlockedSet(): Set<String> {
        val out = HashSet<String>()
        demoBlockedPeers.forEach { raw ->
            val cleaned = raw.trim().removePrefix("@").lowercase()
            if (cleaned.isNotBlank()) out.add(cleaned)
        }
        return out
    }

    private fun isMessageFromBlockedSender(blockedIds: Set<String>, msg: ChatMessage): Boolean {
        if (msg.isFromMe || blockedIds.isEmpty()) return false
        val idNorm = msg.senderAccountId.trim().lowercase()
        val handleNorm = msg.senderUsername.trim().removePrefix("@").lowercase()
        val nameHandleNorm = msg.senderName.trim().removePrefix("@").lowercase()
        return (idNorm.isNotBlank() && blockedIds.contains(idNorm)) ||
            (handleNorm.isNotBlank() && blockedIds.contains(handleNorm)) ||
            (nameHandleNorm.isNotBlank() && msg.senderName.trim().startsWith("@") && blockedIds.contains(nameHandleNorm))
    }

    private data class StagedUploadSession(
        val tempId: String,
        val peerId: String,
        val stagedFile: File,
        val totalPlainBytes: Long,
        val mimeType: String,
        val fileName: String,
        val blurredThumbB64Url: String = "",
        val durationMs: Long = 0L,
        val waveformB64Url: String = "",
        val viewOnce: Boolean = false,
        val strictFlattenPdf: Boolean = false,
        val isConfidential: Boolean = false,
        val checkpoint: MessageRepository.UploadResumeCheckpoint = MessageRepository.UploadResumeCheckpoint()
    )

    private val activeTransferJobs = ConcurrentHashMap<String, Job>()
    private val resumableUploads = ConcurrentHashMap<String, StagedUploadSession>()
    private val lastTransferErrors = ConcurrentHashMap<String, FileTransferUiError>()

    private fun isUiTestMode(context: Context?): Boolean {
        val chatId = currentChat?.id ?: _uiState.value.peerId
        if (chatId.startsWith("demo_")) return true
        if (context == null) return false
        val sm = SessionManager.getInstance(context)
        val accountId = sm.getAccountId()
        val token = sm.getAccessToken()
        return accountId == "TEST-8842-DEM9" || (token != null && token.startsWith("test_"))
    }

    init {
        viewModelScope.launch {
            voiceRecorder.durationMs.collect { dur ->
                if (_uiState.value.isRecordingVoice) {
                    _uiState.update { it.copy(recordingDurationMs = dur) }
                }
            }
        }
        viewModelScope.launch {
            voiceRecorder.amplitude.collect { amp ->
                if (_uiState.value.isRecordingVoice) {
                    _uiState.update { it.copy(recordingAmplitude = amp) }
                }
            }
        }
        viewModelScope.launch {
            secureAudioPlayer.state.collect { ps ->
                _uiState.update {
                    it.copy(
                        playingMessageId = ps.activeMessageId,
                        isAudioPlaying = ps.isPlaying,
                        audioPositionMs = ps.positionMs,
                        audioDurationMs = ps.durationMs,
                        audioPlaybackSpeed = ps.speed
                    )
                }
            }
        }
        viewModelScope.launch {
            PushNotificationCoordinator.conversationMuteChangedEvents.collect { (convId, muted) ->
                if (convId == _uiState.value.peerId) {
                    _uiState.update { it.copy(isMuted = muted) }
                }
            }
        }
        viewModelScope.launch {
            ReminderRepository.reminderUpdates.collect {
                val ctx = boundAppContext ?: return@collect
                val convId = currentChat?.id ?: _uiState.value.peerId
                if (convId.isNotBlank() && !isUiTestMode(ctx)) {
                    val activeIds = reminderRepository.getActiveReminderMessageIds(ctx, convId)
                    _uiState.update { it.copy(activeReminderMessageIds = activeIds) }
                }
            }
        }
        viewModelScope.launch {
            ScheduledMessageRepository.scheduledUpdates.collect {
                val ctx = boundAppContext ?: return@collect
                refreshActiveScheduledSummary(ctx)
            }
        }
        viewModelScope.launch {
            PollRepository.pollUpdates.collect { updatedConvId ->
                val ctx = boundAppContext ?: return@collect
                val convId = currentChat?.id ?: _uiState.value.peerId
                if (convId.isNotBlank() && !isUiTestMode(ctx) &&
                    (updatedConvId == "*" || updatedConvId.equals(convId, ignoreCase = true))
                ) {
                    refreshPollsForConversation(ctx, convId, _uiState.value.peerName)
                }
            }
        }
    }

    fun updateChatMuteState(isMuted: Boolean) {
        _uiState.update { it.copy(isMuted = isMuted) }
    }

    fun initConversation(
        chat: ChatItem,
        context: Context? = null,
        initialFocusedMessageId: String? = null
    ) {
        if (context != null) {
            boundAppContext = context.applicationContext
            ChatFileHelper.purgeAllViewOnceEphemeral(context)
        }
        if (currentChat?.id != null && currentChat?.id != chat.id) {
            clearConversationTransfers()
        }
        currentChat = chat

        val dynamicSafetyNumber = if (chat.safetyNumber.isNotBlank() && !chat.safetyNumber.startsWith("38491")) {
            chat.safetyNumber
        } else if (context != null) {
            messageRepository.calculateSafetyNumber(context, chat.id)
        } else {
            generateDynamicSafetyNumber(chat.id)
        }

        val resolvedGroupMembers = if (chat.groupMembers.isNotEmpty()) {
            chat.groupMembers
        } else if (chat.isGroup) {
            listOf(
                GroupMemberItem(
                    id = "self",
                    name = "You",
                    username = "@you",
                    role = GroupRole.OWNER,
                    initials = "ME",
                    avatarBg = Color(0xFFEFF7F9),
                    avatarColor = Color(0xFF1E758C)
                )
            )
        } else {
            emptyList()
        }

        val statusSubtitle = if (chat.isGroup) {
            val memberCount = resolvedGroupMembers.size.coerceAtLeast(1)
            "$memberCount member${if (memberCount == 1) "" else "s"}"
        } else {
            "End-to-end encrypted"
        }

        val hideAvatars = context != null && DuressSecurityManager.isDuressModeActive(context)
        _uiState.update {
            it.copy(
                peerId = chat.id,
                peerName = chat.name,
                peerUsername = chat.username.ifBlank { "@${chat.name.lowercase().replace(" ", "")}" },
                peerAvatarUrl = if (chat.isBlocked || hideAvatars) null else chat.avatarUrl,
                peerInitials = chat.initials.ifBlank { chat.name.take(2).uppercase() },
                isGroup = chat.isGroup,
                isOnline = true,
                statusSubtitle = statusSubtitle,
                messages = emptyList(),
                inputText = "",
                inputFormatSpans = emptyList(),
                inputMentions = emptyList(),
                activeMentionQuery = null,
                mentionSuggestions = emptyList(),
                unreadMentionMessageIds = emptyList(),
                tappedMentionMember = null,
                isAttachmentSheetOpen = false,
                isSafetyNumberModalOpen = false,
                safetyNumber = dynamicSafetyNumber,
                isSafetyNumberVerified = chat.isVerified,
                groupMembers = resolvedGroupMembers,
                groupPolicies = demoGroupPolicies[chat.id] ?: GroupPolicyRecord(groupId = chat.id),
                selectedMessageForActions = null,
                isMessageActionsOpen = false,
                replyingToMessage = null,
                pinnedMessage = null,
                infoMessage = null,
                forwardingMessage = null,
                isThreeDotMenuOpen = false,
                isSearchActive = false,
                searchQuery = "",
                searchMatchIndex = 0,
                isStarredMessagesOpen = false,
                focusedMessageId = initialFocusedMessageId?.takeIf { it.isNotBlank() },
                isContactInfoOpen = false,
                isBlocked = demoBlockedPeers.contains(chat.id) || chat.isBlocked,
                disappearingSeconds = demoDisappearingTimers[chat.id] ?: chat.disappearingSeconds,
                isConfidential = demoConfidentialChats[chat.id] ?: chat.isConfidential,
                isConfidentialInfoOpen = false,
                isMuted = if (context != null) ChatNotificationSettingsManager.isChatMutedNow(context, chat.id) || chat.isMuted else chat.isMuted,
                isDisappearingModalOpen = false,
                isMediaLightboxOpen = false,
                downloadingTicketIds = emptySet(),
                mediaTransfers = emptyMap(),
                activeFileError = null,
                keyChangeWarning = null,
                continuityNotice = null,
                ktGossipAlert = null,
                blockedGroupMode = if (context != null) BlockedGroupPolicyManager.getMode(context) else BlockedGroupMessageMode.FOLD_RED,
                blockedGroupIdentifiers = if (isUiTestMode(context)) normalizedDemoBlockedSet() else emptySet(),
                activeReminderMessageIds = emptySet(),
                dismissedReminderSuggestionIds = emptySet(),
                reminderSheetTarget = null,
                isSavedRemindersOpen = false,
                activeScheduledCount = 0,
                nextScheduledSendLabel = null,
                scheduleSheetTarget = null,
                isSavedScheduledOpen = false,
                pollSummariesByMessageId = emptyMap(),
                pinnedPollSummary = null,
                createPollState = CreatePollUiState(),
                activeViewVotesPollId = null,
                activeVoteNotePollId = null,
                activeSuggestOptionPollId = null
            )
        }
        pollExpiryTimerJob?.cancel()
        createPollStageJob?.cancel()
        mentionFocusClearJob?.cancel()
        conversationLoadJob?.cancel()
        realtimeObserverJob?.cancel()
        currentInputCursorIndex = 0

        if (context != null) {
            policyObserverJob?.cancel()
            policyObserverJob = viewModelScope.launch {
                BlockedGroupPolicyManager.observeMode(context).collect { mode ->
                    _uiState.update { it.copy(blockedGroupMode = mode) }
                }
            }
        }

        if (isUiTestMode(context)) {
            val demoMsgs = demoThreads.getOrPut(chat.id) {
                DemoTestChatData.getInitialMessages(chat.id)
            }
            val demoPinned = demoMsgs.firstOrNull { it.isPinned }
            val demoMedia = demoMsgs.filter { it.text.startsWith("[MEDIA:") || it.messageType == "MEDIA" }
            val nowMs = System.currentTimeMillis()
            val activeDemoReminderIds = demoReminders.values
                .filter { it.conversationId == chat.id && it.isEnabled && (it.expiresAtMs <= 0L || it.expiresAtMs > nowMs) }
                .map { it.messageId }
                .toSet()
            val activeDemoScheduled = buildDemoSavedScheduledItems(chat.id, nowMs)
                .filter { it.status == ScheduledMessageRecord.STATUS_ACTIVE }
            val demoBlockedSet = normalizedDemoBlockedSet()
            val demoUnreadMentions = demoMsgs
                .filter { !it.isFromMe && it.mentionsMe && !it.isRead && !isMessageFromBlockedSender(demoBlockedSet, it) }
                .map { it.id }
            _uiState.update {
                it.copy(
                    messages = demoMsgs,
                    pinnedMessage = demoPinned,
                    conversationMediaMessages = demoMedia,
                    activeReminderMessageIds = activeDemoReminderIds,
                    demoSavedReminderItems = buildDemoSavedReminderItems(chat.id, demoMsgs, nowMs),
                    activeScheduledCount = activeDemoScheduled.size,
                    nextScheduledSendLabel = activeDemoScheduled.firstOrNull()?.nextSendLabel,
                    demoSavedScheduledItems = buildDemoSavedScheduledItems(chat.id, nowMs),
                    unreadMentionMessageIds = demoUnreadMentions,
                    qrCodePayload = "lithoq://verify?id=${chat.id}&sn=${dynamicSafetyNumber.replace(" ", "")}"
                )
            }
            refreshDemoPolls(chat.id)
            return
        }

        // If running within active Android application context, query local SQLCipher DB & start real-time socket
        if (context != null) {
            // Start real-time binary WebSocket connection
            messageRepository.startRealtimeSocket(context)

            conversationLoadJob = viewModelScope.launch {
                try {
                    val (resolvedConvId, resolvedPeerId) = if (!chat.isGroup && chat.id.startsWith("peer_", ignoreCase = true)) {
                        val healed = messageRepository.healLegacyPeerConversation(
                            context = context,
                            conversationId = chat.id,
                            peerAccountId = chat.id
                        )
                        if (healed.first != chat.id && healed.first.isNotBlank()) {
                            currentChat = currentChat?.copy(id = healed.first) ?: chat.copy(id = healed.first)
                            _uiState.update { it.copy(peerId = healed.first) }
                        }
                        healed
                    } else {
                        chat.id to chat.id
                    }

                    // Ensure conversation record exists and load real safety number and verification status
                    val conv = messageRepository.getOrCreateConversation(
                        context = context,
                        conversationId = resolvedConvId,
                        peerAccountId = resolvedPeerId,
                        peerUsername = chat.username.ifBlank { "@${chat.name.lowercase().replace(" ", "")}" },
                        peerDisplayName = chat.name
                    )

                    _uiState.update {
                        it.copy(
                            safetyNumber = conv.safetyNumber,
                            isSafetyNumberVerified = conv.isVerified,
                            isMuted = ChatNotificationSettingsManager.isChatMutedNow(context, resolvedConvId) || conv.isMuted
                        )
                    }

                    val isBlocked = messageRepository.isUserBlocked(context, resolvedPeerId)
                    val blockedIdentifiers = messageRepository.getBlockedIdentifiersSet(context)
                    val disappearingTimer = messageRepository.getDisappearingTimer(context, resolvedConvId)
                    val isConfidential = messageRepository.getConfidentialMode(context, resolvedConvId)
                    val persistedMessages = messageRepository.getMessages(context, resolvedConvId)
                    val pinned = messageRepository.getPinnedMessage(context, resolvedConvId)
                    val mediaMessages = messageRepository.getMediaMessages(context, resolvedConvId)
                    val activeReminderIds = reminderRepository.getActiveReminderMessageIds(context, resolvedConvId)
                    val activeScheduled = scheduledRepository.getActiveScheduledForConversation(context, resolvedConvId)
                    val initialUnreadMentionIds = messageRepository.getUnreadMentionMessageIds(context, resolvedConvId)
                    val pollSummaries = pollRepository.loadSummariesForConversation(
                        context = context,
                        conversationId = resolvedConvId,
                        peerDisplayName = chat.name
                    )

                    _uiState.update { 
                        it.copy(
                            messages = persistedMessages, 
                            pinnedMessage = pinned,
                            isBlocked = isBlocked,
                            blockedGroupIdentifiers = blockedIdentifiers,
                            blockedGroupMode = BlockedGroupPolicyManager.getMode(context),
                            disappearingSeconds = disappearingTimer,
                            isConfidential = isConfidential,
                            conversationMediaMessages = mediaMessages,
                            activeReminderMessageIds = activeReminderIds,
                            activeScheduledCount = activeScheduled.size,
                            nextScheduledSendLabel = activeScheduled.firstOrNull()?.nextSendLabel,
                            unreadMentionMessageIds = initialUnreadMentionIds,
                            pollSummariesByMessageId = pollSummaries,
                            pinnedPollSummary = selectPinnedPollSummary(pollSummaries, pinned),
                            focusedMessageId = it.focusedMessageId ?: initialFocusedMessageId?.takeIf { id -> id.isNotBlank() }
                        ) 
                    }
                    scheduleNextPollExpiryTick(context, resolvedConvId, chat.name, pollSummaries.values)

                    // Poll for any in-flight frames in the ephemeral blind dead-drop
                    val inbound = messageRepository.pollInboundMessages(
                        context = context,
                        peerAccountId = resolvedPeerId,
                        conversationId = resolvedConvId
                    )
                    val inboundMentionIds = inbound
                        .filter { !it.isFromMe && it.mentionsMe && it.status != "QUARANTINED" && !isMessageFromBlockedSender(blockedIdentifiers, it) }
                        .map { it.id }
                    val refreshedPollsAfterPoll = pollRepository.loadSummariesForConversation(
                        context = context,
                        conversationId = resolvedConvId,
                        peerDisplayName = chat.name
                    )
                    if (inbound.isNotEmpty() || refreshedPollsAfterPoll != pollSummaries) {
                        val updatedConf = messageRepository.getConfidentialMode(context, resolvedConvId)
                        val updatedGroupPolicies = if (chat.isGroup) {
                            messageRepository.getGroupPolicies(context, resolvedConvId)
                        } else {
                            null
                        }
                        val refreshedPinned = messageRepository.getPinnedMessage(context, resolvedConvId)
                        _uiState.update { state ->
                            state.copy(
                                messages = state.messages + inbound,
                                pinnedMessage = refreshedPinned ?: state.pinnedMessage,
                                isConfidential = updatedConf,
                                groupPolicies = updatedGroupPolicies ?: state.groupPolicies,
                                unreadMentionMessageIds = (state.unreadMentionMessageIds + inboundMentionIds).distinct(),
                                pollSummariesByMessageId = refreshedPollsAfterPoll,
                                pinnedPollSummary = selectPinnedPollSummary(refreshedPollsAfterPoll, refreshedPinned ?: state.pinnedMessage)
                            )
                        }
                        scheduleNextPollExpiryTick(context, resolvedConvId, chat.name, refreshedPollsAfterPoll.values)
                    }
                    viewModelScope.launch {
                        runCatching { pollRepository.flushPendingVotes(context) }
                    }

                    // Surface persisted key-change warnings, ML-DSA-44 continuity notices, and KT gossip alerts
                    refreshTrustAndGossipStatus(context, resolvedPeerId)

                    // Mark conversation as read in SQLCipher and dispatch READ receipt over HTTP
                    messageRepository.markConversationAsRead(context, resolvedConvId, resolvedPeerId)

                    // Audit OTR Plausible Deniability MAC keys
                    try {
                        val epochHour = app.platform.client.core.crypto.ratchet.BlindMailboxManager.currentEpochHour()
                        val mailboxBytes = app.platform.client.core.crypto.ratchet.BlindMailboxManager.computeMailboxId(
                            resolvedPeerId.toByteArray(Charsets.UTF_8),
                            epochHour
                        )
                        val mailboxHex = app.platform.client.core.crypto.ratchet.BlindMailboxManager.toHex(mailboxBytes)
                        val disclosedKeys = messageRepository.getDisclosedMacKeysForAudit(context, mailboxHex)
                        _uiState.update { it.copy(disclosedMacKeysCount = disclosedKeys.size) }
                    } catch (_: Exception) {}
                } catch (_: Exception) {
                    // Silently fall back to cached / preview messages
                }
            }

            // If group, load real persisted members, policies, and verified circular icon from SQLCipher
            if (chat.isGroup) {
                viewModelScope.launch {
                    try {
                        val persistedMembers = messageRepository.getGroupMembers(context, chat.id)
                        val persistedPolicies = messageRepository.getGroupPolicies(context, chat.id)
                        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                        val persistedGroup = GroupDao(db).getGroup(chat.id)
                        val hideNow = DuressSecurityManager.isDuressModeActive(context)
                        _uiState.update { state ->
                            val effectiveConf = persistedPolicies.isConfidential || state.isConfidential
                            val updatedMembers = if (persistedMembers.isNotEmpty()) persistedMembers else state.groupMembers
                            val tempState = state.copy(groupMembers = updatedMembers)
                            val refreshedCreatorRole = resolveLocalViewerRole(context, tempState)
                            val refreshedSuggestions = state.activeMentionQuery?.let { match ->
                                buildMentionSuggestions(updatedMembers, match.query)
                            } ?: state.mentionSuggestions
                            state.copy(
                                groupMembers = updatedMembers,
                                groupPolicies = persistedPolicies.copy(isConfidential = effectiveConf),
                                isConfidential = effectiveConf,
                                peerAvatarUrl = if (hideNow) null else persistedGroup?.groupAvatarUri ?: state.peerAvatarUrl,
                                mentionSuggestions = refreshedSuggestions,
                                createPollState = if (state.createPollState.isOpen) {
                                    state.createPollState.copy(creatorRole = refreshedCreatorRole)
                                } else {
                                    state.createPollState
                                }
                            )
                        }
                        if (!hideNow && !isUiTestMode(context)) {
                            val freshFile = AvatarSyncManager.ensureCachedAvatarFresh(
                                context = context,
                                scope = SovereignAvatarCrypto.AvatarScope.GROUP,
                                targetId = chat.id
                            )
                            if (freshFile != null) {
                                _uiState.update { state -> state.copy(peerAvatarUrl = freshFile.absolutePath) }
                            }
                        }
                    } catch (_: Exception) {}
                }
            } else {
                fetchSafetyNumberFromServer(context, chat.id)
                if (!chat.isBlocked && !isUiTestMode(context)) {
                    viewModelScope.launch {
                        try {
                            AvatarSyncManager.refreshPeerAvatarPointerIfPermitted(context, chat.id)
                            val hideNow = DuressSecurityManager.isDuressModeActive(context)
                            val freshFile = if (!hideNow) {
                                AvatarSyncManager.ensureCachedAvatarFresh(
                                    context = context,
                                    scope = SovereignAvatarCrypto.AvatarScope.USER,
                                    targetId = chat.id
                                )
                            } else null
                            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                            val refreshedConv = ConversationDao(db).getConversation(chat.id)
                            _uiState.update { state ->
                                state.copy(
                                    peerAvatarUrl = if (hideNow || state.isBlocked) {
                                        null
                                    } else {
                                        freshFile?.absolutePath ?: refreshedConv?.peerAvatarLocalPath
                                    }
                                )
                            }
                        } catch (_: Exception) {}
                    }
                }
            }

            // Real-time WebSocket listener for instant push delivery (<2ms)
            realtimeObserverJob = viewModelScope.launch {
                try {
                    messageRepository.observeRealtimeMessages(context).collect { incomingMsg ->
                        var appendedNewMessage = false
                        var soundMentionsViewer = false
                        var soundIsBlocked = false
                        _uiState.update { state ->
                            appendedNewMessage = false
                            val existing = state.messages.find { it.id == incomingMsg.id }
                            if (existing != null && existing.isFromMe) {
                                // Update delivery / read ticks!
                                val updated = state.messages.map { msg ->
                                    if (msg.id == incomingMsg.id) {
                                        msg.copy(
                                            isDelivered = incomingMsg.isDelivered,
                                            isRead = incomingMsg.isRead
                                        )
                                    } else {
                                        msg
                                    }
                                }
                                state.copy(messages = updated)
                            } else if (state.messages.none { it.id == incomingMsg.id } && incomingMsg.text.isNotBlank()) {
                                val isQuarantined = incomingMsg.status == "QUARANTINED" ||
                                    isMessageFromBlockedSender(state.blockedGroupIdentifiers, incomingMsg)
                                appendedNewMessage = !incomingMsg.isFromMe
                                soundMentionsViewer = incomingMsg.mentionsMe
                                soundIsBlocked = isQuarantined
                                viewModelScope.launch {
                                    if (!isQuarantined) {
                                        messageRepository.markConversationAsRead(context, chat.id, chat.id)
                                    }
                                    if (
                                        chat.isGroup &&
                                        incomingMsg.senderAccountId.isNotBlank() &&
                                        !incomingMsg.senderAccountId.startsWith("group_") &&
                                        _uiState.value.groupMembers.none {
                                            it.id.equals(incomingMsg.senderAccountId, ignoreCase = true)
                                        }
                                    ) {
                                        val refreshedMembers = messageRepository.getGroupMembers(context, chat.id)
                                        if (refreshedMembers.isNotEmpty()) {
                                            _uiState.update { cur ->
                                                cur.copy(
                                                    groupMembers = refreshedMembers,
                                                    statusSubtitle = "${refreshedMembers.size} member${if (refreshedMembers.size == 1) "" else "s"}"
                                                )
                                            }
                                        }
                                    }
                                    if (
                                        (incomingMsg.messageType == "SYSTEM" &&
                                            incomingMsg.text.contains("Confidential chat", ignoreCase = true)) ||
                                        (incomingMsg.isConfidential && !_uiState.value.isConfidential)
                                    ) {
                                        val syncedConf = messageRepository.getConfidentialMode(context, chat.id)
                                        val syncedPolicies = if (chat.isGroup) {
                                            messageRepository.getGroupPolicies(context, chat.id)
                                        } else {
                                            null
                                        }
                                        _uiState.update { cur ->
                                            cur.copy(
                                                isConfidential = syncedConf,
                                                groupPolicies = syncedPolicies?.copy(isConfidential = syncedConf)
                                                    ?: cur.groupPolicies
                                            )
                                        }
                                    }
                                }
                                val shouldPin = incomingMsg.isPinned && !isQuarantined
                                val baseMessages = if (shouldPin) {
                                    state.messages.map { it.copy(isPinned = false) }
                                } else {
                                    state.messages
                                }
                                val nextPinned = if (shouldPin) incomingMsg else state.pinnedMessage
                                val nextUnreadMentions = if (!isQuarantined && !incomingMsg.isFromMe && incomingMsg.mentionsMe) {
                                    (state.unreadMentionMessageIds + incomingMsg.id).distinct()
                                } else {
                                    state.unreadMentionMessageIds
                                }
                                state.copy(
                                    messages = baseMessages + incomingMsg,
                                    pinnedMessage = nextPinned,
                                    unreadMentionMessageIds = nextUnreadMentions,
                                    pinnedPollSummary = selectPinnedPollSummary(state.pollSummariesByMessageId, nextPinned)
                                )
                            } else {
                                state
                            }
                        }
                        val activeConvId = (currentChat?.id ?: _uiState.value.peerId).ifBlank { chat.id }
                        if (appendedNewMessage &&
                            activeConvId.isNotBlank() &&
                            PushNotificationCoordinator.isConversationVisible(activeConvId)
                        ) {
                            ConversationSoundEngine.playIncomingFeedback(
                                context = context,
                                conversationId = activeConvId,
                                isGroup = chat.isGroup,
                                mentionsViewer = soundMentionsViewer,
                                isBlockedSender = soundIsBlocked
                            )
                        }
                        refreshTrustAndGossipStatus(context, chat.id)
                    }
                } catch (_: Exception) {}
            }
        }
    }

    fun onInputTextChanged(text: String, cursorIndex: Int = text.length) {
        currentInputCursorIndex = cursorIndex.coerceIn(0, text.length)
        _uiState.update { state ->
            val remappedSpans = LithoqRichTextCodec.remapSpansForTextEdit(
                oldText = state.inputText,
                newText = text,
                oldSpans = state.inputFormatSpans
            )
            val remappedMentions = LithoqRichTextCodec.remapMentionsForTextEdit(
                oldText = state.inputText,
                newText = text,
                oldMentions = state.inputMentions
            )
            refreshMentionQueryState(
                state = state.copy(
                    inputText = text,
                    inputFormatSpans = remappedSpans,
                    inputMentions = remappedMentions
                ),
                cursorIndex = currentInputCursorIndex
            )
        }
    }

    fun onComposerSelectionChanged(selectionStart: Int, selectionEnd: Int) {
        if (selectionStart != selectionEnd) {
            currentInputCursorIndex = -1
            if (_uiState.value.activeMentionQuery != null || _uiState.value.mentionSuggestions.isNotEmpty()) {
                _uiState.update { it.copy(activeMentionQuery = null, mentionSuggestions = emptyList()) }
            }
            return
        }
        val state = _uiState.value
        val safeCursor = selectionStart.coerceIn(0, state.inputText.length)
        if (currentInputCursorIndex == safeCursor && state.activeMentionQuery != null) return
        currentInputCursorIndex = safeCursor
        _uiState.update { cur -> refreshMentionQueryState(cur, safeCursor) }
    }

    fun insertMentionSuggestion(suggestion: MentionSuggestion): Pair<String, Int>? {
        val state = _uiState.value
        if (!state.isGroup) return null
        val oldText = state.inputText
        val fallbackCursor = if (currentInputCursorIndex in 0..oldText.length) currentInputCursorIndex else oldText.length
        val match = state.activeMentionQuery
            ?: LithoqMentionMatcher.detectActiveMentionQuery(oldText, fallbackCursor)
            ?: return null

        val prefix = oldText.substring(0, match.atIndex)
        val suffix = oldText.substring(match.replaceEnd)
        val hasTrailingWhitespace = suffix.firstOrNull()?.isWhitespace() == true
        val insertedText = if (hasTrailingWhitespace) suggestion.insertToken else "${suggestion.insertToken} "
        val newText = prefix + insertedText + suffix

        val shiftedSpans = LithoqRichTextCodec.remapSpansForTextEdit(oldText, newText, state.inputFormatSpans)
        val shiftedMentions = LithoqRichTextCodec.remapMentionsForTextEdit(oldText, newText, state.inputMentions)
        val addedMention = LithoqMentionSpan(
            start = match.atIndex,
            end = match.atIndex + suggestion.insertToken.length,
            targetType = suggestion.targetType,
            targetAccountId = suggestion.targetAccountId,
            targetUsername = suggestion.targetUsername
        )
        val nextMentions = LithoqRichTextCodec.normalizeMentions(shiftedMentions + addedMention, newText)
        val cursorOffsetAfterToken = when {
            !hasTrailingWhitespace -> suggestion.insertToken.length + 1
            suffix.startsWith(" ") || suffix.startsWith("\t") -> suggestion.insertToken.length + 1
            else -> suggestion.insertToken.length
        }
        val nextCursor = (match.atIndex + cursorOffsetAfterToken).coerceIn(0, newText.length)
        currentInputCursorIndex = nextCursor

        _uiState.update { cur ->
            cur.copy(
                inputText = newText,
                inputFormatSpans = shiftedSpans,
                inputMentions = nextMentions,
                activeMentionQuery = null,
                mentionSuggestions = emptyList()
            )
        }
        return newText to nextCursor
    }

    fun dismissMentionSuggestions() {
        _uiState.update { it.copy(activeMentionQuery = null, mentionSuggestions = emptyList()) }
    }

    fun consumeNextUnreadMention(): String? {
        val currentIds = _uiState.value.unreadMentionMessageIds
        val nextId = currentIds.firstOrNull() ?: return null
        _uiState.update { state ->
            state.copy(
                unreadMentionMessageIds = state.unreadMentionMessageIds.drop(1),
                focusedMessageId = nextId
            )
        }
        mentionFocusClearJob?.cancel()
        mentionFocusClearJob = viewModelScope.launch {
            delay(1_800L)
            _uiState.update { cur ->
                if (cur.focusedMessageId == nextId) cur.copy(focusedMessageId = null) else cur
            }
        }
        return nextId
    }

    fun onMentionClickedInBubble(targetAccountId: String, targetUsername: String) {
        val state = _uiState.value
        val cleanId = targetAccountId.trim()
        val cleanUser = targetUsername.trim().removePrefix("@").lowercase()
        val matchedById = if (cleanId.isNotBlank()) {
            state.groupMembers.firstOrNull { it.id.equals(cleanId, ignoreCase = true) }
        } else {
            null
        }
        val matched = matchedById
            ?: if (cleanUser == "owner") {
                state.groupMembers.firstOrNull { it.role == GroupRole.OWNER }
            } else {
                null
            }
            ?: if (cleanUser.isNotBlank() && cleanUser != "everyone" && cleanUser != "admins") {
                state.groupMembers.firstOrNull {
                    it.username.trim().removePrefix("@").lowercase() == cleanUser
                }
            } else {
                null
            }
            ?: return
        _uiState.update { it.copy(tappedMentionMember = matched) }
    }

    fun dismissTappedMentionMember() {
        _uiState.update { it.copy(tappedMentionMember = null) }
    }

    private fun refreshMentionQueryState(state: ChatUiState, cursorIndex: Int): ChatUiState {
        if (!state.isGroup || cursorIndex < 0) {
            return state.copy(activeMentionQuery = null, mentionSuggestions = emptyList())
        }
        val match = LithoqMentionMatcher.detectActiveMentionQuery(state.inputText, cursorIndex)
        if (match == null) {
            return state.copy(activeMentionQuery = null, mentionSuggestions = emptyList())
        }
        return state.copy(
            activeMentionQuery = match,
            mentionSuggestions = buildMentionSuggestions(state.groupMembers, match.query)
        )
    }

    private fun buildMentionSuggestions(
        members: List<GroupMemberItem>,
        query: String
    ): List<MentionSuggestion> {
        val q = query.trim().removePrefix("@").lowercase(Locale.ROOT)
        val result = mutableListOf<MentionSuggestion>()
        val memberCount = members.size.coerceAtLeast(1)
        val ownerMember = members.firstOrNull { it.role == GroupRole.OWNER }
        val adminCount = members.count { it.role == GroupRole.OWNER || it.role == GroupRole.ADMIN }
            .coerceAtLeast(1)

        if (q.isEmpty() || "everyone".contains(q) || "all".contains(q)) {
            result.add(
                MentionSuggestion(
                    id = "mention_everyone",
                    insertToken = "@everyone",
                    displayTitle = "@everyone",
                    subtitle = "Notify all $memberCount member${if (memberCount == 1) "" else "s"}",
                    targetType = MentionTargetType.EVERYONE,
                    targetUsername = "everyone",
                    roleLabel = "ALL",
                    initials = "@",
                    avatarBgColor = 0xFFFEF3C7,
                    avatarTextColor = 0xFFB45309
                )
            )
        }
        if (q.isEmpty() || "owner".contains(q)) {
            result.add(
                MentionSuggestion(
                    id = "mention_owner",
                    insertToken = "@owner",
                    displayTitle = "@owner",
                    subtitle = ownerMember?.let { "Notify ${it.name}" } ?: "Notify group owner",
                    targetType = MentionTargetType.OWNER,
                    targetAccountId = ownerMember?.id.orEmpty(),
                    targetUsername = "owner",
                    roleLabel = "OWNER",
                    initials = "OW",
                    avatarBgColor = 0xFFCCFBF1,
                    avatarTextColor = 0xFF0F766E
                )
            )
        }
        if (q.isEmpty() || "admins".contains(q) || "admin".contains(q)) {
            result.add(
                MentionSuggestion(
                    id = "mention_admins",
                    insertToken = "@admins",
                    displayTitle = "@admins",
                    subtitle = "Notify $adminCount owner & admin${if (adminCount == 1) "" else "s"}",
                    targetType = MentionTargetType.ADMINS,
                    targetUsername = "admins",
                    roleLabel = "ADMINS",
                    initials = "AD",
                    avatarBgColor = 0xFFE0F2FE,
                    avatarTextColor = 0xFF0369A1
                )
            )
        }

        val sortedMembers = members.sortedWith(
            compareBy<GroupMemberItem>(
                {
                    when (it.role) {
                        GroupRole.OWNER -> 0
                        GroupRole.ADMIN -> 1
                        GroupRole.MEMBER -> 2
                    }
                },
                { it.name.lowercase(Locale.ROOT) }
            )
        )
        for (m in sortedMembers) {
            val cleanHandle = m.username.trim().removePrefix("@")
            if (cleanHandle.isBlank()) continue
            val matches = q.isEmpty() ||
                cleanHandle.lowercase(Locale.ROOT).contains(q) ||
                m.name.lowercase(Locale.ROOT).contains(q)
            if (matches) {
                val roleBg = when (m.role) {
                    GroupRole.OWNER -> 0xFFCCFBF1L
                    GroupRole.ADMIN -> 0xFFE0F2FEL
                    GroupRole.MEMBER -> 0xFFF1F5F9L
                }
                val roleFg = when (m.role) {
                    GroupRole.OWNER -> 0xFF0F766EL
                    GroupRole.ADMIN -> 0xFF0369A1L
                    GroupRole.MEMBER -> 0xFF475569L
                }
                result.add(
                    MentionSuggestion(
                        id = "member_${m.id}",
                        insertToken = "@$cleanHandle",
                        displayTitle = "@$cleanHandle",
                        subtitle = m.name,
                        targetType = MentionTargetType.USER,
                        targetAccountId = m.id,
                        targetUsername = cleanHandle,
                        roleLabel = m.role.name,
                        initials = m.initials.ifBlank { m.name.take(2).uppercase() },
                        avatarBgColor = roleBg,
                        avatarTextColor = roleFg
                    )
                )
            }
        }
        return result
    }

    fun toggleInputFormatStyle(selectionStart: Int, selectionEnd: Int, styleFlag: Int) {
        _uiState.update { state ->
            val updated = LithoqRichTextCodec.toggleStyle(
                spans = state.inputFormatSpans,
                start = selectionStart,
                end = selectionEnd,
                styleFlag = styleFlag,
                maxLen = state.inputText.length
            )
            state.copy(inputFormatSpans = updated)
        }
    }

    fun sendMessage(context: Context? = null) {
        val stateBeforeSend = _uiState.value
        val text = LithoqRichTextCodec.trimAndEncode(
            body = stateBeforeSend.inputText,
            spans = stateBeforeSend.inputFormatSpans,
            mentions = stateBeforeSend.inputMentions
        )
        if (text.isBlank() || stateBeforeSend.isBlocked) return

        val now = System.currentTimeMillis()
        val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
        val currentTime = timeFormat.format(Date(now))
        val tempId = "temp_${UUID.randomUUID()}"

        val replyTo = _uiState.value.replyingToMessage
        val disappearingSec = _uiState.value.disappearingSeconds
        val expiresAt = if (disappearingSec > 0L) now + disappearingSec * 1000L else 0L

        val optimisticMessage = ChatMessage(
            id = tempId,
            text = text,
            senderName = "Me",
            isFromMe = true,
            timestamp = currentTime,
            timestampMillis = now,
            status = "SENDING",
            isDelivered = false,
            isRead = false,
            isEncrypted = true,
            replyToId = replyTo?.id,
            replyToText = replyTo?.text,
            replyToSender = replyTo?.senderName,
            expiresAt = expiresAt,
            isConfidential = _uiState.value.isConfidential
        )

        // Instantly update UI for zero latency feeling and clear reply bar
        currentInputCursorIndex = 0
        _uiState.update {
            it.copy(
                messages = it.messages + optimisticMessage,
                inputText = "",
                inputFormatSpans = emptyList(),
                inputMentions = emptyList(),
                activeMentionQuery = null,
                mentionSuggestions = emptyList(),
                replyingToMessage = null
            )
        }
        ConversationSoundEngine.playOutgoingFeedback(context)

        val peerId = currentChat?.id ?: _uiState.value.peerId

        if (isUiTestMode(context)) {
            val currentList = _uiState.value.messages
            if (peerId.isNotBlank()) {
                demoThreads[peerId] = currentList
            }
            viewModelScope.launch {
                delay(280)
                _uiState.update { state ->
                    val delivered = state.messages.map { msg ->
                        if (msg.id == tempId) msg.copy(isDelivered = true, status = "DELIVERED") else msg
                    }
                    if (peerId.isNotBlank()) demoThreads[peerId] = delivered
                    state.copy(messages = delivered)
                }
                delay(350)
                _uiState.update { state ->
                    val read = state.messages.map { msg ->
                        if (msg.id == tempId) msg.copy(isDelivered = true, isRead = true, status = "READ") else msg
                    }
                    if (peerId.isNotBlank()) demoThreads[peerId] = read
                    state.copy(messages = read)
                }
            }
            return
        }

        if (context != null && peerId.isNotBlank()) {
            viewModelScope.launch {
                var effectivePeerId = peerId
                if (!_uiState.value.isGroup && effectivePeerId.startsWith("peer_", ignoreCase = true)) {
                    val healed = messageRepository.healLegacyPeerConversation(context, effectivePeerId, effectivePeerId)
                    if (healed.second != effectivePeerId && healed.second.isNotBlank()) {
                        effectivePeerId = healed.second
                        currentChat = currentChat?.copy(id = effectivePeerId)
                        _uiState.update { it.copy(peerId = effectivePeerId) }
                    }
                }
                val result = messageRepository.sendMessage(
                    context = context,
                    conversationId = effectivePeerId,
                    peerAccountId = effectivePeerId,
                    text = text,
                    replyToId = replyTo?.id
                )

                result.onSuccess { deliveredMsg ->
                    _uiState.update { state ->
                        val updated = state.messages.map { msg ->
                            if (msg.id == tempId) deliveredMsg else msg
                        }
                        state.copy(messages = updated)
                    }
                }.onFailure {
                    // Mark as sent locally even if remote push buffer is offline
                    _uiState.update { state ->
                        val updated = state.messages.map { msg ->
                            if (msg.id == tempId) msg.copy(isDelivered = true, status = "SENT") else msg
                        }
                        state.copy(messages = updated)
                    }
                }
            }
        } else {
            // Local fallback simulation (e.g., in Compose Previews)
            _uiState.update { state ->
                val updated = state.messages.map { msg ->
                    if (msg.id == tempId) msg.copy(isDelivered = true, status = "SENT") else msg
                }
                state.copy(messages = updated)
            }
        }
    }

    fun openMessageActions(message: ChatMessage) {
        _uiState.update {
            it.copy(
                selectedMessageForActions = message,
                isMessageActionsOpen = true
            )
        }
    }

    fun closeMessageActions() {
        _uiState.update {
            it.copy(
                selectedMessageForActions = null,
                isMessageActionsOpen = false
            )
        }
    }

    fun startReply(message: ChatMessage) {
        _uiState.update {
            it.copy(
                replyingToMessage = message,
                isMessageActionsOpen = false,
                selectedMessageForActions = null
            )
        }
    }

    fun cancelReply() {
        _uiState.update { it.copy(replyingToMessage = null) }
    }

    fun startForward(message: ChatMessage, context: Context? = null) {
        if (SovereignChunkCrypto.isViewOnceDescriptor(message.text) ||
            ConfidentialChatPolicy.isProtected(_uiState.value.isConfidential, message.isConfidential)
        ) {
            closeMessageActions()
            if (context != null &&
                ConfidentialChatPolicy.isProtected(_uiState.value.isConfidential, message.isConfidential)
            ) {
                Toast.makeText(
                    context,
                    "Confidential chat: forwarding is off.",
                    Toast.LENGTH_SHORT
                ).show()
            }
            return
        }
        _uiState.update {
            it.copy(
                forwardingMessage = message,
                isMessageActionsOpen = false,
                selectedMessageForActions = null
            )
        }
        if (isUiTestMode(context)) {
            val activePeerId = currentChat?.id ?: _uiState.value.peerId
            _uiState.update {
                it.copy(availableChatsForForward = DemoTestChatData.demoChats.filter { c -> c.id != activePeerId })
            }
            return
        }
        if (context != null) {
            viewModelScope.launch {
                try {
                    val chats = messageRepository.getConversations(context)
                    _uiState.update { it.copy(availableChatsForForward = chats) }
                } catch (_: Exception) {}
            }
        }
    }

    fun cancelForward() {
        _uiState.update { it.copy(forwardingMessage = null) }
    }

    fun forwardMessageToChats(context: Context, targetChatIds: List<String>, message: ChatMessage) {
        cancelForward()
        if (SovereignChunkCrypto.isViewOnceDescriptor(message.text) ||
            ConfidentialChatPolicy.isProtected(_uiState.value.isConfidential, message.isConfidential)
        ) {
            return
        }
        val baseForwardedContent = if (PollWireCodec.isPollMessage(message.text)) {
            PollWireCodec.copyableText(message.text)
        } else {
            LithoqRichTextCodec.stripMentionsForForward(
                SovereignChunkCrypto.anonymizeMediaDescriptor(message.text)
            )
        }
        if (isUiTestMode(context)) {
            val now = System.currentTimeMillis()
            val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(now))
            for (targetId in targetChatIds) {
                val existing = demoThreads.getOrPut(targetId) { DemoTestChatData.getInitialMessages(targetId, now) }
                val fwdMsg = ChatMessage(
                    id = "demo_fwd_${UUID.randomUUID().toString().take(8)}",
                    text = baseForwardedContent,
                    senderName = "Me",
                    isFromMe = true,
                    timestamp = timeStr,
                    timestampMillis = now,
                    status = "READ",
                    isDelivered = true,
                    isRead = true
                )
                demoThreads[targetId] = existing + fwdMsg
            }
            return
        }
        viewModelScope.launch {
            val signedForwardContent = try {
                withContext(Dispatchers.IO) {
                    messageRepository.prepareForwardedMediaContent(context, baseForwardedContent)
                }
            } catch (_: Exception) {
                return@launch
            }
            for (targetId in targetChatIds) {
                try {
                    messageRepository.sendMessage(
                        context = context,
                        conversationId = targetId,
                        peerAccountId = targetId,
                        text = signedForwardContent
                    )
                } catch (_: Exception) {}
            }
        }
    }

    private fun resolveExpectedMediaSender(context: Context, rawDescriptor: String): String? {
        val matchingMsg = _uiState.value.messages.firstOrNull { it.text == rawDescriptor }
            ?: _uiState.value.activeSingleViewerMessage?.takeIf { it.text == rawDescriptor }
            ?: return null
        return when {
            matchingMsg.isFromMe -> SessionManager.getInstance(context).getAccountId()
            matchingMsg.senderAccountId.isNotBlank() -> matchingMsg.senderAccountId
            !_uiState.value.isGroup && _uiState.value.peerId.isNotBlank() -> _uiState.value.peerId
            else -> null
        }
    }

    fun toggleStar(context: Context, message: ChatMessage) {
        closeMessageActions()
        if (SovereignChunkCrypto.isViewOnceDescriptor(message.text)) return
        val peerId = currentChat?.id ?: _uiState.value.peerId
        val newStarred = !message.isStarred
        _uiState.update { state ->
            val updated = state.messages.map {
                if (it.id == message.id) it.copy(isStarred = newStarred) else it
            }
            if (isUiTestMode(context) && peerId.isNotBlank()) demoThreads[peerId] = updated
            state.copy(messages = updated)
        }
        if (isUiTestMode(context)) return
        viewModelScope.launch {
            try {
                messageRepository.toggleStarMessage(context, message.id, newStarred)
            } catch (_: Exception) {}
        }
    }

    fun togglePin(context: Context, message: ChatMessage) {
        closeMessageActions()
        if (SovereignChunkCrypto.isViewOnceDescriptor(message.text)) return
        val conversationId = currentChat?.id ?: _uiState.value.peerId
        val newPinned = !message.isPinned
        _uiState.update { state ->
            val updated = state.messages.map {
                if (it.id == message.id) it.copy(isPinned = newPinned) else if (newPinned) it.copy(isPinned = false) else it
            }
            if (isUiTestMode(context) && conversationId.isNotBlank()) demoThreads[conversationId] = updated
            val nextPinned = if (newPinned) message.copy(isPinned = true) else null
            state.copy(
                messages = updated,
                pinnedMessage = nextPinned,
                pinnedPollSummary = selectPinnedPollSummary(state.pollSummariesByMessageId, nextPinned)
            )
        }
        if (isUiTestMode(context)) return
        viewModelScope.launch {
            try {
                messageRepository.togglePinMessage(context, conversationId, message.id, newPinned)
            } catch (_: Exception) {}
        }
    }

    fun deleteMessage(context: Context, message: ChatMessage, forEveryone: Boolean) {
        closeMessageActions()
        discardUploadSession(message.id)
        val conversationId = currentChat?.id ?: _uiState.value.peerId
        demoReminders.remove(message.id)
        _uiState.update { state ->
            val updated = state.messages.filter { it.id != message.id }
            if (isUiTestMode(context) && conversationId.isNotBlank()) demoThreads[conversationId] = updated
            state.copy(
                messages = updated,
                pinnedMessage = if (state.pinnedMessage?.id == message.id) null else state.pinnedMessage,
                replyingToMessage = if (state.replyingToMessage?.id == message.id) null else state.replyingToMessage,
                activeReminderMessageIds = state.activeReminderMessageIds - message.id,
                demoSavedReminderItems = state.demoSavedReminderItems.filterNot { it.messageId == message.id },
                unreadMentionMessageIds = state.unreadMentionMessageIds - message.id,
                focusedMessageId = if (state.focusedMessageId == message.id) null else state.focusedMessageId
            )
        }
        if (isUiTestMode(context)) {
            demoPollsById.values.filter { it.messageId == message.id }.map { it.pollId }.forEach { pid ->
                demoPollsById.remove(pid)
                demoPollOptionsById.remove(pid)
                demoPollVotesById.remove(pid)
            }
            refreshDemoPolls(conversationId)
            return
        }
        viewModelScope.launch {
            try {
                messageRepository.deleteMessage(context, conversationId, message.id, forEveryone)
                refreshPollsForConversation(context, conversationId, _uiState.value.peerName)
            } catch (_: Exception) {}
        }
    }

    fun dismissFileError() {
        _uiState.update { it.copy(activeFileError = null) }
    }

    fun showMicPermissionError() {
        _uiState.update {
            it.copy(
                activeFileError = FileTransferErrorMapper.buildUiError(
                    reason = FileTransferFailureReason.CHAT_RESTRICTED_OR_MIC_DENIED,
                    direction = TransferDirection.UPLOAD,
                    isMicPermissionDenied = true
                )
            )
        }
    }

    fun openTransferErrorForKey(transferKey: String, fileName: String = "") {
        val saved = lastTransferErrors[transferKey]
        val error = saved ?: run {
            val progress = _uiState.value.mediaTransfers[transferKey]
            FileTransferErrorMapper.buildUiError(
                reason = FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT,
                direction = progress?.direction ?: TransferDirection.UPLOAD,
                fileName = fileName.ifBlank { progress?.fileName.orEmpty() },
                transferredBytes = progress?.bytesTransferred ?: 0L,
                totalBytes = progress?.totalBytes ?: 0L,
                transferKey = transferKey
            )
        }
        _uiState.update { it.copy(activeFileError = error) }
    }

    fun cancelTransfer(transferKey: String) {
        activeTransferJobs.remove(transferKey)?.cancel()
        _uiState.update { state ->
            val current = state.mediaTransfers[transferKey]
            val updatedMap = if (current != null) {
                state.mediaTransfers + (transferKey to current.copy(
                    status = TransferStatus.PAUSED,
                    retryInSeconds = 0,
                    canResume = true
                ))
            } else {
                state.mediaTransfers
            }
            val updatedMsgs = if (transferKey.startsWith("temp_")) {
                state.messages.map { msg -> if (msg.id == transferKey) msg.copy(status = "FAILED") else msg }
            } else {
                state.messages
            }
            state.copy(
                downloadingTicketIds = state.downloadingTicketIds - transferKey,
                mediaTransfers = updatedMap,
                messages = updatedMsgs
            )
        }
    }

    fun resumeTransfer(context: Context, transferKey: String) {
        if (!FileTransferRateLimiter.tryAcquireActionTap("resume:$transferKey")) {
            return
        }
        val activeCooldown = FileTransferRateLimiter.maxCooldownSeconds(
            "global_file",
            "status:$transferKey",
            if (resumableUploads.containsKey(transferKey)) "init" else "status:$transferKey",
            if (resumableUploads.containsKey(transferKey)) "voucher" else "global_file"
        )
        if (activeCooldown > 0) {
            val progress = _uiState.value.mediaTransfers[transferKey]
            val direction = if (resumableUploads.containsKey(transferKey)) {
                TransferDirection.UPLOAD
            } else {
                progress?.direction ?: TransferDirection.DOWNLOAD
            }
            val descriptor = if (direction == TransferDirection.DOWNLOAD) {
                _uiState.value.messages.firstOrNull { msg ->
                    msg.id == transferKey || SovereignChunkCrypto.decodeDescriptor(msg.text)?.blobId == transferKey
                }?.text ?: _uiState.value.activeFileError?.rawDescriptor
            } else {
                null
            }
            _uiState.update {
                it.copy(
                    activeFileError = FileTransferErrorMapper.buildUiError(
                        reason = FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                        direction = direction,
                        fileName = progress?.fileName ?: _uiState.value.activeFileError?.fileName.orEmpty(),
                        transferredBytes = progress?.bytesTransferred ?: 0L,
                        totalBytes = progress?.totalBytes ?: 0L,
                        transferKey = transferKey,
                        rawDescriptor = descriptor,
                        retryAfterSeconds = activeCooldown
                    )
                )
            }
            return
        }

        dismissFileError()
        val stagedSession = resumableUploads[transferKey]
        if (stagedSession != null) {
            launchUploadSession(context, stagedSession)
            return
        }
        val descriptor = _uiState.value.messages.firstOrNull { msg ->
            msg.id == transferKey || SovereignChunkCrypto.decodeDescriptor(msg.text)?.blobId == transferKey
        }?.text ?: _uiState.value.activeFileError?.rawDescriptor
        if (!descriptor.isNullOrBlank()) {
            downloadMediaToCacheOnly(context, descriptor)
        }
    }

    fun removeFailedUploadMessage(tempId: String) {
        discardUploadSession(tempId)
        _uiState.update { state ->
            state.copy(
                messages = state.messages.filter { it.id != tempId },
                activeFileError = if (state.activeFileError?.transferKey == tempId) null else state.activeFileError
            )
        }
    }

    private fun discardUploadSession(tempId: String) {
        activeTransferJobs.remove(tempId)?.cancel()
        lastTransferErrors.remove(tempId)
        resumableUploads.remove(tempId)?.let { session ->
            session.checkpoint.wipeSecrets()
            ChatFileHelper.discardUploadStagingFile(tempId, session.stagedFile)
        }
        _uiState.update { state ->
            state.copy(mediaTransfers = state.mediaTransfers - tempId)
        }
    }

    private fun clearConversationTransfers() {
        activeTransferJobs.values.forEach { it.cancel() }
        activeTransferJobs.clear()
        resumableUploads.forEach { (tempId, session) ->
            session.checkpoint.wipeSecrets()
            ChatFileHelper.discardUploadStagingFile(tempId, session.stagedFile)
        }
        resumableUploads.clear()
        lastTransferErrors.clear()
    }

    private fun updateTransferProgress(progress: MediaTransferProgress) {
        _uiState.update { state ->
            val nextTransfers = if (progress.status == TransferStatus.COMPLETED) {
                state.mediaTransfers - progress.transferKey
            } else {
                state.mediaTransfers + (progress.transferKey to progress)
            }
            val nextDownloading = when {
                progress.direction != TransferDirection.DOWNLOAD -> state.downloadingTicketIds
                progress.status == TransferStatus.ACTIVE ||
                    progress.status == TransferStatus.AUTO_RETRYING ||
                    progress.status == TransferStatus.PREPARING ->
                    state.downloadingTicketIds + progress.transferKey
                else -> state.downloadingTicketIds - progress.transferKey
            }
            state.copy(
                mediaTransfers = nextTransfers,
                downloadingTicketIds = nextDownloading
            )
        }
    }

    private fun checkCanSendAttachment(fileName: String, mimeType: String): Boolean {
        val state = _uiState.value
        val restricted = state.isBlocked || (
            state.isGroup &&
                state.groupPolicies.sendMessagesRole == "ADMINS" &&
                state.groupMembers.none {
                    (it.id == "self" || it.role == GroupRole.OWNER) &&
                        (it.role == GroupRole.OWNER || it.role == GroupRole.ADMIN)
                }
            )
        if (restricted) {
            _uiState.update {
                it.copy(
                    activeFileError = FileTransferErrorMapper.buildUiError(
                        reason = FileTransferFailureReason.CHAT_RESTRICTED_OR_MIC_DENIED,
                        direction = TransferDirection.UPLOAD,
                        fileName = fileName,
                        mimeType = mimeType
                    )
                )
            }
            return false
        }
        return true
    }

    private fun launchUploadSession(context: Context, session: StagedUploadSession) {
        val tempId = session.tempId
        activeTransferJobs.remove(tempId)?.cancel()

        _uiState.update { state ->
            val updatedMsgs = state.messages.map { msg ->
                if (msg.id == tempId) msg.copy(status = "SENDING") else msg
            }
            val prevDone = state.mediaTransfers[tempId]?.bytesTransferred ?: 0L
            state.copy(
                messages = updatedMsgs,
                mediaTransfers = state.mediaTransfers + (
                    tempId to MediaTransferProgress(
                        transferKey = tempId,
                        direction = TransferDirection.UPLOAD,
                        status = TransferStatus.ACTIVE,
                        bytesTransferred = prevDone.coerceIn(0L, session.totalPlainBytes),
                        totalBytes = session.totalPlainBytes,
                        fileName = session.fileName,
                        canResume = true
                    )
                    )
            )
        }

        val job = viewModelScope.launch {
            try {
                val result = messageRepository.sendMediaFileResumable(
                    context = context,
                    conversationId = session.peerId,
                    peerAccountId = session.peerId,
                    transferKey = tempId,
                    stagedFile = session.stagedFile,
                    totalPlainBytes = session.totalPlainBytes,
                    mimeType = session.mimeType,
                    fileName = session.fileName,
                    blurredThumbB64Url = session.blurredThumbB64Url,
                    durationMs = session.durationMs,
                    waveformB64Url = session.waveformB64Url,
                    viewOnce = session.viewOnce,
                    strictFlattenPdf = session.strictFlattenPdf,
                    forceConfidential = session.isConfidential,
                    checkpoint = session.checkpoint,
                    onProgress = { progress -> updateTransferProgress(progress) }
                )

                result.onSuccess { deliveredMsg ->
                    resumableUploads.remove(tempId)
                    lastTransferErrors.remove(tempId)
                    _uiState.update { state ->
                        state.copy(
                            messages = state.messages.map { msg -> if (msg.id == tempId) deliveredMsg else msg },
                            mediaTransfers = state.mediaTransfers - tempId,
                            isViewOnceUploadEnabled = if (session.viewOnce) false else state.isViewOnceUploadEnabled,
                            activeFileError = if (state.activeFileError?.transferKey == tempId) null else state.activeFileError
                        )
                    }
                }.onFailure { err ->
                    val currentProgress = _uiState.value.mediaTransfers[tempId]
                    val uiErr = FileTransferErrorMapper.fromThrowable(
                        throwable = err,
                        direction = TransferDirection.UPLOAD,
                        fileName = session.fileName,
                        transferredBytes = currentProgress?.bytesTransferred ?: 0L,
                        totalBytes = session.totalPlainBytes,
                        transferKey = tempId,
                        mimeType = session.mimeType
                    )
                    lastTransferErrors[tempId] = uiErr
                    _uiState.update { state ->
                        val cur = state.mediaTransfers[tempId]
                        state.copy(
                            messages = state.messages.map { msg -> if (msg.id == tempId) msg.copy(status = "FAILED") else msg },
                            mediaTransfers = if (cur != null) {
                                state.mediaTransfers + (tempId to cur.copy(
                                    status = TransferStatus.FAILED,
                                    retryInSeconds = 0,
                                    canResume = true
                                ))
                            } else {
                                state.mediaTransfers
                            },
                            activeFileError = uiErr
                        )
                    }
                }
            } catch (_: CancellationException) {
                _uiState.update { state ->
                    val cur = state.mediaTransfers[tempId]
                    state.copy(
                        messages = state.messages.map { msg -> if (msg.id == tempId) msg.copy(status = "FAILED") else msg },
                        mediaTransfers = if (cur != null) {
                            state.mediaTransfers + (tempId to cur.copy(
                                status = TransferStatus.PAUSED,
                                retryInSeconds = 0,
                                canResume = true
                            ))
                        } else {
                            state.mediaTransfers
                        }
                    )
                }
            } finally {
                activeTransferJobs.remove(tempId)
            }
        }
        activeTransferJobs[tempId] = job
    }

    fun openMessageInfo(message: ChatMessage) {
        _uiState.update {
            it.copy(
                infoMessage = message,
                isMessageActionsOpen = false,
                selectedMessageForActions = null
            )
        }
    }

    fun closeMessageInfo() {
        _uiState.update { it.copy(infoMessage = null) }
    }

    /**
     * Out-of-Band Encrypted Media Transfer.
     * Sanitizes, encrypts, and uploads attachment bytes with live chunk progress and pause/resume.
     */
    fun sendMediaAttachment(
        context: Context,
        rawBytes: ByteArray,
        mimeType: String,
        fileName: String = "attachment"
    ) {
        val peerId = currentChat?.id ?: _uiState.value.peerId
        if (peerId.isBlank()) return
        val useViewOnce = _uiState.value.isViewOnceUploadEnabled
        val useConfidential = _uiState.value.isConfidential
        val useStrictPdf = _uiState.value.isStrictFlattenPdfEnabled &&
            SovereignFileSanitizer.isPdfMimeOrExtension(mimeType, fileName)
        setAttachmentSheetVisible(false)
        if (!checkCanSendAttachment(fileName, mimeType)) return

        val now = System.currentTimeMillis()
        val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
        val currentTime = timeFormat.format(Date(now))
        val tempId = "temp_${UUID.randomUUID()}"

        val optimisticMessage = ChatMessage(
            id = tempId,
            text = "[MEDIA:$mimeType:pending:token:key:hash:$fileName]",
            senderName = "Me",
            isFromMe = true,
            timestamp = currentTime,
            timestampMillis = now,
            status = "SENDING",
            isDelivered = false,
            isRead = false,
            isEncrypted = true,
            isConfidential = _uiState.value.isConfidential
        )

        _uiState.update {
            it.copy(
                messages = it.messages + optimisticMessage,
                mediaTransfers = it.mediaTransfers + (
                    tempId to MediaTransferProgress(
                        transferKey = tempId,
                        direction = TransferDirection.UPLOAD,
                        status = TransferStatus.PREPARING,
                        bytesTransferred = 0L,
                        totalBytes = rawBytes.size.toLong().coerceAtLeast(1L),
                        fileName = fileName,
                        canResume = false
                    )
                    )
            )
        }
        ConversationSoundEngine.playOutgoingFeedback(context)

        if (isUiTestMode(context)) {
            _uiState.update { state ->
                val updated = state.messages.map { msg ->
                    if (msg.id == tempId) msg.copy(isDelivered = true, isRead = true, status = "READ") else msg
                }
                demoThreads[peerId] = updated
                state.copy(
                    messages = updated,
                    mediaTransfers = state.mediaTransfers - tempId,
                    isViewOnceUploadEnabled = if (useViewOnce) false else state.isViewOnceUploadEnabled
                )
            }
            return
        }

        val prepJob = viewModelScope.launch {
            try {
                val prepared = withContext(Dispatchers.IO) {
                    if (rawBytes.isEmpty()) {
                        throw FileTransferException(FileTransferFailureReason.EMPTY_OR_UNREADABLE, "Cannot send empty media file.")
                    }
                    if (rawBytes.size.toLong() > SovereignChunkCrypto.MAX_FILE_BYTES) {
                        throw FileTransferException(FileTransferFailureReason.FILE_TOO_LARGE, "File exceeds 100 MB limit.")
                    }
                    when {
                        ChatFileHelper.isAudioMime(mimeType) -> {
                            val san = ChatFileHelper.sanitizeAudioAndExtractMetadata(rawBytes, mimeType)
                            val plainLen = san.cleanBytes.size.toLong()
                            val file = ChatFileHelper.stageBytesToUploadFile(context, tempId, san.cleanBytes)
                            if (san.cleanBytes !== rawBytes) SecureZeroizer.wipe(san.cleanBytes)
                            StagedUploadSession(
                                tempId = tempId,
                                peerId = peerId,
                                stagedFile = file,
                                totalPlainBytes = plainLen,
                                mimeType = san.outputMimeType,
                                fileName = fileName,
                                durationMs = if (useViewOnce) 0L else san.durationMs,
                                waveformB64Url = if (useViewOnce) "" else san.waveformB64Url,
                                viewOnce = useViewOnce,
                                isConfidential = useConfidential
                            )
                        }
                        ChatFileHelper.isRasterImageMime(mimeType) -> {
                            val san = ChatFileHelper.sanitizeImageAndBuildPreview(rawBytes, mimeType)
                            val plainLen = san.cleanBytes.size.toLong()
                            val file = ChatFileHelper.stageBytesToUploadFile(context, tempId, san.cleanBytes)
                            if (san.cleanBytes !== rawBytes) SecureZeroizer.wipe(san.cleanBytes)
                            StagedUploadSession(
                                tempId = tempId,
                                peerId = peerId,
                                stagedFile = file,
                                totalPlainBytes = plainLen,
                                mimeType = san.outputMimeType,
                                fileName = fileName,
                                blurredThumbB64Url = if (useViewOnce) "" else san.blurredThumbB64Url,
                                viewOnce = useViewOnce,
                                isConfidential = useConfidential
                            )
                        }
                        useStrictPdf -> {
                            val flattened = ChatFileHelper.strictFlattenPdfBytes(
                                context = context,
                                rawPdfBytes = rawBytes,
                                maxOutputBytes = SovereignChunkCrypto.MAX_FILE_BYTES
                            )
                            val plainLen = flattened.size.toLong()
                            val file = ChatFileHelper.stageBytesToUploadFile(context, tempId, flattened)
                            SecureZeroizer.wipe(flattened)
                            StagedUploadSession(
                                tempId = tempId,
                                peerId = peerId,
                                stagedFile = file,
                                totalPlainBytes = plainLen,
                                mimeType = "application/pdf",
                                fileName = fileName,
                                viewOnce = useViewOnce,
                                strictFlattenPdf = true,
                                isConfidential = useConfidential
                            )
                        }
                        else -> {
                            val clean = SovereignFileSanitizer.sanitizeContainerBytes(rawBytes, mimeType, fileName)
                            val plainLen = clean.size.toLong()
                            val file = ChatFileHelper.stageBytesToUploadFile(context, tempId, clean)
                            if (clean !== rawBytes) SecureZeroizer.wipe(clean)
                            StagedUploadSession(
                                tempId = tempId,
                                peerId = peerId,
                                stagedFile = file,
                                totalPlainBytes = plainLen,
                                mimeType = mimeType,
                                fileName = fileName,
                                viewOnce = useViewOnce,
                                isConfidential = useConfidential
                            )
                        }
                    }
                }
                resumableUploads[tempId] = prepared
                launchUploadSession(context, prepared)
            } catch (_: CancellationException) {
                removeFailedUploadMessage(tempId)
            } catch (t: Throwable) {
                val uiErr = FileTransferErrorMapper.fromThrowable(
                    throwable = t,
                    direction = TransferDirection.UPLOAD,
                    fileName = fileName,
                    totalBytes = rawBytes.size.toLong().coerceAtLeast(0L),
                    mimeType = mimeType
                )
                removeFailedUploadMessage(tempId)
                _uiState.update { it.copy(activeFileError = uiErr) }
            }
        }
        activeTransferJobs[tempId] = prepJob
    }

    /**
     * Captures and sends a camera picture cleanly with zero EXIF/GPS tags + blurred E2EE preview.
     */
    fun sendCameraPhoto(
        context: Context,
        bitmap: android.graphics.Bitmap
    ) {
        val stream = java.io.ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, stream)
        val bytes = stream.toByteArray()
        val fileName = ChatFileHelper.buildAnonymousFileName("pending", "image/jpeg")
        sendMediaAttachment(context, bytes, "image/jpeg", fileName)
    }

    /**
     * Handles single or batch gallery/document/audio URI selection cleanly:
     * - Single selection when batch sheet is closed sends immediately via [sendMediaUri].
     * - Multi-selection (or additions while batch sheet is open) queues up to 10 files into
     *   [ChatUiState.pendingBatchAttachments] for review before ordered encrypted upload.
     */
    fun enqueuePickedMediaUris(
        context: Context,
        uris: List<Uri>,
        fallbackMimeType: String
    ) {
        if (uris.isEmpty()) return
        val uniqueUris = uris.distinct()
        val existing = _uiState.value.pendingBatchAttachments

        if (uniqueUris.size == 1 && existing.isEmpty() && !_uiState.value.isBatchSheetOpen) {
            val singleUri = uniqueUris.first()
            val resolvedMime = context.contentResolver.getType(singleUri) ?: fallbackMimeType
            val fileName = ChatFileHelper.getFileNameFromUri(context, singleUri)
                ?: ChatFileHelper.buildAnonymousFileName("pending", resolvedMime)
            sendMediaUri(context, singleUri, resolvedMime, fileName)
            return
        }

        setAttachmentSheetVisible(false)
        viewModelScope.launch {
            val built = withContext(Dispatchers.IO) {
                uniqueUris.map { picked ->
                    val mime = context.contentResolver.getType(picked) ?: fallbackMimeType
                    val name = ChatFileHelper.getFileNameFromUri(context, picked)
                        ?: ChatFileHelper.buildAnonymousFileName("pending", mime)
                    val size = ChatFileHelper.queryUriByteSize(context, picked)
                    val err = BatchMediaQueuePlanner.validateFileBounds(size)
                    PendingBatchAttachment(
                        id = "batch_${UUID.randomUUID()}",
                        uri = picked,
                        fileName = name,
                        mimeType = mime,
                        knownSizeBytes = size,
                        validationError = err
                    )
                }
            }
            val merged = BatchMediaQueuePlanner.mergePendingBatch(
                existing = _uiState.value.pendingBatchAttachments,
                incoming = built,
                idSelector = { it.uri.toString() }
            )
            _uiState.update {
                it.copy(
                    pendingBatchAttachments = merged.items,
                    isBatchSheetOpen = merged.items.isNotEmpty()
                )
            }
            if (merged.droppedOverflowCount > 0) {
                android.widget.Toast.makeText(
                    context,
                    "Up to ${BatchMediaQueuePlanner.MAX_BATCH_FILES} files per encrypted batch (${merged.droppedOverflowCount} skipped).",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun removePendingBatchAttachment(id: String) {
        _uiState.update { state ->
            val remaining = state.pendingBatchAttachments.filterNot { it.id == id }
            state.copy(
                pendingBatchAttachments = remaining,
                isBatchSheetOpen = remaining.isNotEmpty()
            )
        }
    }

    fun clearPendingBatch() {
        _uiState.update {
            it.copy(
                pendingBatchAttachments = emptyList(),
                isBatchSheetOpen = false
            )
        }
    }

    fun confirmAndSendBatch(context: Context) {
        val state = _uiState.value
        val validItems = state.pendingBatchAttachments.filter { it.validationError == null }
        if (validItems.isEmpty()) {
            clearPendingBatch()
            return
        }
        val peerId = currentChat?.id ?: state.peerId
        if (peerId.isBlank()) return
        val firstValid = validItems.first()
        if (!checkCanSendAttachment(firstValid.fileName, firstValid.mimeType)) return

        val useViewOnce = state.isViewOnceUploadEnabled
        val useConfidential = state.isConfidential
        val baseFlattenPdf = state.isStrictFlattenPdfEnabled
        _uiState.update {
            it.copy(
                pendingBatchAttachments = emptyList(),
                isBatchSheetOpen = false,
                isAttachmentSheetOpen = false
            )
        }

        val baseNow = System.currentTimeMillis()
        val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
        val queuedEntries = validItems.mapIndexed { idx, item ->
            val ts = baseNow + idx
            val tempId = "temp_${UUID.randomUUID()}"
            val optimisticMsg = ChatMessage(
                id = tempId,
                text = "[MEDIA:${item.mimeType}:pending:token:key:hash:${item.fileName}]",
                senderName = "Me",
                isFromMe = true,
                timestamp = timeFormat.format(Date(ts)),
                timestampMillis = ts,
                status = "SENDING",
                isDelivered = false,
                isRead = false,
                isEncrypted = true,
                isConfidential = _uiState.value.isConfidential
            )
            val initProgress = MediaTransferProgress(
                transferKey = tempId,
                direction = TransferDirection.UPLOAD,
                status = TransferStatus.PREPARING,
                bytesTransferred = 0L,
                totalBytes = item.knownSizeBytes.coerceAtLeast(0L),
                fileName = item.fileName,
                canResume = false
            )
            Triple(item, optimisticMsg, initProgress)
        }

        _uiState.update { st ->
            st.copy(
                messages = st.messages + queuedEntries.map { it.second },
                mediaTransfers = st.mediaTransfers + queuedEntries.associate { it.second.id to it.third }
            )
        }
        ConversationSoundEngine.playOutgoingFeedback(context)

        if (isUiTestMode(context)) {
            _uiState.update { st ->
                val doneIds = queuedEntries.map { it.second.id }.toSet()
                val updatedMsgs = st.messages.map { msg ->
                    if (msg.id in doneIds) msg.copy(isDelivered = true, isRead = true, status = "READ") else msg
                }
                demoThreads[peerId] = updatedMsgs
                var nextTransfers = st.mediaTransfers
                doneIds.forEach { nextTransfers = nextTransfers - it }
                st.copy(
                    messages = updatedMsgs,
                    mediaTransfers = nextTransfers,
                    isViewOnceUploadEnabled = if (useViewOnce) false else st.isViewOnceUploadEnabled
                )
            }
            return
        }

        val scrubSemaphore = Semaphore(2)
        queuedEntries.forEach { (item, optimisticMsg, _) ->
            val tempId = optimisticMsg.id
            val useStrictPdf = baseFlattenPdf && SovereignFileSanitizer.isPdfMimeOrExtension(item.mimeType, item.fileName)
            val job = viewModelScope.launch {
                try {
                    val prepared = scrubSemaphore.withPermit {
                        withContext(Dispatchers.IO) {
                            prepareStagedSessionFromUri(
                                context = context,
                                peerId = peerId,
                                tempId = tempId,
                                uri = item.uri,
                                mimeType = item.mimeType,
                                fileName = item.fileName,
                                useViewOnce = useViewOnce,
                                useStrictPdf = useStrictPdf,
                                useConfidential = useConfidential
                            )
                        }
                    }
                    resumableUploads[tempId] = prepared
                    launchUploadSession(context, prepared)
                } catch (_: CancellationException) {
                    removeFailedUploadMessage(tempId)
                } catch (t: Throwable) {
                    val uiErr = FileTransferErrorMapper.fromThrowable(
                        throwable = t,
                        direction = TransferDirection.UPLOAD,
                        fileName = item.fileName,
                        totalBytes = item.knownSizeBytes.coerceAtLeast(0L),
                        mimeType = item.mimeType
                    )
                    removeFailedUploadMessage(tempId)
                    _uiState.update { it.copy(activeFileError = uiErr) }
                }
            }
            activeTransferJobs[tempId] = job
        }
    }

    private fun prepareStagedSessionFromUri(
        context: Context,
        peerId: String,
        tempId: String,
        uri: Uri,
        mimeType: String,
        fileName: String,
        useViewOnce: Boolean,
        useStrictPdf: Boolean,
        useConfidential: Boolean = false
    ): StagedUploadSession {
        val uriBytesSize = ChatFileHelper.queryUriByteSize(context, uri)
        if (uriBytesSize > SovereignChunkCrypto.MAX_FILE_BYTES) {
            throw FileTransferException(
                FileTransferFailureReason.FILE_TOO_LARGE,
                "File exceeds 100 MB limit."
            )
        }
        return if (ChatFileHelper.isRasterImageMime(mimeType)) {
            val sanitized = ChatFileHelper.sanitizeImageFromUri(context, uri, mimeType)
                ?: throw FileTransferException(
                    FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA,
                    "Unable to safely decode and sanitize selected image."
                )
            val file = ChatFileHelper.stageBytesToUploadFile(context, tempId, sanitized.cleanBytes)
            val plainBytesLen = sanitized.cleanBytes.size.toLong()
            SecureZeroizer.wipe(sanitized.cleanBytes)
            StagedUploadSession(
                tempId = tempId,
                peerId = peerId,
                stagedFile = file,
                totalPlainBytes = plainBytesLen,
                mimeType = sanitized.outputMimeType,
                fileName = fileName,
                blurredThumbB64Url = if (useViewOnce) "" else sanitized.blurredThumbB64Url,
                viewOnce = useViewOnce,
                isConfidential = useConfidential
            )
        } else if (ChatFileHelper.isAudioMime(mimeType) && uriBytesSize <= SovereignChunkCrypto.MAX_FILE_BYTES) {
            val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw FileTransferException(
                    FileTransferFailureReason.EMPTY_OR_UNREADABLE,
                    "Unable to read selected audio"
                )
            if (rawBytes.isEmpty()) {
                throw FileTransferException(FileTransferFailureReason.EMPTY_OR_UNREADABLE, "Empty audio file")
            }
            val sanitizedAudio = ChatFileHelper.sanitizeAudioAndExtractMetadata(rawBytes, mimeType)
            if (sanitizedAudio.cleanBytes !== rawBytes) {
                SecureZeroizer.wipe(rawBytes)
            }
            val file = ChatFileHelper.stageBytesToUploadFile(context, tempId, sanitizedAudio.cleanBytes)
            val plainBytesLen = sanitizedAudio.cleanBytes.size.toLong()
            SecureZeroizer.wipe(sanitizedAudio.cleanBytes)
            StagedUploadSession(
                tempId = tempId,
                peerId = peerId,
                stagedFile = file,
                totalPlainBytes = plainBytesLen,
                mimeType = sanitizedAudio.outputMimeType,
                fileName = fileName,
                durationMs = if (useViewOnce) 0L else sanitizedAudio.durationMs,
                waveformB64Url = if (useViewOnce) "" else sanitizedAudio.waveformB64Url,
                viewOnce = useViewOnce,
                isConfidential = useConfidential
            )
        } else {
            val payload = ChatFileHelper.prepareSanitizedContainerUpload(
                context = context,
                uri = uri,
                mimeType = mimeType,
                originalFileName = fileName,
                knownSizeBytes = uriBytesSize,
                maxBytes = SovereignChunkCrypto.MAX_FILE_BYTES,
                strictFlattenPdf = useStrictPdf
            )
            val totalPlain = payload.totalPlainBytes
            val stagedFile = ChatFileHelper.stagePayloadToUploadFile(context, tempId, payload)
            StagedUploadSession(
                tempId = tempId,
                peerId = peerId,
                stagedFile = stagedFile,
                totalPlainBytes = totalPlain,
                mimeType = payload.outputMimeType,
                fileName = fileName,
                blurredThumbB64Url = if (useViewOnce) "" else payload.blurredThumbB64Url,
                durationMs = if (useViewOnce) 0L else payload.durationMs,
                viewOnce = useViewOnce,
                strictFlattenPdf = useStrictPdf,
                isConfidential = useConfidential
            )
        }
    }

    /**
     * Handles gallery & document URIs cleanly with pre-transfer validation, metadata scrubbing,
     * live chunk progress bar, cancel (`✕`), auto-retry, one-tap resume (`↻`), and bottom-to-up errors.
     */
    fun sendMediaUri(
        context: Context,
        uri: Uri,
        mimeType: String,
        fileName: String
    ) {
        val peerId = currentChat?.id ?: _uiState.value.peerId
        if (peerId.isBlank()) return
        val useViewOnce = _uiState.value.isViewOnceUploadEnabled
        val useConfidential = _uiState.value.isConfidential
        val useStrictPdf = _uiState.value.isStrictFlattenPdfEnabled &&
            SovereignFileSanitizer.isPdfMimeOrExtension(mimeType, fileName)
        setAttachmentSheetVisible(false)
        if (!checkCanSendAttachment(fileName, mimeType)) return

        val knownSize = ChatFileHelper.queryUriByteSize(context, uri)
        if (knownSize > SovereignChunkCrypto.MAX_FILE_BYTES) {
            _uiState.update {
                it.copy(
                    activeFileError = FileTransferErrorMapper.buildUiError(
                        reason = FileTransferFailureReason.FILE_TOO_LARGE,
                        direction = TransferDirection.UPLOAD,
                        fileName = fileName,
                        totalBytes = knownSize,
                        mimeType = mimeType
                    )
                )
            }
            return
        }

        val now = System.currentTimeMillis()
        val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
        val currentTime = timeFormat.format(Date(now))
        val tempId = "temp_${UUID.randomUUID()}"

        val optimisticMessage = ChatMessage(
            id = tempId,
            text = "[MEDIA:$mimeType:pending:token:key:hash:$fileName]",
            senderName = "Me",
            isFromMe = true,
            timestamp = currentTime,
            timestampMillis = now,
            status = "SENDING",
            isDelivered = false,
            isRead = false,
            isEncrypted = true,
            isConfidential = _uiState.value.isConfidential
        )

        _uiState.update {
            it.copy(
                messages = it.messages + optimisticMessage,
                mediaTransfers = it.mediaTransfers + (
                    tempId to MediaTransferProgress(
                        transferKey = tempId,
                        direction = TransferDirection.UPLOAD,
                        status = TransferStatus.PREPARING,
                        bytesTransferred = 0L,
                        totalBytes = if (knownSize > 0L) knownSize else 0L,
                        fileName = fileName,
                        canResume = false
                    )
                    )
            )
        }
        ConversationSoundEngine.playOutgoingFeedback(context)

        if (isUiTestMode(context)) {
            _uiState.update { state ->
                val updated = state.messages.map { msg ->
                    if (msg.id == tempId) msg.copy(isDelivered = true, isRead = true, status = "READ") else msg
                }
                demoThreads[peerId] = updated
                state.copy(
                    messages = updated,
                    mediaTransfers = state.mediaTransfers - tempId,
                    isViewOnceUploadEnabled = if (useViewOnce) false else state.isViewOnceUploadEnabled
                )
            }
            return
        }

        val prepJob = viewModelScope.launch {
            try {
                val prepared = withContext(Dispatchers.IO) {
                    prepareStagedSessionFromUri(
                        context = context,
                        peerId = peerId,
                        tempId = tempId,
                        uri = uri,
                        mimeType = mimeType,
                        fileName = fileName,
                        useViewOnce = useViewOnce,
                        useStrictPdf = useStrictPdf,
                        useConfidential = useConfidential
                    )
                }
                resumableUploads[tempId] = prepared
                launchUploadSession(context, prepared)
            } catch (_: CancellationException) {
                removeFailedUploadMessage(tempId)
            } catch (t: Throwable) {
                val uiErr = FileTransferErrorMapper.fromThrowable(
                    throwable = t,
                    direction = TransferDirection.UPLOAD,
                    fileName = fileName,
                    totalBytes = if (knownSize > 0L) knownSize else 0L,
                    mimeType = mimeType
                )
                removeFailedUploadMessage(tempId)
                _uiState.update { it.copy(activeFileError = uiErr) }
            }
        }
        activeTransferJobs[tempId] = prepJob
    }

    fun downloadMediaToCacheOnly(context: Context, rawDescriptor: String) {
        downloadAndOpenMedia(context, rawDescriptor) { _, _ -> }
    }

    fun saveOrOpenMediaIfAllowed(
        context: Context,
        rawDescriptor: String,
        onOpenFile: (File, String) -> Unit
    ) {
        if (SovereignChunkCrypto.isViewOnceDescriptor(rawDescriptor) ||
            isDescriptorProtectedByConfidential(rawDescriptor)
        ) {
            Toast.makeText(
                context,
                "Confidential chat: saving or opening files externally is off.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        downloadAndOpenMedia(context, rawDescriptor, onOpenFile)
    }

    /**
     * Downloads, verifies, decrypts N-chunk media cleanly into encrypted `.lqm` storage with
     * live progress, cancel (`✕`), auto-retry, resumable retries (`↻`), and bottom-to-up errors.
     */
    fun downloadAndOpenMedia(
        context: Context,
        rawDescriptor: String,
        onOpenFile: (java.io.File, String) -> Unit
    ) {
        val parsed = SovereignChunkCrypto.decodeDescriptor(rawDescriptor) ?: return
        val mimeType = parsed.mimeType
        val ticketId = parsed.blobId
        val fileName = parsed.fileName
        val displayNames = ChatFileHelper.resolveDisplayNames(context, rawDescriptor, isFromMe = false)
        val totalSize = parsed.envelope?.sz ?: 0L

        if (isUiTestMode(context) || ticketId.startsWith("demo_")) {
            android.widget.Toast.makeText(
                context,
                "UI Test preview attachment: ${displayNames.primaryName}",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }

        val localFile = try {
            ChatFileHelper.resolveEncryptedMediaCacheFile(context, ticketId, fileName)
        } catch (se: SecurityException) {
            _uiState.update {
                it.copy(
                    activeFileError = FileTransferErrorMapper.fromThrowable(
                        throwable = se,
                        direction = TransferDirection.DOWNLOAD,
                        fileName = displayNames.primaryName,
                        totalBytes = totalSize,
                        transferKey = ticketId,
                        rawDescriptor = rawDescriptor,
                        mimeType = mimeType
                    )
                )
            }
            return
        }

        if (SovereignMediaCache.isHealthyLqmFile(localFile)) {
            onOpenFile(localFile, mimeType)
            return
        }

        if (_uiState.value.downloadingTicketIds.contains(ticketId)) return
        if (!FileTransferRateLimiter.tryAcquireActionTap("dl:$ticketId")) return

        val dlCooldown = FileTransferRateLimiter.maxCooldownSeconds("global_file", "status:$ticketId")
        if (dlCooldown > 0) {
            val current = _uiState.value.mediaTransfers[ticketId]
            _uiState.update {
                it.copy(
                    activeFileError = FileTransferErrorMapper.buildUiError(
                        reason = FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                        direction = TransferDirection.DOWNLOAD,
                        fileName = displayNames.primaryName,
                        transferredBytes = current?.bytesTransferred ?: 0L,
                        totalBytes = totalSize,
                        transferKey = ticketId,
                        rawDescriptor = rawDescriptor,
                        mimeType = mimeType,
                        retryAfterSeconds = dlCooldown
                    )
                )
            }
            return
        }

        val (partFile, _) = ChatFileHelper.resolveDownloadPartFiles(context, ticketId)
        val existingBytes = if (partFile.exists()) SovereignMediaCache.readPlainLength(partFile).coerceAtLeast(0L) else 0L
        updateTransferProgress(
            MediaTransferProgress(
                transferKey = ticketId,
                direction = TransferDirection.DOWNLOAD,
                status = TransferStatus.ACTIVE,
                bytesTransferred = existingBytes.coerceIn(0L, totalSize.coerceAtLeast(existingBytes)),
                totalBytes = totalSize,
                fileName = displayNames.primaryName,
                canResume = true
            )
        )

        val job = viewModelScope.launch {
            try {
                val res = messageRepository.downloadAndDecryptToFileChecked(
                    context = context,
                    rawDescriptor = rawDescriptor,
                    targetFile = localFile,
                    onProgress = { progress ->
                        updateTransferProgress(progress.copy(fileName = displayNames.primaryName))
                    },
                    expectedSenderAccountId = resolveExpectedMediaSender(context, rawDescriptor)
                )

                res.onSuccess { downloadedFile ->
                    lastTransferErrors.remove(ticketId)
                    if (downloadedFile.exists() && downloadedFile.length() > 0L) {
                        onOpenFile(downloadedFile, mimeType)
                    }
                }.onFailure { err ->
                    val current = _uiState.value.mediaTransfers[ticketId]
                    val uiErr = FileTransferErrorMapper.fromThrowable(
                        throwable = err,
                        direction = TransferDirection.DOWNLOAD,
                        fileName = displayNames.primaryName,
                        transferredBytes = current?.bytesTransferred ?: 0L,
                        totalBytes = totalSize,
                        transferKey = ticketId,
                        rawDescriptor = rawDescriptor,
                        mimeType = mimeType
                    )
                    lastTransferErrors[ticketId] = uiErr
                    _uiState.update { state ->
                        val cur = state.mediaTransfers[ticketId]
                        val keepResume = cur != null && cur.bytesTransferred > 0L &&
                            uiErr.reason != FileTransferFailureReason.FILE_EXPIRED_OR_CONSUMED &&
                            uiErr.reason != FileTransferFailureReason.SAFETY_CHECK_FAILED
                        state.copy(
                            downloadingTicketIds = state.downloadingTicketIds - ticketId,
                            mediaTransfers = if (keepResume) {
                                state.mediaTransfers + (ticketId to cur.copy(
                                    status = TransferStatus.PAUSED,
                                    retryInSeconds = 0,
                                    canResume = true
                                ))
                            } else {
                                state.mediaTransfers - ticketId
                            },
                            activeFileError = uiErr
                        )
                    }
                }
            } catch (_: CancellationException) {
                val (pFile, _) = ChatFileHelper.resolveDownloadPartFiles(context, ticketId)
                val savedBytes = if (pFile.exists()) SovereignMediaCache.readPlainLength(pFile).coerceAtLeast(0L) else 0L
                _uiState.update { state ->
                    state.copy(
                        downloadingTicketIds = state.downloadingTicketIds - ticketId,
                        mediaTransfers = if (savedBytes > 0L) {
                            state.mediaTransfers + (
                                ticketId to MediaTransferProgress(
                                    transferKey = ticketId,
                                    direction = TransferDirection.DOWNLOAD,
                                    status = TransferStatus.PAUSED,
                                    bytesTransferred = savedBytes.coerceIn(0L, totalSize.coerceAtLeast(savedBytes)),
                                    totalBytes = totalSize,
                                    fileName = displayNames.primaryName,
                                    canResume = true
                                )
                                )
                        } else {
                            state.mediaTransfers - ticketId
                        }
                    )
                }
            } finally {
                activeTransferJobs.remove(ticketId)
            }
        }
        activeTransferJobs[ticketId] = job
    }

    fun showFileOpenErrorIfNeeded(
        context: Context,
        file: File,
        mimeType: String,
        displayFileName: String = file.name,
        blobId: String = file.parentFile?.name.orEmpty()
    ) {
        val cleanBlob = blobId.ifBlank { "media" }
        val state = _uiState.value
        val isProtectedBlob = state.isConfidential ||
            state.messages.any {
                it.isConfidential && SovereignChunkCrypto.decodeDescriptor(it.text)?.blobId == cleanBlob
            } ||
            state.conversationMediaMessages.any {
                it.isConfidential && SovereignChunkCrypto.decodeDescriptor(it.text)?.blobId == cleanBlob
            }
        if (isProtectedBlob) {
            Toast.makeText(
                context,
                "Confidential chat: saving or opening files externally is off.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        viewModelScope.launch {
            val exportFile = try {
                withContext(Dispatchers.IO) {
                    ChatFileHelper.exportTransientFileForIntent(
                        context = context,
                        cachedFile = file,
                        blobOrTicketId = blobId.ifBlank { "media" },
                        displayFileName = displayFileName
                    )
                }
            } catch (t: Throwable) {
                val uiErr = FileTransferErrorMapper.fromThrowable(
                    throwable = t,
                    direction = TransferDirection.DOWNLOAD,
                    fileName = displayFileName,
                    totalBytes = file.length(),
                    mimeType = mimeType
                )
                _uiState.update { it.copy(activeFileError = uiErr) }
                return@launch
            }
            ChatFileHelper.openDecryptedFileChecked(context, exportFile, mimeType).onFailure {
                val uiErr = FileTransferErrorMapper.buildUiError(
                    reason = FileTransferFailureReason.NO_VIEWER_APP,
                    direction = TransferDirection.DOWNLOAD,
                    fileName = displayFileName,
                    totalBytes = exportFile.length(),
                    localFilePath = exportFile.absolutePath,
                    mimeType = mimeType
                )
                _uiState.update { it.copy(activeFileError = uiErr) }
            }
        }
    }

    fun setSafetyNumberModalVisible(visible: Boolean, context: Context? = null) {
        _uiState.update { it.copy(isSafetyNumberModalOpen = visible) }
        if (visible && !_uiState.value.isGroup && context != null) {
            fetchSafetyNumberFromServer(context)
        }
    }

    fun fetchSafetyNumberFromServer(context: Context, targetPeerId: String? = null) {
        if (isUiTestMode(context)) {
            _uiState.update { it.copy(isSafetyNumberLoading = false) }
            return
        }
        val peerId = targetPeerId ?: currentChat?.id ?: _uiState.value.peerId
        if (peerId.isBlank() || _uiState.value.isGroup) return

        viewModelScope.launch {
            _uiState.update { it.copy(isSafetyNumberLoading = true) }
            try {
                // First evaluate prekey bundle against pinned identity + ML-DSA-44 continuity proof
                val trustEval = messageRepository.refreshPeerTrustState(context, peerId)
                refreshTrustAndGossipStatus(context, peerId)

                val result = NetworkModule.execute(context) { api ->
                    api.getSafetyNumber(recipientIdentifier = peerId)
                }
                if (result is NetworkResult.Success) {
                    val resp = result.data
                    val resolvedVerified = trustEval?.isConversationVerified ?: _uiState.value.isSafetyNumberVerified
                    _uiState.update {
                        it.copy(
                            safetyNumber = resp.safetyNumber,
                            qrCodePayload = resp.qrCodePayload,
                            isSafetyNumberVerified = resolvedVerified,
                            isSafetyNumberLoading = false
                        )
                    }
                    // Persist canonical 60-digit safety number while preserving trust-reset verification status
                    try {
                        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                        ConversationDao(db).updateSafetyNumberAndVerification(
                            conversationId = peerId,
                            safetyNumber = resp.safetyNumber,
                            isVerified = resolvedVerified
                        )
                    } catch (_: Exception) {}
                } else {
                    _uiState.update { it.copy(isSafetyNumberLoading = false) }
                }
            } catch (_: Exception) {
                _uiState.update { it.copy(isSafetyNumberLoading = false) }
            }
        }
    }

    private suspend fun refreshTrustAndGossipStatus(context: Context, peerId: String) {
        if (peerId.isBlank()) return
        try {
            val status = messageRepository.getPeerTrustUiStatus(context, peerId)
            _uiState.update { state ->
                state.copy(
                    keyChangeWarning = status.keyChangeWarning,
                    continuityNotice = status.continuityNotice,
                    ktGossipAlert = status.ktGossipAlert,
                    safetyNumber = if (!status.safetyNumber.isNullOrBlank()) status.safetyNumber else state.safetyNumber,
                    isSafetyNumberVerified = status.isVerified
                )
            }
        } catch (_: Exception) {}
    }

    fun dismissContinuityNotice(context: Context) {
        val peerId = currentChat?.id ?: _uiState.value.peerId
        _uiState.update { it.copy(continuityNotice = null) }
        if (peerId.isNotBlank()) {
            viewModelScope.launch {
                try {
                    messageRepository.dismissContinuityNotice(context, peerId)
                } catch (_: Exception) {}
            }
        }
    }

    fun verifySafetyNumber(context: Context? = null, verified: Boolean = true) {
        val peerId = currentChat?.id ?: _uiState.value.peerId
        _uiState.update {
            it.copy(
                isSafetyNumberVerified = verified,
                isSafetyNumberModalOpen = false,
                keyChangeWarning = if (verified) null else it.keyChangeWarning,
                continuityNotice = if (verified) null else it.continuityNotice
            )
        }
        if (context != null && peerId.isNotBlank()) {
            viewModelScope.launch {
                try {
                    messageRepository.setSafetyNumberVerified(context, peerId, verified)
                } catch (_: Exception) {}
            }
        }
    }

    fun verifyWithScannedPayload(context: Context, scannedPayload: String): Boolean {
        val currentPayload = _uiState.value.qrCodePayload
        val peerId = currentChat?.id ?: _uiState.value.peerId

        val isValid = when {
            scannedPayload.isBlank() -> false
            currentPayload.isNotBlank() && (scannedPayload.trim() == currentPayload.trim() || scannedPayload.contains(currentPayload)) -> true
            scannedPayload.contains(peerId, ignoreCase = true) -> true
            scannedPayload.replace(" ", "") == _uiState.value.safetyNumber.replace(" ", "") -> true
            else -> false
        }

        if (isValid) {
            verifySafetyNumber(context, true)
            return true
        }
        return false
    }

    fun setAttachmentSheetVisible(visible: Boolean) {
        _uiState.update { it.copy(isAttachmentSheetOpen = visible) }
    }

    fun setViewOnceUploadEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isViewOnceUploadEnabled = enabled) }
    }

    fun setStrictFlattenPdfEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isStrictFlattenPdfEnabled = enabled) }
    }

    fun openProtectedMediaItem(context: Context, rawDescriptor: String) {
        if (SovereignChunkCrypto.isBurnedViewOnceText(rawDescriptor)) return
        val targetMsg = _uiState.value.messages.firstOrNull { it.text == rawDescriptor }
        val parsed = SovereignChunkCrypto.decodeDescriptor(rawDescriptor) ?: return

        if (SovereignChunkCrypto.isViewOnceSealed(rawDescriptor)) {
            if (targetMsg?.isFromMe == true) return
            if (DisplayPrivacyShield.isExternalOrVirtualDisplayActive(context)) {
                _uiState.update {
                    it.copy(
                        activeFileError = FileTransferErrorMapper.buildUiError(
                            reason = FileTransferFailureReason.SAFETY_CHECK_FAILED,
                            direction = TransferDirection.DOWNLOAD,
                            fileName = "View-once ${SovereignChunkCrypto.viewOnceCategoryLabel(parsed.mimeType)}",
                            totalBytes = parsed.envelope?.sz ?: 0L,
                            transferKey = parsed.blobId,
                            rawDescriptor = rawDescriptor,
                            mimeType = parsed.mimeType
                        ).copy(
                            title = "External Display Blocked",
                            subtitle = "Disconnect screen mirroring to view",
                            calloutMessage = "A screen mirror, HDMI, or virtual display is active. Disconnect it before opening view-once media.",
                            tips = listOf("Turn off casting, HDMI, or screen mirroring and tap Retry.")
                        )
                    )
                }
                return
            }
            openViewOnceInProtectedViewer(context, targetMsg, rawDescriptor, parsed)
            return
        }

        val isPdf = SovereignFileSanitizer.isPdfMimeOrExtension(parsed.mimeType, parsed.fileName)
        if (isPdf) {
            if (targetMsg != null) {
                _uiState.update {
                    it.copy(
                        isMediaLightboxOpen = true,
                        activeSingleViewerMessage = targetMsg,
                        viewOnceLocalFilePath = null
                    )
                }
                downloadMediaToCacheOnly(context, rawDescriptor)
            } else {
                if (isDescriptorProtectedByConfidential(rawDescriptor)) {
                    Toast.makeText(
                        context,
                        "Confidential chat: saving or opening files externally is off.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return
                }
                val displayName = ChatFileHelper.resolveDisplayNames(context, rawDescriptor, isFromMe = false).primaryName
                downloadAndOpenMedia(context, rawDescriptor) { file, mime ->
                    showFileOpenErrorIfNeeded(context, file, mime, displayName)
                }
            }
            return
        }

        if (parsed.mimeType.contains("image", ignoreCase = true) || parsed.mimeType.contains("video", ignoreCase = true)) {
            openMediaLightboxByDescriptor(rawDescriptor)
            downloadMediaToCacheOnly(context, rawDescriptor)
        } else {
            if (isDescriptorProtectedByConfidential(rawDescriptor)) {
                Toast.makeText(
                    context,
                    "Confidential chat: saving or opening files externally is off.",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }
            val displayName = ChatFileHelper.resolveDisplayNames(context, rawDescriptor, isFromMe = false).primaryName
            downloadAndOpenMedia(context, rawDescriptor) { file, mime ->
                showFileOpenErrorIfNeeded(context, file, mime, displayName)
            }
        }
    }

    private fun openViewOnceInProtectedViewer(
        context: Context,
        targetMsg: ChatMessage?,
        rawDescriptor: String,
        parsed: app.platform.client.core.network.api.ParsedMediaDescriptor
    ) {
        val msg = targetMsg ?: return
        val ticketId = parsed.blobId
        val labelName = "View-once ${SovereignChunkCrypto.viewOnceCategoryLabel(parsed.mimeType)}"
        val totalSize = parsed.envelope?.sz ?: 0L

        if (isUiTestMode(context) || ticketId.startsWith("demo_")) {
            _uiState.update {
                it.copy(
                    isMediaLightboxOpen = true,
                    activeSingleViewerMessage = msg,
                    viewOnceLocalFilePath = null
                )
            }
            return
        }

        val ephemFile = try {
            ChatFileHelper.resolveViewOnceEphemeralFile(context, ticketId, parsed.fileName)
        } catch (se: SecurityException) {
            _uiState.update {
                it.copy(
                    activeFileError = FileTransferErrorMapper.fromThrowable(
                        throwable = se,
                        direction = TransferDirection.DOWNLOAD,
                        fileName = labelName,
                        totalBytes = totalSize,
                        transferKey = ticketId,
                        rawDescriptor = rawDescriptor,
                        mimeType = parsed.mimeType
                    )
                )
            }
            return
        }

        if (ephemFile.exists() && ephemFile.length() > 0L) {
            _uiState.update {
                it.copy(
                    isMediaLightboxOpen = true,
                    activeSingleViewerMessage = msg,
                    viewOnceLocalFilePath = ephemFile.absolutePath
                )
            }
            return
        }

        if (_uiState.value.downloadingTicketIds.contains(ticketId)) return
        if (!FileTransferRateLimiter.tryAcquireActionTap("dl:$ticketId")) return

        val dlCooldown = FileTransferRateLimiter.maxCooldownSeconds("global_file", "status:$ticketId")
        if (dlCooldown > 0) {
            val current = _uiState.value.mediaTransfers[ticketId]
            _uiState.update {
                it.copy(
                    activeFileError = FileTransferErrorMapper.buildUiError(
                        reason = FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                        direction = TransferDirection.DOWNLOAD,
                        fileName = labelName,
                        transferredBytes = current?.bytesTransferred ?: 0L,
                        totalBytes = totalSize,
                        transferKey = ticketId,
                        rawDescriptor = rawDescriptor,
                        mimeType = parsed.mimeType,
                        retryAfterSeconds = dlCooldown
                    )
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                isMediaLightboxOpen = true,
                activeSingleViewerMessage = msg,
                viewOnceLocalFilePath = null,
                downloadingTicketIds = it.downloadingTicketIds + ticketId
            )
        }
        updateTransferProgress(
            MediaTransferProgress(
                transferKey = ticketId,
                direction = TransferDirection.DOWNLOAD,
                status = TransferStatus.ACTIVE,
                bytesTransferred = 0L,
                totalBytes = totalSize,
                fileName = labelName,
                canResume = true
            )
        )

        val job = viewModelScope.launch {
            try {
                val res = messageRepository.downloadAndDecryptToFileChecked(
                    context = context,
                    rawDescriptor = rawDescriptor,
                    targetFile = ephemFile,
                    onProgress = { progress ->
                        updateTransferProgress(progress.copy(fileName = labelName))
                    },
                    expectedSenderAccountId = resolveExpectedMediaSender(context, rawDescriptor)
                )
                res.onSuccess { downloaded ->
                    lastTransferErrors.remove(ticketId)
                    if (DisplayPrivacyShield.isExternalOrVirtualDisplayActive(context)) {
                        ChatFileHelper.purgeViewOnceEphemeralForBlob(context, ticketId)
                        _uiState.update {
                            it.copy(
                                isMediaLightboxOpen = false,
                                activeSingleViewerMessage = null,
                                viewOnceLocalFilePath = null,
                                downloadingTicketIds = it.downloadingTicketIds - ticketId
                            )
                        }
                        return@onSuccess
                    }
                    _uiState.update {
                        it.copy(
                            downloadingTicketIds = it.downloadingTicketIds - ticketId,
                            viewOnceLocalFilePath = downloaded.absolutePath
                        )
                    }
                }.onFailure { err ->
                    val current = _uiState.value.mediaTransfers[ticketId]
                    val uiErr = FileTransferErrorMapper.fromThrowable(
                        throwable = err,
                        direction = TransferDirection.DOWNLOAD,
                        fileName = labelName,
                        transferredBytes = current?.bytesTransferred ?: 0L,
                        totalBytes = totalSize,
                        transferKey = ticketId,
                        rawDescriptor = rawDescriptor,
                        mimeType = parsed.mimeType
                    )
                    lastTransferErrors[ticketId] = uiErr
                    _uiState.update { state ->
                        state.copy(
                            isMediaLightboxOpen = false,
                            activeSingleViewerMessage = null,
                            viewOnceLocalFilePath = null,
                            downloadingTicketIds = state.downloadingTicketIds - ticketId,
                            activeFileError = uiErr
                        )
                    }
                }
            } catch (_: CancellationException) {
                ChatFileHelper.purgeViewOnceEphemeralForBlob(context, ticketId)
                _uiState.update {
                    it.copy(
                        isMediaLightboxOpen = false,
                        activeSingleViewerMessage = null,
                        viewOnceLocalFilePath = null,
                        downloadingTicketIds = it.downloadingTicketIds - ticketId
                    )
                }
            } finally {
                activeTransferJobs.remove(ticketId)
            }
        }
        activeTransferJobs[ticketId] = job
    }

    fun onViewOnceContentReady(context: Context, message: ChatMessage) {
        if (!SovereignChunkCrypto.isViewOnceSealed(message.text)) return
        val peerId = currentChat?.id ?: _uiState.value.peerId
        if (isUiTestMode(context)) {
            val parsed = SovereignChunkCrypto.decodeDescriptor(message.text)
            val redacted = SovereignChunkCrypto.encodeViewOnceBurned(
                parsed?.mimeType ?: "application/octet-stream",
                parsed?.blobId ?: "demo_burn"
            )
            _uiState.update { state ->
                val updated = state.messages.map { m ->
                    if (m.id == message.id) m.copy(text = redacted, messageType = "VIEW_ONCE_BURNED") else m
                }
                if (peerId.isNotBlank()) demoThreads[peerId] = updated
                state.copy(messages = updated)
            }
            return
        }
        viewModelScope.launch {
            val redacted = messageRepository.markViewOnceOpenedAndBurn(context, message.id, message.text)
            _uiState.update { state ->
                val updated = state.messages.map { m ->
                    if (m.id == message.id) m.copy(text = redacted, messageType = "VIEW_ONCE_BURNED") else m
                }
                state.copy(messages = updated)
            }
        }
    }

    fun updateGroupAdmins(newAdmins: Set<String>, context: Context? = null) {
        val groupId = _uiState.value.peerId
        _uiState.update { state ->
            val updated = state.groupMembers.map { member ->
                if (member.role == GroupRole.OWNER) {
                    member
                } else if (newAdmins.contains(member.id)) {
                    member.copy(role = GroupRole.ADMIN)
                } else {
                    member.copy(role = GroupRole.MEMBER)
                }
            }
            state.copy(groupMembers = updated)
        }
        if (context != null && groupId.isNotBlank() && !isUiTestMode(context)) {
            viewModelScope.launch {
                try {
                    messageRepository.updateGroupAdmins(context, groupId, newAdmins)
                } catch (_: Exception) {}
            }
        }
    }

    fun updateGroupPolicies(newPolicies: GroupPolicyRecord, context: Context? = null) {
        val groupId = _uiState.value.peerId
        val previousConfidential = _uiState.value.isConfidential
        if (groupId.isNotBlank()) demoGroupPolicies[groupId] = newPolicies
        _uiState.update { it.copy(groupPolicies = newPolicies) }
        if (context != null && newPolicies.isConfidential != previousConfidential) {
            setConfidentialMode(context, newPolicies.isConfidential)
        }
        if (context != null && groupId.isNotBlank() && !isUiTestMode(context)) {
            viewModelScope.launch {
                try {
                    messageRepository.updateGroupPolicies(context, groupId, newPolicies)
                } catch (_: Exception) {}
            }
        }
    }

    fun updateGroupMembers(updatedMembers: List<GroupMemberItem>) {
        _uiState.update { it.copy(groupMembers = updatedMembers) }
    }

    fun loadEligibleGroupAddCandidates(context: Context) {
        val groupId = _uiState.value.peerId
        if (groupId.isBlank() || !_uiState.value.isGroup) return

        viewModelScope.launch {
            val candidates = withContext(Dispatchers.IO) {
                val myAccountId = SessionManager.getInstance(context).getAccountId()?.trim().orEmpty()
                val existingIds = _uiState.value.groupMembers.map { it.id.trim().lowercase() }.toMutableSet()
                val existingHandles = _uiState.value.groupMembers
                    .mapNotNull { it.username.trim().removePrefix("@").lowercase().takeIf { h -> h.isNotBlank() } }
                    .toMutableSet()

                if (isUiTestMode(context)) {
                    val pool = DemoTestChatData.demoChats
                        .filter { !it.isGroup }
                        .map { chat ->
                            GroupMemberItem(
                                id = chat.id,
                                name = chat.name,
                                username = chat.username,
                                role = GroupRole.MEMBER,
                                initials = chat.initials.ifBlank { chat.name.take(2).uppercase() }
                            )
                        }
                    return@withContext pool.filter { candidate ->
                        val cid = candidate.id.trim().lowercase()
                        val ch = candidate.username.trim().removePrefix("@").lowercase()
                        cid != "self" && !cid.equals(myAccountId, ignoreCase = true) &&
                            !existingIds.contains(cid) && !existingHandles.contains(ch)
                    }
                }

                val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                GroupMemberDao(db).getMembersForGroup(groupId).forEach { m ->
                    existingIds.add(m.accountId.trim().lowercase())
                    val handle = m.username.trim().removePrefix("@").lowercase()
                    if (handle.isNotBlank()) existingHandles.add(handle)
                }

                val merged = LinkedHashMap<String, GroupMemberItem>()
                ConversationDao(db).getAllConversations()
                    .filter {
                        !it.conversationId.startsWith("group_") &&
                            !it.peerAccountId.startsWith("group_") &&
                            !it.peerAccountId.startsWith("peer_", ignoreCase = true) &&
                            it.peerAccountId.isNotBlank()
                    }
                    .forEach { conv ->
                        val cid = conv.peerAccountId.trim()
                        val handle = conv.peerUsername.trim().let { h ->
                            when {
                                h.startsWith("@") -> h
                                h.isNotBlank() -> "@$h"
                                else -> "@${cid.lowercase()}"
                            }
                        }
                        val normId = cid.lowercase()
                        val normHandle = handle.removePrefix("@").lowercase()
                        if (normId != "self" &&
                            !normId.equals(myAccountId, ignoreCase = true) &&
                            !existingIds.contains(normId) &&
                            !existingHandles.contains(normHandle)
                        ) {
                            merged.putIfAbsent(
                                normId,
                                GroupMemberItem(
                                    id = cid,
                                    name = conv.peerDisplayName.ifBlank { handle.removePrefix("@") },
                                    username = handle,
                                    role = GroupRole.MEMBER,
                                    initials = conv.peerDisplayName.take(2).uppercase().ifBlank { cid.take(2).uppercase() }
                                )
                            )
                        }
                    }

                ContactRepository().getLocalContacts(context).forEach { contact ->
                    val cid = contact.accountId.trim()
                    if (cid.isBlank()) return@forEach
                    val cleanHandle = contact.sovereignId.substringBefore(" • ").trim().let { h ->
                        when {
                            h.startsWith("@") -> h
                            h.isNotBlank() -> "@$h"
                            else -> "@${cid.lowercase()}"
                        }
                    }
                    val normId = cid.lowercase()
                    val normHandle = cleanHandle.removePrefix("@").lowercase()
                    if (normId != "self" &&
                        !normId.equals(myAccountId, ignoreCase = true) &&
                        !existingIds.contains(normId) &&
                        !existingHandles.contains(normHandle) &&
                        merged.values.none { it.username.removePrefix("@").equals(normHandle, ignoreCase = true) }
                    ) {
                        merged.putIfAbsent(
                            normId,
                            GroupMemberItem(
                                id = cid,
                                name = contact.name,
                                username = cleanHandle,
                                role = GroupRole.MEMBER,
                                initials = contact.name.take(2).uppercase().ifBlank { cid.take(2).uppercase() }
                            )
                        )
                    }
                }

                merged.values.sortedBy { it.name.lowercase() }
            }
            _uiState.update { it.copy(eligibleGroupAddCandidates = candidates) }
        }
    }

    fun addGroupMembers(context: Context, selectedMembers: List<GroupMemberItem>) {
        val groupId = _uiState.value.peerId
        if (groupId.isBlank() || !_uiState.value.isGroup || selectedMembers.isEmpty()) return

        if (isUiTestMode(context)) {
            val existingIds = _uiState.value.groupMembers.map { it.id.lowercase() }.toSet()
            val added = selectedMembers.filterNot { existingIds.contains(it.id.lowercase()) }
                .map { it.copy(role = GroupRole.MEMBER) }
            if (added.isNotEmpty()) {
                val updated = _uiState.value.groupMembers + added
                _uiState.update {
                    it.copy(
                        groupMembers = updated,
                        statusSubtitle = "${updated.size.coerceAtLeast(1)} member${if (updated.size == 1) "" else "s"}"
                    )
                }
                Toast.makeText(context, "Added ${added.size} member${if (added.size == 1) "" else "s"}", Toast.LENGTH_SHORT).show()
            }
            return
        }

        viewModelScope.launch {
            val res = messageRepository.addMembersToGroupSquad(
                context = context,
                groupId = groupId,
                newMembers = selectedMembers
            )
            res.onSuccess { updatedRoster ->
                val updatedMessages = runCatching {
                    messageRepository.getMessages(context, groupId)
                }.getOrNull()
                _uiState.update { state ->
                    state.copy(
                        groupMembers = updatedRoster,
                        statusSubtitle = "${updatedRoster.size.coerceAtLeast(1)} member${if (updatedRoster.size == 1) "" else "s"}",
                        messages = updatedMessages ?: state.messages
                    )
                }
                Toast.makeText(
                    context,
                    "Added ${selectedMembers.size} member${if (selectedMembers.size == 1) "" else "s"}",
                    Toast.LENGTH_SHORT
                ).show()
            }.onFailure { err ->
                Toast.makeText(
                    context,
                    err.message ?: "Unable to add members to group.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    fun leaveGroup(context: Context, onLeft: () -> Unit) {
        val groupId = _uiState.value.peerId
        if (groupId.isBlank() || !_uiState.value.isGroup || isUiTestMode(context)) {
            stopAudioPlayback()
            cancelVoiceRecording()
            onLeft()
            return
        }
        viewModelScope.launch {
            try {
                messageRepository.leaveGroupWithEpochRotation(context, groupId)
            } finally {
                stopAudioPlayback()
                cancelVoiceRecording()
                onLeft()
            }
        }
    }

    fun uploadGroupAvatar(context: Context, cleanImageBytes: ByteArray, rotateDays: Int = 0) {
        val groupId = _uiState.value.peerId
        if (groupId.isBlank() || !_uiState.value.isGroup) return
        val bytesCopy = cleanImageBytes.copyOf()
        val cooldown = FileTransferRateLimiter.remainingCooldownSeconds("avatar_upload")
        if (cooldown > 0) {
            SecureZeroizer.wipe(bytesCopy)
            _uiState.update {
                it.copy(
                    activeFileError = FileTransferErrorMapper.formatAvatarRateLimitError(
                        retryAfterSeconds = cooldown,
                        direction = TransferDirection.UPLOAD,
                        fileLabel = "Group icon"
                    )
                )
            }
            return
        }
        if (!FileTransferRateLimiter.tryAcquireActionTap("avatar_upload")) {
            SecureZeroizer.wipe(bytesCopy)
            return
        }
        viewModelScope.launch {
            try {
                if (isUiTestMode(context)) {
                    val file = ChatFileHelper.persistVerifiedAvatarToCache(context, "group_$groupId", bytesCopy)
                    _uiState.update { it.copy(peerAvatarUrl = file?.absolutePath) }
                    return@launch
                }
                val res = AvatarSyncManager.uploadAndBroadcastGroupAvatar(
                    context = context,
                    groupId = groupId,
                    cleanImageBytes = bytesCopy,
                    rotateDays = rotateDays
                )
                res.onSuccess { updatedGroup ->
                    _uiState.update { it.copy(peerAvatarUrl = updatedGroup.groupAvatarUri) }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            activeFileError = FileTransferErrorMapper.fromAvatarThrowable(
                                throwable = err,
                                direction = TransferDirection.UPLOAD,
                                fileLabel = "Group icon"
                            )
                        )
                    }
                }
            } finally {
                SecureZeroizer.wipe(bytesCopy)
            }
        }
    }

    fun removeGroupAvatar(context: Context) {
        val groupId = _uiState.value.peerId
        if (groupId.isBlank() || !_uiState.value.isGroup) return
        viewModelScope.launch {
            if (isUiTestMode(context)) {
                _uiState.update { it.copy(peerAvatarUrl = null) }
                return@launch
            }
            val res = AvatarSyncManager.removeGroupAvatar(context, groupId)
            res.onSuccess {
                _uiState.update { it.copy(peerAvatarUrl = null) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        activeFileError = FileTransferErrorMapper.fromAvatarThrowable(
                            throwable = err,
                            direction = TransferDirection.UPLOAD,
                            fileLabel = "Group icon removal"
                        )
                    )
                }
            }
        }
    }

    fun removeGroupMember(context: Context, targetAccountId: String, rotateGroupIcon: Boolean = true) {
        val groupId = _uiState.value.peerId
        if (groupId.isBlank() || !_uiState.value.isGroup || targetAccountId.isBlank()) return
        _uiState.update { state ->
            val updated = state.groupMembers.filterNot { it.id == targetAccountId }
            state.copy(
                groupMembers = updated,
                statusSubtitle = "${updated.size.coerceAtLeast(1)} member${if (updated.size == 1) "" else "s"}"
            )
        }
        if (isUiTestMode(context)) return
        viewModelScope.launch {
            val res = messageRepository.removeGroupMemberWithEpochRotation(
                context = context,
                groupId = groupId,
                targetAccountId = targetAccountId,
                rotateGroupIcon = rotateGroupIcon
            )
            res.onSuccess {
                val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
                val updatedGroup = GroupDao(db).getGroup(groupId)
                val refreshedMembers = messageRepository.getGroupMembers(context, groupId)
                _uiState.update { state ->
                    state.copy(
                        groupMembers = if (refreshedMembers.isNotEmpty()) refreshedMembers else state.groupMembers,
                        peerAvatarUrl = updatedGroup?.groupAvatarUri ?: state.peerAvatarUrl
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        activeFileError = FileTransferErrorMapper.fromAvatarThrowable(
                            throwable = err,
                            direction = TransferDirection.UPLOAD,
                            fileLabel = "Member removal & icon rotation"
                        )
                    )
                }
            }
        }
    }

    fun showAvatarScrubError(message: String, fileLabel: String = "Group icon") {
        _uiState.update {
            it.copy(
                activeFileError = FileTransferErrorMapper.fromAvatarThrowable(
                    throwable = IllegalArgumentException(message),
                    direction = TransferDirection.UPLOAD,
                    fileLabel = fileLabel
                )
            )
        }
    }

    fun toggleThreeDotMenu(isOpen: Boolean? = null) {
        _uiState.update { it.copy(isThreeDotMenuOpen = isOpen ?: !it.isThreeDotMenuOpen) }
    }

    fun openSearch() {
        _uiState.update {
            it.copy(
                isSearchActive = true,
                isThreeDotMenuOpen = false,
                searchQuery = "",
                searchMatchIndex = 0
            )
        }
    }

    fun closeSearch() {
        _uiState.update {
            it.copy(
                isSearchActive = false,
                searchQuery = "",
                searchMatchIndex = 0,
                focusedMessageId = null
            )
        }
    }

    private fun searchablePlainText(rawText: String): String {
        return if (PollWireCodec.isPollMessage(rawText)) {
            PollWireCodec.copyableText(rawText)
        } else {
            LithoqRichTextCodec.plainText(rawText)
        }
    }

    fun updateSearchQuery(query: String) {
        val matches = if (query.isBlank()) {
            emptyList()
        } else {
            _uiState.value.messages.filter {
                searchablePlainText(it.text).contains(query, ignoreCase = true)
            }
        }
        val firstMatchId = matches.firstOrNull()?.id
        _uiState.update {
            it.copy(
                searchQuery = query,
                searchMatchIndex = 0,
                focusedMessageId = firstMatchId
            )
        }
    }

    fun nextSearchMatch() {
        val query = _uiState.value.searchQuery
        if (query.isBlank()) return
        val matches = _uiState.value.messages.filter {
            searchablePlainText(it.text).contains(query, ignoreCase = true)
        }
        if (matches.isEmpty()) return

        val nextIndex = (_uiState.value.searchMatchIndex + 1) % matches.size
        _uiState.update {
            it.copy(
                searchMatchIndex = nextIndex,
                focusedMessageId = matches[nextIndex].id
            )
        }
    }

    fun previousSearchMatch() {
        val query = _uiState.value.searchQuery
        if (query.isBlank()) return
        val matches = _uiState.value.messages.filter {
            searchablePlainText(it.text).contains(query, ignoreCase = true)
        }
        if (matches.isEmpty()) return

        val prevIndex = (_uiState.value.searchMatchIndex - 1 + matches.size) % matches.size
        _uiState.update {
            it.copy(
                searchMatchIndex = prevIndex,
                focusedMessageId = matches[prevIndex].id
            )
        }
    }

    fun openStarredMessages(context: Context) {
        val peerId = currentChat?.id ?: _uiState.value.peerId
        _uiState.update { it.copy(isThreeDotMenuOpen = false, isStarredMessagesOpen = true) }
        if (isUiTestMode(context)) {
            _uiState.update { state ->
                state.copy(starredMessages = state.messages.filter { it.isStarred })
            }
            return
        }
        viewModelScope.launch {
            try {
                val starred = messageRepository.getStarredMessages(context, peerId)
                _uiState.update { it.copy(starredMessages = starred) }
            } catch (_: Exception) {}
        }
    }

    fun closeStarredMessages() {
        _uiState.update { it.copy(isStarredMessagesOpen = false) }
    }

    fun unstarMessage(context: Context, message: ChatMessage) {
        val peerId = currentChat?.id ?: _uiState.value.peerId
        if (isUiTestMode(context)) {
            _uiState.update { state ->
                val updatedMessages = state.messages.map {
                    if (it.id == message.id) it.copy(isStarred = false) else it
                }
                if (peerId.isNotBlank()) demoThreads[peerId] = updatedMessages
                val updatedStarred = state.starredMessages.filter { it.id != message.id }
                state.copy(messages = updatedMessages, starredMessages = updatedStarred)
            }
            return
        }
        viewModelScope.launch {
            try {
                messageRepository.toggleStarMessage(context, message.id, false)
                _uiState.update { state ->
                    val updatedMessages = state.messages.map {
                        if (it.id == message.id) it.copy(isStarred = false) else it
                    }
                    val updatedStarred = state.starredMessages.filter { it.id != message.id }
                    state.copy(messages = updatedMessages, starredMessages = updatedStarred)
                }
            } catch (_: Exception) {}
        }
    }

    fun jumpToMessageFromStarred(message: ChatMessage) {
        _uiState.update {
            it.copy(
                isStarredMessagesOpen = false,
                focusedMessageId = message.id
            )
        }
    }

    fun jumpToMessageById(messageId: String) {
        val cleanId = messageId.trim()
        if (cleanId.isBlank()) return
        _uiState.update {
            it.copy(
                isStarredMessagesOpen = false,
                isContactInfoOpen = false,
                isSavedRemindersOpen = false,
                focusedMessageId = cleanId
            )
        }
    }

    fun clearFocusedMessage() {
        _uiState.update { it.copy(focusedMessageId = null) }
    }

    fun setContactInfoVisible(visible: Boolean) {
        _uiState.update { it.copy(isContactInfoOpen = visible) }
    }

    fun setConfidentialInfoVisible(visible: Boolean) {
        _uiState.update { it.copy(isConfidentialInfoOpen = visible) }
    }

    fun copyMessageIfAllowed(context: Context, message: ChatMessage) {
        if (SovereignChunkCrypto.isViewOnceDescriptor(message.text)) {
            closeMessageActions()
            return
        }
        if (ConfidentialChatPolicy.isProtected(_uiState.value.isConfidential, message.isConfidential)) {
            closeMessageActions()
            Toast.makeText(
                context,
                "Confidential chat: copying messages is off.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val copyText = if (PollWireCodec.isPollMessage(message.text)) {
            PollWireCodec.copyableText(message.text)
        } else {
            LithoqRichTextCodec.plainText(message.text)
        }
        app.platform.client.ui.screens.chat.settings.MessageFunctions.copyMessageText(
            context,
            copyText
        )
    }

    private fun isDescriptorProtectedByConfidential(rawDescriptor: String): Boolean {
        val state = _uiState.value
        if (state.isConfidential) return true
        return state.messages.any { it.text == rawDescriptor && it.isConfidential } ||
            state.conversationMediaMessages.any { it.text == rawDescriptor && it.isConfidential } ||
            state.starredMessages.any { it.text == rawDescriptor && it.isConfidential }
    }

    fun setConfidentialMode(context: Context, enabled: Boolean) {
        val stateSnapshot = _uiState.value
        val peerId = currentChat?.id ?: stateSnapshot.peerId
        if (peerId.isBlank()) return
        if (stateSnapshot.isGroup) {
            val myAccountId = SessionManager.getInstance(context).getAccountId().orEmpty()
            val myMember = stateSnapshot.groupMembers.firstOrNull {
                (myAccountId.isNotBlank() && it.id == myAccountId) || it.id == "self"
            }
            val isGroupAdmin = myMember == null ||
                myMember.role == GroupRole.OWNER ||
                myMember.role == GroupRole.ADMIN
            if (!isGroupAdmin) {
                Toast.makeText(
                    context,
                    "Only group admins can change Confidential chat.",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }
        }
        if (stateSnapshot.isConfidential == enabled) return

        val now = System.currentTimeMillis()
        val timeLabel = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(now))
        val noticeMsg = ChatMessage(
            id = "conf_sys_${UUID.randomUUID()}",
            text = ConfidentialChatPolicy.formatSystemNotice(isEnabled = enabled, isFromSelf = true),
            senderName = "System",
            isFromMe = false,
            timestamp = timeLabel,
            timestampMillis = now,
            isEncrypted = true,
            messageType = "SYSTEM"
        )

        currentChat = currentChat?.copy(isConfidential = enabled)
        _uiState.update { state ->
            val updatedMessages = if (isUiTestMode(context)) state.messages + noticeMsg else state.messages
            state.copy(
                isConfidential = enabled,
                groupPolicies = if (state.isGroup) state.groupPolicies.copy(isConfidential = enabled) else state.groupPolicies,
                messages = updatedMessages
            )
        }

        if (isUiTestMode(context)) {
            demoConfidentialChats[peerId] = enabled
            demoThreads[peerId] = _uiState.value.messages
            return
        }

        viewModelScope.launch {
            try {
                messageRepository.updateConfidentialMode(context, peerId, enabled)
                val refreshed = messageRepository.getMessages(context, peerId)
                _uiState.update { state ->
                    val hasPersistedNotice = refreshed.any {
                        it.messageType == "SYSTEM" &&
                            it.text.contains("Confidential chat", ignoreCase = true) &&
                            kotlin.math.abs(it.timestampMillis - now) < 15_000L
                    }
                    val finalMessages = when {
                        refreshed.isEmpty() -> state.messages + noticeMsg
                        hasPersistedNotice -> refreshed
                        else -> refreshed + noticeMsg
                    }
                    state.copy(messages = finalMessages)
                }
            } catch (_: Exception) {
                _uiState.update { state ->
                    state.copy(messages = state.messages + noticeMsg)
                }
            }
        }
    }

    fun toggleBlockUser(context: Context) {
        val peerId = currentChat?.id ?: _uiState.value.peerId
        if (peerId.isBlank()) return
        val currentlyBlocked = _uiState.value.isBlocked
        val peerName = _uiState.value.peerName
        val peerUsername = _uiState.value.peerUsername
        val hideAvatars = DuressSecurityManager.isDuressModeActive(context)
        if (isUiTestMode(context)) {
            if (currentlyBlocked) demoBlockedPeers.remove(peerId) else demoBlockedPeers.add(peerId)
            val nowBlocked = !currentlyBlocked
            currentChat = currentChat?.copy(isBlocked = nowBlocked)
            _uiState.update {
                it.copy(
                    isBlocked = nowBlocked,
                    blockedGroupIdentifiers = normalizedDemoBlockedSet(),
                    peerAvatarUrl = if (nowBlocked || hideAvatars) null else currentChat?.avatarUrl
                )
            }
            return
        }
        viewModelScope.launch {
            try {
                if (currentlyBlocked) {
                    val ok = messageRepository.unblockUser(context, peerId, peerUsername)
                    if (ok) {
                        currentChat = currentChat?.copy(isBlocked = false)
                        _uiState.update {
                            it.copy(
                                isBlocked = false,
                                peerAvatarUrl = if (hideAvatars) null else currentChat?.avatarUrl
                            )
                        }
                        refreshBlockedGroupState(context)
                    }
                } else {
                    val ok = messageRepository.blockUser(context, peerId, peerName, peerUsername)
                    if (ok) {
                        currentChat = currentChat?.copy(isBlocked = true)
                        _uiState.update {
                            it.copy(
                                isBlocked = true,
                                peerAvatarUrl = null
                            )
                        }
                        refreshBlockedGroupState(context)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun refreshBlockedGroupState(context: Context) {
        val convId = currentChat?.id ?: _uiState.value.peerId
        val mode = BlockedGroupPolicyManager.getMode(context)
        if (isUiTestMode(context)) {
            _uiState.update {
                it.copy(
                    blockedGroupIdentifiers = normalizedDemoBlockedSet(),
                    blockedGroupMode = mode
                )
            }
            return
        }
        viewModelScope.launch {
            try {
                val blockedIds = messageRepository.getBlockedIdentifiersSet(context)
                val refreshedMessages = if (convId.isNotBlank()) {
                    messageRepository.getMessages(context, convId)
                } else null
                val refreshedPinned = if (convId.isNotBlank()) {
                    messageRepository.getPinnedMessage(context, convId)
                } else null
                val refreshedMedia = if (convId.isNotBlank()) {
                    messageRepository.getMediaMessages(context, convId)
                } else null
                _uiState.update { state ->
                    state.copy(
                        blockedGroupIdentifiers = blockedIds,
                        blockedGroupMode = mode,
                        messages = refreshedMessages ?: state.messages,
                        pinnedMessage = if (convId.isNotBlank()) refreshedPinned else state.pinnedMessage,
                        conversationMediaMessages = refreshedMedia ?: state.conversationMediaMessages
                    )
                }
            } catch (_: Exception) {}
        }
    }

    fun syncBlockStateFromProfile(peerId: String, nowBlocked: Boolean, context: Context? = null) {
        val currentPeerId = currentChat?.id ?: _uiState.value.peerId
        val hideAvatars = context != null && DuressSecurityManager.isDuressModeActive(context)
        if (nowBlocked) {
            demoBlockedPeers.add(peerId)
        } else {
            demoBlockedPeers.remove(peerId)
        }

        // Optimistically update group block identifier set even when blocking a member inside a shared group
        val matchingMember = _uiState.value.groupMembers.firstOrNull {
            it.id.equals(peerId, ignoreCase = true) ||
                it.username.removePrefix("@").equals(peerId.removePrefix("@"), ignoreCase = true)
        }
        val affectedNorms = buildList {
            peerId.trim().removePrefix("@").lowercase().takeIf { it.isNotBlank() }?.let { add(it) }
            matchingMember?.id?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { add(it) }
            matchingMember?.username?.trim()?.removePrefix("@")?.lowercase()?.takeIf { it.isNotBlank() }?.let { add(it) }
        }

        if (currentPeerId == peerId) {
            currentChat = currentChat?.copy(isBlocked = nowBlocked)
            _uiState.update { state ->
                val nextIds = if (nowBlocked) {
                    state.blockedGroupIdentifiers + affectedNorms
                } else {
                    state.blockedGroupIdentifiers - affectedNorms.toSet()
                }
                state.copy(
                    isBlocked = nowBlocked,
                    peerAvatarUrl = if (nowBlocked || hideAvatars) null else currentChat?.avatarUrl,
                    blockedGroupIdentifiers = nextIds
                )
            }
        } else {
            _uiState.update { state ->
                val nextIds = if (nowBlocked) {
                    state.blockedGroupIdentifiers + affectedNorms
                } else {
                    state.blockedGroupIdentifiers - affectedNorms.toSet()
                }
                state.copy(blockedGroupIdentifiers = nextIds)
            }
        }

        if (context != null) {
            refreshBlockedGroupState(context)
        }
    }

    fun setDisappearingModalVisible(visible: Boolean) {
        _uiState.update { it.copy(isDisappearingModalOpen = visible) }
    }

    fun setDisappearingTimer(context: Context, seconds: Long) {
        val conversationId = currentChat?.id ?: _uiState.value.peerId
        if (conversationId.isBlank()) return
        _uiState.update { it.copy(disappearingSeconds = seconds, isDisappearingModalOpen = false) }
        if (isUiTestMode(context)) {
            demoDisappearingTimers[conversationId] = seconds
            val now = System.currentTimeMillis()
            val label = when (seconds) {
                0L -> "You turned off disappearing messages."
                86_400L -> "You set disappearing messages to 24 hours."
                604_800L -> "You set disappearing messages to 7 days."
                else -> "You set disappearing messages to ${seconds / 86_400L} days."
            }
            val sysMsg = ChatMessage(
                id = "demo_timer_${UUID.randomUUID().toString().take(8)}",
                text = label,
                senderName = "System",
                isFromMe = false,
                timestamp = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(now)),
                timestampMillis = now,
                messageType = "SYSTEM"
            )
            _uiState.update { state ->
                val updated = state.messages + sysMsg
                demoThreads[conversationId] = updated
                state.copy(messages = updated)
            }
            return
        }
        viewModelScope.launch {
            try {
                val sysMessage = messageRepository.updateDisappearingTimer(context, conversationId, seconds)
                _uiState.update { state ->
                    state.copy(messages = state.messages + sysMessage)
                }
            } catch (_: Exception) {}
        }
    }

    private fun resolveLiveMediaMessages(): List<ChatMessage> {
        val liveMedia = _uiState.value.messages.filter {
            (it.text.startsWith("[MEDIA:") || it.messageType == "MEDIA") &&
                !SovereignChunkCrypto.isViewOnceDescriptor(it.text)
        }
        val persistedSafe = _uiState.value.conversationMediaMessages.filterNot {
            SovereignChunkCrypto.isViewOnceDescriptor(it.text)
        }
        return liveMedia.ifEmpty { persistedSafe }
    }

    fun openMediaLightbox(index: Int = 0, overrideMediaList: List<ChatMessage>? = null) {
        val mediaList = overrideMediaList?.filterNot {
            SovereignChunkCrypto.isViewOnceDescriptor(it.text)
        }?.takeIf { it.isNotEmpty() } ?: resolveLiveMediaMessages()
        _uiState.update {
            it.copy(
                isMediaLightboxOpen = true,
                lightboxMediaIndex = index.coerceIn(0, (mediaList.size - 1).coerceAtLeast(0)),
                activeSingleViewerMessage = null,
                viewOnceLocalFilePath = null,
                conversationMediaMessages = mediaList
            )
        }
    }

    fun openMediaLightboxByDescriptor(descriptor: String) {
        if (SovereignChunkCrypto.isViewOnceDescriptor(descriptor)) return
        val mediaList = resolveLiveMediaMessages()
        val targetIdx = mediaList.indexOfFirst { it.text == descriptor }.coerceAtLeast(0)
        _uiState.update {
            it.copy(
                isMediaLightboxOpen = true,
                lightboxMediaIndex = targetIdx,
                activeSingleViewerMessage = null,
                viewOnceLocalFilePath = null,
                conversationMediaMessages = mediaList
            )
        }
    }

    fun closeMediaLightbox(context: Context? = null) {
        val singleMsg = _uiState.value.activeSingleViewerMessage
        val viewOncePath = _uiState.value.viewOnceLocalFilePath
        if (context != null) {
            ChatFileHelper.purgeTransientExternalExports(context)
            if (singleMsg != null && SovereignChunkCrypto.isViewOnceDescriptor(singleMsg.text)) {
                val blobId = SovereignChunkCrypto.decodeDescriptor(singleMsg.text)?.blobId
                    ?: SovereignChunkCrypto.parseBurnedViewOnceBlobId(singleMsg.text)
                if (blobId.isNotBlank()) {
                    ChatFileHelper.purgeViewOnceEphemeralForBlob(context, blobId)
                }
            }
            if (!viewOncePath.isNullOrBlank()) {
                ChatFileHelper.wipeAndDeleteFile(File(viewOncePath))
                ChatFileHelper.purgeAllViewOnceEphemeral(context)
            }
        }
        _uiState.update {
            it.copy(
                isMediaLightboxOpen = false,
                activeSingleViewerMessage = null,
                viewOnceLocalFilePath = null
            )
        }
    }

    // =========================================================================
    // Asynchronous E2EE Voice Notes & In-App Sandboxed Audio Playback
    // =========================================================================

    fun startVoiceRecording(context: Context, locked: Boolean = false): Boolean {
        if (_uiState.value.isBlocked) return false
        secureAudioPlayer.stopAndWipe()
        val started = voiceRecorder.start()
        if (started) {
            _uiState.update {
                it.copy(
                    isRecordingVoice = true,
                    isRecordingLocked = locked,
                    recordingDurationMs = 0L,
                    recordingAmplitude = 0f
                )
            }
            ConversationSoundEngine.playVoiceRecordingCue(context, CrystalDropTone.VOICE_START)
        }
        return started
    }

    fun setRecordingLocked(locked: Boolean, context: Context? = null) {
        val state = _uiState.value
        if (state.isRecordingVoice) {
            val newlyLocked = !state.isRecordingLocked && locked
            _uiState.update { it.copy(isRecordingLocked = locked) }
            if (newlyLocked) {
                ConversationSoundEngine.playVoiceRecordingCue(context, CrystalDropTone.VOICE_LOCK)
            }
        }
    }

    fun cancelVoiceRecording(context: Context? = null) {
        val wasRecording = _uiState.value.isRecordingVoice
        voiceRecorder.cancelAndWipe()
        _uiState.update {
            it.copy(
                isRecordingVoice = false,
                isRecordingLocked = false,
                recordingDurationMs = 0L,
                recordingAmplitude = 0f
            )
        }
        if (wasRecording) {
            ConversationSoundEngine.playVoiceRecordingCue(context, CrystalDropTone.VOICE_CANCEL)
        }
    }

    fun stopAndSendVoiceRecording(context: Context) {
        val peerId = currentChat?.id ?: _uiState.value.peerId
        if (!_uiState.value.isRecordingVoice || peerId.isBlank()) {
            cancelVoiceRecording()
            return
        }

        _uiState.update {
            it.copy(
                isRecordingVoice = false,
                isRecordingLocked = false,
                recordingDurationMs = 0L,
                recordingAmplitude = 0f
            )
        }

        viewModelScope.launch {
            val recorded = voiceRecorder.stopAndBuild() ?: run {
                _uiState.update {
                    it.copy(
                        activeFileError = FileTransferErrorMapper.buildUiError(
                            reason = FileTransferFailureReason.EMPTY_OR_UNREADABLE,
                            direction = TransferDirection.UPLOAD,
                            fileName = "Voice note",
                            mimeType = "audio/mp4"
                        )
                    )
                }
                return@launch
            }
            val now = System.currentTimeMillis()
            val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
            val currentTime = timeFormat.format(Date(now))
            val tempId = "temp_${UUID.randomUUID()}"
            val voiceFileName = ChatFileHelper.buildAnonymousFileName("pending", recorded.mimeType, now)

            val optimisticMessage = ChatMessage(
                id = tempId,
                text = "[MEDIA:${recorded.mimeType}:pending:token:key:hash:$voiceFileName]",
                senderName = "Me",
                isFromMe = true,
                timestamp = currentTime,
                timestampMillis = now,
                status = "SENDING",
                isDelivered = false,
                isRead = false,
                isEncrypted = true,
                isConfidential = _uiState.value.isConfidential
            )
            _uiState.update { it.copy(messages = it.messages + optimisticMessage) }
            ConversationSoundEngine.playOutgoingFeedback(context)

            if (isUiTestMode(context)) {
                SecureZeroizer.wipe(recorded.m4aBytes)
                _uiState.update { state ->
                    val updated = state.messages.map { msg ->
                        if (msg.id == tempId) msg.copy(isDelivered = true, isRead = true, status = "READ") else msg
                    }
                    demoThreads[peerId] = updated
                    state.copy(messages = updated)
                }
                return@launch
            }

            try {
                val voicePlainBytesLen = recorded.m4aBytes.size.toLong()
                val stagedFile = withContext(Dispatchers.IO) {
                    ChatFileHelper.stageBytesToUploadFile(context, tempId, recorded.m4aBytes)
                }
                val session = StagedUploadSession(
                    tempId = tempId,
                    peerId = peerId,
                    stagedFile = stagedFile,
                    totalPlainBytes = voicePlainBytesLen,
                    mimeType = recorded.mimeType,
                    fileName = voiceFileName,
                    durationMs = recorded.durationMs,
                    waveformB64Url = recorded.waveformB64Url,
                    isConfidential = optimisticMessage.isConfidential
                )
                resumableUploads[tempId] = session
                launchUploadSession(context, session)
            } catch (t: Throwable) {
                val uiErr = FileTransferErrorMapper.fromThrowable(
                    throwable = t,
                    direction = TransferDirection.UPLOAD,
                    fileName = voiceFileName,
                    mimeType = recorded.mimeType
                )
                removeFailedUploadMessage(tempId)
                _uiState.update { it.copy(activeFileError = uiErr) }
            } finally {
                SecureZeroizer.wipe(recorded.m4aBytes)
            }
        }
    }

    fun toggleAudioPlayback(context: Context, messageId: String, rawDescriptor: String) {
        if (isUiTestMode(context)) {
            if (_uiState.value.playingMessageId == messageId) {
                val nowPlaying = !_uiState.value.isAudioPlaying
                _uiState.update { it.copy(isAudioPlaying = nowPlaying) }
                if (!nowPlaying) demoAudioJob?.cancel() else startDemoAudioTicker(messageId)
                return
            }
            demoAudioJob?.cancel()
            _uiState.update {
                it.copy(
                    playingMessageId = messageId,
                    isAudioPlaying = true,
                    audioPositionMs = 0L,
                    audioDurationMs = 8_000L
                )
            }
            startDemoAudioTicker(messageId)
            return
        }

        if (_uiState.value.playingMessageId == messageId) {
            secureAudioPlayer.togglePauseResume(messageId)
            return
        }

        val parsed = SovereignChunkCrypto.decodeDescriptor(rawDescriptor) ?: return
        val blobId = parsed.blobId
        val fileName = parsed.fileName
        val fallbackDurMs = parsed.envelope?.dur ?: 0L

        val localFile = try {
            ChatFileHelper.resolveExistingMediaCacheFile(context, blobId, fileName)
        } catch (_: SecurityException) {
            return
        }

        if (localFile != null) {
            secureAudioPlayer.playFile(context, messageId, localFile, fallbackDurMs, scopeId = blobId)
            return
        }

        if (_uiState.value.downloadingTicketIds.contains(blobId)) return
        downloadAndOpenMedia(context, rawDescriptor) { downloadedFile, _ ->
            secureAudioPlayer.playFile(context, messageId, downloadedFile, fallbackDurMs, scopeId = blobId)
        }
    }

    private fun startDemoAudioTicker(messageId: String) {
        demoAudioJob?.cancel()
        demoAudioJob = viewModelScope.launch {
            while (isActive) {
                delay(150L)
                val state = _uiState.value
                if (state.playingMessageId != messageId || !state.isAudioPlaying) break
                val step = (150f * state.audioPlaybackSpeed).toLong().coerceAtLeast(100L)
                val nextPos = state.audioPositionMs + step
                if (nextPos >= state.audioDurationMs) {
                    _uiState.update { it.copy(isAudioPlaying = false, audioPositionMs = 0L, playingMessageId = null) }
                    break
                } else {
                    _uiState.update { it.copy(audioPositionMs = nextPos) }
                }
            }
        }
    }

    fun seekAudioPlayback(messageId: String, fraction: Float) {
        if (_uiState.value.playingMessageId == messageId && _uiState.value.audioDurationMs > 0L && demoAudioJob != null) {
            val targetPos = (_uiState.value.audioDurationMs * fraction.coerceIn(0f, 1f)).toLong()
            _uiState.update { it.copy(audioPositionMs = targetPos) }
            return
        }
        secureAudioPlayer.seekToFraction(messageId, fraction)
    }

    fun cycleAudioPlaybackSpeed() {
        if (demoAudioJob != null && _uiState.value.playingMessageId != null) {
            val nextSpeed = when {
                _uiState.value.audioPlaybackSpeed < 1.2f -> 1.5f
                _uiState.value.audioPlaybackSpeed < 1.8f -> 2.0f
                else -> 1.0f
            }
            _uiState.update { it.copy(audioPlaybackSpeed = nextSpeed) }
            return
        }
        secureAudioPlayer.cycleSpeed()
    }

    fun stopAudioPlayback() {
        demoAudioJob?.cancel()
        demoAudioJob = null
        secureAudioPlayer.stopAndWipe()
    }

    override fun onCleared() {
        demoAudioJob?.cancel()
        conversationLoadJob?.cancel()
        realtimeObserverJob?.cancel()
        clearConversationTransfers()
        voiceRecorder.cancelAndWipe()
        secureAudioPlayer.stopAndWipe()
        super.onCleared()
    }

    private fun generateDynamicSafetyNumber(peerId: String): String {
        return try {
            val md = java.security.MessageDigest.getInstance("SHA-512")
            val hash = md.digest(peerId.toByteArray(Charsets.UTF_8))
            val numbers = hash.map { (it.toInt() and 0xFF) % 10 }
            numbers.take(60).joinToString("").chunked(5).take(12).joinToString(" ")
        } catch (_: Exception) {
            "00000 00000 00000 00000 00000 00000 00000 00000 00000 00000 00000 00000"
        }
    }

    // =========================================================================
    // Encrypted On-Device Message Reminders
    // =========================================================================

    fun openReminderForMessage(
        context: Context,
        message: ChatMessage,
        suggestion: ReminderSuggestion? = null
    ) {
        closeMessageActions()
        val nowMs = System.currentTimeMillis()
        if (SovereignChunkCrypto.isViewOnceDescriptor(message.text) ||
            SovereignChunkCrypto.isBurnedViewOnceText(message.text) ||
            message.messageType == "VIEW_ONCE_BURNED"
        ) {
            Toast.makeText(context, "Reminders are disabled for View-Once attachments.", Toast.LENGTH_SHORT).show()
            return
        }
        if (message.expiresAt in 1L..nowMs) {
            Toast.makeText(context, "This disappearing message has already expired.", Toast.LENGTH_SHORT).show()
            return
        }

        val stateSnapshot = _uiState.value
        val conversationId = (currentChat?.id ?: stateSnapshot.peerId).trim()
        if (conversationId.isBlank()) return

        val senderLabel = if (message.isFromMe) {
            "You"
        } else {
            message.senderDisplayName?.takeIf { it.isNotBlank() }
                ?: message.senderName.ifBlank { stateSnapshot.peerName.ifBlank { "Chat" } }
        }
        val snippet = ChatFileHelper.formatMediaSnippet(context, message.text, message.isFromMe)
        val effConf = stateSnapshot.isConfidential || message.isConfidential

        viewModelScope.launch {
            val existing = if (isUiTestMode(context)) {
                demoReminders[message.id]
            } else {
                reminderRepository.getReminderForMessage(context, message.id)
            }?.takeIf { it.isEnabled && (it.expiresAtMs <= 0L || it.expiresAtMs > System.currentTimeMillis()) }

            val suggestedSpec = if (existing == null && suggestion != null) {
                ReminderScheduleSpec(
                    repeatType = ReminderRepeatType.ONCE,
                    onceDayOffset = suggestion.dayOffset,
                    explicitEpochMs = suggestion.triggerAtMs,
                    hour = suggestion.hour,
                    minute = suggestion.minute,
                    expiresAtMs = message.expiresAt
                )
            } else {
                null
            }

            _uiState.update {
                it.copy(
                    reminderSheetTarget = SetReminderSheetTarget(
                        messageId = message.id,
                        conversationId = conversationId,
                        senderLabel = senderLabel,
                        messageSnippet = snippet,
                        expiresAtMs = message.expiresAt,
                        isConfidential = effConf,
                        existingReminder = existing,
                        suggestedSpec = suggestedSpec,
                        suggestedLabel = suggestion?.chipLabel
                    )
                )
            }
        }
    }

    fun dismissReminderSuggestion(messageId: String) {
        if (messageId.isBlank()) return
        _uiState.update { state ->
            state.copy(dismissedReminderSuggestionIds = state.dismissedReminderSuggestionIds + messageId)
        }
    }

    fun dismissReminderSheet() {
        _uiState.update { it.copy(reminderSheetTarget = null) }
    }

    fun saveReminder(
        context: Context,
        target: SetReminderSheetTarget,
        spec: ReminderScheduleSpec
    ) {
        if (isUiTestMode(context)) {
            val nowMs = System.currentTimeMillis()
            when (val res = ReminderRuleCalculator.computeInitialTriggerMs(spec.copy(expiresAtMs = target.expiresAtMs), nowMs)) {
                is ReminderValidationResult.Valid -> {
                    val rec = MessageReminderRecord(
                        reminderId = target.existingReminder?.reminderId ?: UUID.randomUUID().toString(),
                        messageId = target.messageId,
                        conversationId = target.conversationId,
                        repeatType = spec.repeatType.wireValue,
                        intervalHours = spec.intervalHours.coerceIn(1, 72),
                        triggerHour = spec.hour.coerceIn(0, 23),
                        triggerMinute = spec.minute.coerceIn(0, 59),
                        weekdaysMask = spec.weekdaysMask,
                        nextTriggerAtMs = res.nextTriggerAtMs,
                        expiresAtMs = target.expiresAtMs,
                        isConfidential = target.isConfidential,
                        isEnabled = true,
                        createdAtMs = target.existingReminder?.createdAtMs ?: nowMs,
                        updatedAtMs = nowMs
                    )
                    demoReminders[target.messageId] = rec
                    val autoEnabled = PushNotificationCoordinator.ensureNotificationsActiveForReminder(context, nowMs)
                    _uiState.update { state ->
                        state.copy(
                            reminderSheetTarget = null,
                            activeReminderMessageIds = state.activeReminderMessageIds + target.messageId,
                            dismissedReminderSuggestionIds = state.dismissedReminderSuggestionIds + target.messageId,
                            demoSavedReminderItems = buildDemoSavedReminderItems(target.conversationId, state.messages, nowMs)
                        )
                    }
                    val summary = ReminderRuleCalculator.formatScheduleSummary(rec, nowMs)
                    val msg = if (autoEnabled) "Reminder set \u00B7 $summary (Notifications turned on)" else "Reminder set \u00B7 $summary"
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
                is ReminderValidationResult.BlockedByExpiry -> {
                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                }
                is ReminderValidationResult.InvalidRule -> {
                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                }
            }
            return
        }

        viewModelScope.launch {
            when (
                val outcome = reminderRepository.createOrUpdateReminder(
                    context = context,
                    messageId = target.messageId,
                    conversationId = target.conversationId,
                    spec = spec,
                    existingReminderId = target.existingReminder?.reminderId
                )
            ) {
                is SaveReminderOutcome.Saved -> {
                    _uiState.update { state ->
                        state.copy(
                            reminderSheetTarget = null,
                            activeReminderMessageIds = state.activeReminderMessageIds + target.messageId,
                            dismissedReminderSuggestionIds = state.dismissedReminderSuggestionIds + target.messageId
                        )
                    }
                    val summary = ReminderRuleCalculator.formatScheduleSummary(outcome.record)
                    val toastText = if (outcome.autoEnabledNotifications) {
                        "Reminder set \u00B7 $summary (Notifications turned on)"
                    } else {
                        "Reminder set \u00B7 $summary"
                    }
                    Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
                }

                is SaveReminderOutcome.Rejected -> {
                    Toast.makeText(context, outcome.reason, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun removeReminderFromSheet(
        context: Context,
        target: SetReminderSheetTarget
    ) {
        val remId = target.existingReminder?.reminderId
        if (isUiTestMode(context)) {
            demoReminders.remove(target.messageId)
            _uiState.update { state ->
                state.copy(
                    reminderSheetTarget = null,
                    activeReminderMessageIds = state.activeReminderMessageIds - target.messageId,
                    demoSavedReminderItems = buildDemoSavedReminderItems(
                        target.conversationId,
                        state.messages,
                        System.currentTimeMillis()
                    )
                )
            }
            Toast.makeText(context, "Reminder removed", Toast.LENGTH_SHORT).show()
            return
        }
        viewModelScope.launch {
            if (!remId.isNullOrBlank()) {
                reminderRepository.deleteReminder(context, remId)
            }
            _uiState.update { state ->
                state.copy(
                    reminderSheetTarget = null,
                    activeReminderMessageIds = state.activeReminderMessageIds - target.messageId
                )
            }
            Toast.makeText(context, "Reminder removed", Toast.LENGTH_SHORT).show()
        }
    }

    fun openSavedReminders() {
        _uiState.update {
            it.copy(
                isThreeDotMenuOpen = false,
                focusedMessageId = null,
                isSavedRemindersOpen = true
            )
        }
    }

    fun closeSavedReminders() {
        _uiState.update { it.copy(isSavedRemindersOpen = false) }
    }

    fun deleteDemoReminder(context: Context, messageId: String) {
        val convId = currentChat?.id ?: _uiState.value.peerId
        demoReminders.remove(messageId)
        val nowMs = System.currentTimeMillis()
        _uiState.update { state ->
            state.copy(
                activeReminderMessageIds = state.activeReminderMessageIds - messageId,
                demoSavedReminderItems = buildDemoSavedReminderItems(convId, state.messages, nowMs)
            )
        }
        Toast.makeText(context, "Reminder removed", Toast.LENGTH_SHORT).show()
    }

    private fun buildDemoSavedReminderItems(
        conversationId: String,
        messages: List<ChatMessage>,
        nowMs: Long
    ): List<SavedReminderUiItem> {
        val msgsById = messages.associateBy { it.id }
        val peerName = _uiState.value.peerName.ifBlank { "Chat" }
        return demoReminders.values
            .filter { it.conversationId == conversationId && it.isEnabled && (it.expiresAtMs <= 0L || it.expiresAtMs > nowMs) }
            .sortedBy { it.nextTriggerAtMs }
            .map { rec ->
                val m = msgsById[rec.messageId]
                val senderLabel = when {
                    rec.isConfidential -> "Confidential chat"
                    m?.isFromMe == true -> "You \u2192 $peerName"
                    else -> m?.senderDisplayName?.takeIf { it.isNotBlank() } ?: peerName
                }
                SavedReminderUiItem(
                    reminderId = rec.reminderId,
                    messageId = rec.messageId,
                    conversationId = rec.conversationId,
                    senderOrChatLabel = senderLabel,
                    previewText = ReminderRepository.formatPreviewSnippet(m?.text, rec.isConfidential),
                    scheduleSummary = ReminderRuleCalculator.formatScheduleSummary(rec, nowMs),
                    repeatType = ReminderRepeatType.fromWire(rec.repeatType),
                    intervalHours = rec.intervalHours,
                    triggerHour = rec.triggerHour,
                    triggerMinute = rec.triggerMinute,
                    weekdaysMask = rec.weekdaysMask,
                    nextTriggerAtMs = rec.nextTriggerAtMs,
                    expiresAtMs = rec.expiresAtMs,
                    isConfidential = rec.isConfidential
                )
            }
    }

    fun refreshActiveReminders(context: Context) {
        val convId = currentChat?.id ?: _uiState.value.peerId
        if (convId.isBlank() || isUiTestMode(context)) return
        viewModelScope.launch {
            val activeIds = reminderRepository.getActiveReminderMessageIds(context, convId)
            _uiState.update { it.copy(activeReminderMessageIds = activeIds) }
        }
    }

    // =========================================================================
    // Option A Pre-Sealed Recurring Scheduled Messages
    // =========================================================================

    fun openScheduleForComposer(context: Context, initialDraftOverride: String? = null) {
        val state = _uiState.value
        if (state.isBlocked) {
            Toast.makeText(context, "Unblock ${state.peerName} to schedule messages.", Toast.LENGTH_SHORT).show()
            return
        }
        if (state.isGroup && state.groupPolicies.sendMessagesRole == "ADMINS") {
            val myId = SessionManager.getInstance(context).getAccountId().orEmpty()
            val myMember = state.groupMembers.firstOrNull {
                (myId.isNotBlank() && it.id == myId) || it.id == "self"
            }
            val canSend = myMember == null ||
                myMember.role == GroupRole.OWNER ||
                myMember.role == GroupRole.ADMIN
            if (!canSend) {
                Toast.makeText(context, "Only group admins can send or schedule messages here.", Toast.LENGTH_SHORT).show()
                return
            }
        }
        val convId = currentChat?.id ?: state.peerId
        if (convId.isBlank()) return
        val draft = LithoqRichTextCodec.plainText(initialDraftOverride ?: state.inputText).trim()
        _uiState.update {
            it.copy(
                isThreeDotMenuOpen = false,
                activeMentionQuery = null,
                mentionSuggestions = emptyList(),
                scheduleSheetTarget = ScheduleMessageSheetTarget(
                    conversationId = convId,
                    peerAccountId = state.peerId.ifBlank { convId },
                    peerName = state.peerName.ifBlank { "Chat" },
                    isGroup = state.isGroup,
                    isConfidential = state.isConfidential,
                    initialDraftText = draft,
                    existingSchedule = null
                )
            )
        }
    }

    fun dismissScheduleSheet() {
        _uiState.update { it.copy(scheduleSheetTarget = null) }
    }

    fun saveScheduledMessage(
        context: Context,
        target: ScheduleMessageSheetTarget,
        spec: ScheduledRuleSpec
    ) {
        if (isUiTestMode(context)) {
            saveDemoScheduledMessage(context, target, spec)
            return
        }
        viewModelScope.launch {
            val outcome = scheduledRepository.createOrUpdateScheduledMessage(
                context = context,
                conversationId = target.conversationId,
                peerAccountId = target.peerAccountId,
                spec = spec,
                existingScheduleId = target.existingSchedule?.scheduleId
            )
            when (outcome) {
                is SaveScheduledOutcome.Saved -> {
                    val activeScheduled = scheduledRepository.getActiveScheduledForConversation(context, target.conversationId)
                    _uiState.update { state ->
                        val shouldClearInput = target.existingSchedule == null &&
                            target.initialDraftText.isNotBlank() &&
                            state.inputText.trim() == target.initialDraftText.trim()
                        state.copy(
                            scheduleSheetTarget = null,
                            inputText = if (shouldClearInput) "" else state.inputText,
                            inputFormatSpans = if (shouldClearInput) emptyList() else state.inputFormatSpans,
                            inputMentions = if (shouldClearInput) emptyList() else state.inputMentions,
                            activeMentionQuery = if (shouldClearInput) null else state.activeMentionQuery,
                            mentionSuggestions = if (shouldClearInput) emptyList() else state.mentionSuggestions,
                            activeScheduledCount = activeScheduled.size,
                            nextScheduledSendLabel = activeScheduled.firstOrNull()?.nextSendLabel
                        )
                    }
                    val label = ScheduledRuleCalculator.formatNextSendLabel(outcome.record.nextTriggerAtMs)
                    val suffix = if (outcome.autoEnabledNotifications) " (Notifications turned on)" else ""
                    val prefix = if (target.existingSchedule != null) "Schedule updated" else "Scheduled"
                    Toast.makeText(context, "$prefix · $label$suffix", Toast.LENGTH_SHORT).show()
                }
                is SaveScheduledOutcome.Rejected -> {
                    Toast.makeText(context, outcome.reason, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun removeScheduleFromSheet(context: Context, target: ScheduleMessageSheetTarget) {
        val scheduleId = target.existingSchedule?.scheduleId ?: return
        if (isUiTestMode(context)) {
            deleteDemoSchedule(context, scheduleId)
            return
        }
        viewModelScope.launch {
            scheduledRepository.deleteSchedule(context, scheduleId)
            val activeScheduled = scheduledRepository.getActiveScheduledForConversation(context, target.conversationId)
            _uiState.update { state ->
                state.copy(
                    scheduleSheetTarget = null,
                    activeScheduledCount = activeScheduled.size,
                    nextScheduledSendLabel = activeScheduled.firstOrNull()?.nextSendLabel
                )
            }
            Toast.makeText(context, "Scheduled message deleted", Toast.LENGTH_SHORT).show()
        }
    }

    fun openSavedScheduledMessages() {
        _uiState.update {
            it.copy(
                isThreeDotMenuOpen = false,
                focusedMessageId = null,
                isSavedScheduledOpen = true
            )
        }
    }

    fun closeSavedScheduledMessages() {
        _uiState.update { it.copy(isSavedScheduledOpen = false) }
    }

    fun refreshActiveScheduledSummary(context: Context) {
        val convId = currentChat?.id ?: _uiState.value.peerId
        if (convId.isBlank()) return
        if (isUiTestMode(context)) {
            val nowMs = System.currentTimeMillis()
            val all = buildDemoSavedScheduledItems(convId, nowMs)
            val active = all.filter { it.status == ScheduledMessageRecord.STATUS_ACTIVE }
            _uiState.update {
                it.copy(
                    activeScheduledCount = active.size,
                    nextScheduledSendLabel = active.firstOrNull()?.nextSendLabel,
                    demoSavedScheduledItems = all
                )
            }
            return
        }
        viewModelScope.launch {
            val activeScheduled = scheduledRepository.getActiveScheduledForConversation(context, convId)
            _uiState.update {
                it.copy(
                    activeScheduledCount = activeScheduled.size,
                    nextScheduledSendLabel = activeScheduled.firstOrNull()?.nextSendLabel
                )
            }
        }
    }

    fun saveDemoScheduledMessage(
        context: Context,
        target: ScheduleMessageSheetTarget,
        spec: ScheduledRuleSpec
    ) {
        val nowMs = System.currentTimeMillis()
        val valid = ScheduledRuleCalculator.validateAndComputeInitialTrigger(
            spec = spec.copy(isGroup = target.isGroup),
            nowMs = nowMs
        )
        if (valid is ScheduledValidationResult.InvalidRule) {
            Toast.makeText(context, valid.message, Toast.LENGTH_SHORT).show()
            return
        }
        val validRes = valid as ScheduledValidationResult.Valid
        val existing = target.existingSchedule?.scheduleId?.let { demoScheduledRecords[it] }
        val scheduleId = existing?.scheduleId ?: UUID.randomUUID().toString()
        val rec = ScheduledMessageRecord(
            scheduleId = scheduleId,
            conversationId = target.conversationId,
            peerAccountId = target.peerAccountId,
            content = spec.content.trim(),
            repeatType = spec.repeatType.wireValue,
            weekdaysMask = spec.weekdaysMask,
            dayOfMonth = spec.dayOfMonth,
            triggerHour = spec.hour,
            triggerMinute = spec.minute,
            zoneId = spec.zoneId.id,
            endRule = spec.endRule.wireValue,
            endDateMs = validRes.normalizedEndDateMs,
            maxCount = spec.maxCount,
            sentCount = existing?.sentCount ?: 0,
            nextTriggerAtMs = validRes.firstTriggerAtMs,
            status = ScheduledMessageRecord.STATUS_ACTIVE,
            lastResult = if (existing != null) "Edited" else "Pending",
            isConfidential = target.isConfidential,
            isGroup = target.isGroup,
            createdAtMs = existing?.createdAtMs ?: nowMs,
            updatedAtMs = nowMs
        )
        demoScheduledRecords[scheduleId] = rec
        val all = buildDemoSavedScheduledItems(target.conversationId, nowMs)
        val active = all.filter { it.status == ScheduledMessageRecord.STATUS_ACTIVE }
        _uiState.update { state ->
            val shouldClearInput = target.existingSchedule == null &&
                target.initialDraftText.isNotBlank() &&
                state.inputText.trim() == target.initialDraftText.trim()
            state.copy(
                scheduleSheetTarget = null,
                inputText = if (shouldClearInput) "" else state.inputText,
                inputFormatSpans = if (shouldClearInput) emptyList() else state.inputFormatSpans,
                inputMentions = if (shouldClearInput) emptyList() else state.inputMentions,
                activeMentionQuery = if (shouldClearInput) null else state.activeMentionQuery,
                mentionSuggestions = if (shouldClearInput) emptyList() else state.mentionSuggestions,
                activeScheduledCount = active.size,
                nextScheduledSendLabel = active.firstOrNull()?.nextSendLabel,
                demoSavedScheduledItems = all
            )
        }
        val label = ScheduledRuleCalculator.formatNextSendLabel(validRes.firstTriggerAtMs)
        Toast.makeText(context, "Scheduled · $label", Toast.LENGTH_SHORT).show()
    }

    fun pauseDemoSchedule(context: Context, scheduleId: String) {
        val existing = demoScheduledRecords[scheduleId] ?: return
        val nowMs = System.currentTimeMillis()
        demoScheduledRecords[scheduleId] = existing.copy(
            status = ScheduledMessageRecord.STATUS_PAUSED,
            lastResult = "Paused by user",
            updatedAtMs = nowMs
        )
        refreshActiveScheduledSummary(context)
        Toast.makeText(context, "Schedule paused", Toast.LENGTH_SHORT).show()
    }

    fun resumeDemoSchedule(context: Context, scheduleId: String) {
        val existing = demoScheduledRecords[scheduleId] ?: return
        val nowMs = System.currentTimeMillis()
        val next = ScheduledRuleCalculator.computeNextOccurrenceAfter(
            repeatType = ScheduledRepeatType.fromWire(existing.repeatType),
            weekdaysMask = existing.weekdaysMask,
            dayOfMonth = existing.dayOfMonth,
            hour = existing.triggerHour,
            minute = existing.triggerMinute,
            zoneId = ScheduledRuleCalculator.safeZoneId(existing.zoneId),
            endRule = ScheduledEndRule.fromWire(existing.endRule),
            endDateMs = existing.endDateMs,
            maxCount = existing.maxCount,
            newSentCountAfterOccurrence = existing.sentCount,
            anchorMs = nowMs
        ) ?: return
        demoScheduledRecords[scheduleId] = existing.copy(
            nextTriggerAtMs = next,
            status = ScheduledMessageRecord.STATUS_ACTIVE,
            lastResult = "Resumed",
            updatedAtMs = nowMs
        )
        refreshActiveScheduledSummary(context)
        Toast.makeText(context, "Resumed", Toast.LENGTH_SHORT).show()
    }

    fun skipDemoSchedule(context: Context, scheduleId: String) {
        val existing = demoScheduledRecords[scheduleId] ?: return
        val nowMs = System.currentTimeMillis()
        val nextAfterSkip = ScheduledRuleCalculator.computeNextOccurrenceAfterSkip(existing, nowMs)
        demoScheduledRecords[scheduleId] = existing.copy(
            nextTriggerAtMs = nextAfterSkip ?: 0L,
            status = if (nextAfterSkip != null) ScheduledMessageRecord.STATUS_ACTIVE else ScheduledMessageRecord.STATUS_ENDED,
            lastResult = "Skipped next send",
            updatedAtMs = nowMs
        )
        refreshActiveScheduledSummary(context)
        Toast.makeText(context, "Skipped next occurrence", Toast.LENGTH_SHORT).show()
    }

    fun deleteDemoSchedule(context: Context, scheduleId: String) {
        demoScheduledRecords.remove(scheduleId)
        _uiState.update { it.copy(scheduleSheetTarget = null) }
        refreshActiveScheduledSummary(context)
        Toast.makeText(context, "Scheduled message deleted", Toast.LENGTH_SHORT).show()
    }

    private fun buildDemoSavedScheduledItems(conversationId: String, nowMs: Long): List<SavedScheduledUiItem> {
        val peerName = _uiState.value.peerName.ifBlank { "Chat" }
        return demoScheduledRecords.values
            .filter { it.conversationId == conversationId }
            .sortedWith(compareBy<ScheduledMessageRecord> { it.status != ScheduledMessageRecord.STATUS_ACTIVE }.thenBy { it.nextTriggerAtMs })
            .map { rec ->
                SavedScheduledUiItem(
                    scheduleId = rec.scheduleId,
                    conversationId = rec.conversationId,
                    peerAccountId = rec.peerAccountId,
                    conversationTitle = peerName,
                    displayPreviewText = LithoqRichTextCodec.plainText(rec.content).trim().replace('\n', ' ').take(160),
                    isConfidential = rec.isConfidential,
                    isConfidentialMasked = false,
                    isGroup = rec.isGroup,
                    repeatType = ScheduledRepeatType.fromWire(rec.repeatType),
                    repeatBadge = ScheduledRuleCalculator.formatRepeatBadge(rec),
                    nextSendLabel = if (rec.status == ScheduledMessageRecord.STATUS_ACTIVE && rec.nextTriggerAtMs > 0L) {
                        "Next send: ${ScheduledRuleCalculator.formatNextSendLabel(rec.nextTriggerAtMs)}"
                    } else {
                        rec.status.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
                    },
                    nextTriggerAtMs = rec.nextTriggerAtMs,
                    weekdaysMask = rec.weekdaysMask,
                    dayOfMonth = rec.dayOfMonth,
                    triggerHour = rec.triggerHour,
                    triggerMinute = rec.triggerMinute,
                    zoneId = rec.zoneId,
                    endRule = ScheduledEndRule.fromWire(rec.endRule),
                    endDateMs = rec.endDateMs,
                    maxCount = rec.maxCount,
                    sentCount = rec.sentCount,
                    status = rec.status,
                    lastResult = rec.lastResult,
                    rawEditableContent = LithoqRichTextCodec.plainText(rec.content)
                )
            }
    }

    // =========================================================================
    // Lithoq E2EE Poll Flow (Dedicated Create Flow + Live Role-Governed Voting)
    // =========================================================================

    fun openCreatePollFlow(context: Context) {
        val state = _uiState.value
        if (state.isBlocked) {
            _uiState.update { it.copy(isAttachmentSheetOpen = false, isThreeDotMenuOpen = false) }
            Toast.makeText(context, "Unblock ${state.peerName} to create a poll.", Toast.LENGTH_SHORT).show()
            return
        }
        val creatorRole = resolveLocalViewerRole(context, state)
        if (state.isGroup && state.groupPolicies.sendMessagesRole == "ADMINS" &&
            creatorRole != "OWNER" && creatorRole != "ADMIN"
        ) {
            _uiState.update { it.copy(isAttachmentSheetOpen = false, isThreeDotMenuOpen = false) }
            Toast.makeText(context, "Only group admins can create polls here.", Toast.LENGTH_SHORT).show()
            return
        }

        createPollStageJob?.cancel()
        val defaultVis = if (creatorRole == "OWNER") {
            PollVisibilityRule.OWNER_ONLY
        } else {
            PollVisibilityRule.OWNER_AND_ADMINS
        }
        val defaultTomorrowMs = System.currentTimeMillis() + 86_400_000L
        val defaultQuorum = if (state.isGroup) {
            maxOf(2, minOf(state.groupMembers.size.coerceAtLeast(2), PollLimits.DEFAULT_QUORUM))
        } else {
            2
        }

        _uiState.update {
            it.copy(
                isAttachmentSheetOpen = false,
                isThreeDotMenuOpen = false,
                createPollState = CreatePollUiState(
                    isOpen = true,
                    step = CreatePollStep.MODE,
                    draft = CreatePollDraft(
                        visibilityRule = defaultVis,
                        customCloseAtMs = defaultTomorrowMs,
                        customQuorumTarget = defaultQuorum
                    ),
                    isCreating = false,
                    stagedPayload = null,
                    creatorRole = creatorRole,
                    validationError = null
                )
            )
        }
    }

    fun closeCreatePollFlow() {
        createPollStageJob?.cancel()
        _uiState.update { it.copy(createPollState = CreatePollUiState()) }
    }

    fun handleCreatePollBack() {
        val cp = _uiState.value.createPollState
        if (!cp.isOpen || cp.isCreating) return
        when (cp.step) {
            CreatePollStep.SETTINGS -> jumpToCreatePollStep(CreatePollStep.CREATED)
            CreatePollStep.CREATED -> jumpToCreatePollStep(CreatePollStep.COMPOSE)
            CreatePollStep.COMPOSE -> jumpToCreatePollStep(CreatePollStep.MODE)
            CreatePollStep.MODE -> closeCreatePollFlow()
        }
    }

    fun selectCreatePollMode(mode: PollMode) {
        _uiState.update { state ->
            val currentDraft = state.createPollState.draft
            val nextDraft = currentDraft.copy(
                mode = mode,
                allowSuggestOptions = if (mode == PollMode.PULSE) false else currentDraft.allowSuggestOptions,
                options = if (currentDraft.options.size < PollLimits.MIN_OPTIONS) listOf("", "") else currentDraft.options
            )
            state.copy(
                createPollState = state.createPollState.copy(
                    step = CreatePollStep.COMPOSE,
                    draft = nextDraft,
                    stagedPayload = null,
                    validationError = null
                )
            )
        }
    }

    fun jumpToCreatePollStep(step: CreatePollStep) {
        _uiState.update { state ->
            if (!state.createPollState.isOpen) return@update state
            state.copy(
                createPollState = state.createPollState.copy(
                    step = step,
                    validationError = null
                )
            )
        }
    }

    fun updateCreatePollQuestion(question: String) {
        val bounded = question.take(PollLimits.MAX_QUESTION_LEN)
        _uiState.update { state ->
            state.copy(
                createPollState = state.createPollState.copy(
                    draft = state.createPollState.draft.copy(question = bounded),
                    validationError = null
                )
            )
        }
    }

    fun updateCreatePollChoiceCap(cap: Int) {
        _uiState.update { state ->
            state.copy(
                createPollState = state.createPollState.copy(
                    draft = state.createPollState.draft.copy(choiceCap = cap.coerceAtLeast(0))
                )
            )
        }
    }

    fun addCreatePollOption() {
        _uiState.update { state ->
            val opts = state.createPollState.draft.options
            if (opts.size >= PollLimits.MAX_OPTIONS) return@update state
            state.copy(
                createPollState = state.createPollState.copy(
                    draft = state.createPollState.draft.copy(options = opts + ""),
                    validationError = null
                )
            )
        }
    }

    fun removeCreatePollOption(index: Int) {
        _uiState.update { state ->
            val opts = state.createPollState.draft.options
            if (opts.size <= PollLimits.MIN_OPTIONS || index !in opts.indices) return@update state
            val next = opts.toMutableList().apply { removeAt(index) }
            state.copy(
                createPollState = state.createPollState.copy(
                    draft = state.createPollState.draft.copy(options = next),
                    validationError = null
                )
            )
        }
    }

    fun updateCreatePollOptionText(index: Int, text: String) {
        val bounded = text.take(PollLimits.MAX_OPTION_LEN)
        _uiState.update { state ->
            val opts = state.createPollState.draft.options
            if (index !in opts.indices) return@update state
            val next = opts.toMutableList().apply { set(index, bounded) }
            state.copy(
                createPollState = state.createPollState.copy(
                    draft = state.createPollState.draft.copy(options = next),
                    validationError = null
                )
            )
        }
    }

    fun updateCreatePollDraft(transform: (CreatePollDraft) -> CreatePollDraft) {
        _uiState.update { state ->
            state.copy(
                createPollState = state.createPollState.copy(
                    draft = transform(state.createPollState.draft)
                )
            )
        }
    }

    fun createAndStagePollWithLoader(context: Context) {
        val state = _uiState.value
        val cp = state.createPollState
        if (!cp.isOpen || cp.isCreating) return

        val draft = cp.draft
        val cleanQuestion = draft.question.trim()
        if (cleanQuestion.isEmpty()) {
            _uiState.update {
                it.copy(createPollState = cp.copy(validationError = "Enter a poll question first"))
            }
            return
        }
        if (draft.mode != PollMode.PULSE) {
            val validCount = draft.options.count { it.trim().isNotEmpty() }
            if (validCount < PollLimits.MIN_OPTIONS) {
                _uiState.update {
                    it.copy(createPollState = cp.copy(validationError = "Fill at least 2 options"))
                }
                return
            }
        }

        val convId = currentChat?.id ?: state.peerId
        if (convId.isBlank()) return

        _uiState.update {
            it.copy(createPollState = cp.copy(isCreating = true, validationError = null))
        }

        createPollStageJob?.cancel()
        createPollStageJob = viewModelScope.launch {
            val startMs = System.currentTimeMillis()
            val stagedResult = if (isUiTestMode(context)) {
                delay(450L)
                Result.success(buildDemoWirePayload(draft, cp.creatorRole))
            } else {
                val targetPeerId = state.peerId.ifBlank { convId }
                val res = pollRepository.stageDraftPoll(
                    context = context,
                    conversationId = convId,
                    peerAccountId = targetPeerId,
                    draft = draft
                )
                val elapsed = System.currentTimeMillis() - startMs
                if (elapsed < 420L) delay(420L - elapsed)
                res
            }

            stagedResult.onSuccess { payload ->
                _uiState.update { cur ->
                    cur.copy(
                        createPollState = cur.createPollState.copy(
                            isCreating = false,
                            step = CreatePollStep.CREATED,
                            stagedPayload = payload,
                            validationError = null
                        )
                    )
                }
            }.onFailure { err ->
                val msg = err.message?.takeIf { it.isNotBlank() } ?: "Could not create poll"
                _uiState.update { cur ->
                    cur.copy(
                        createPollState = cur.createPollState.copy(
                            isCreating = false,
                            validationError = msg
                        )
                    )
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun sendStagedPollToChat(context: Context) {
        val state = _uiState.value
        val cp = state.createPollState
        val staged = cp.stagedPayload ?: return
        val convId = currentChat?.id ?: state.peerId
        if (convId.isBlank()) return

        val now = System.currentTimeMillis()
        if (isUiTestMode(context)) {
            val finalPayload = applyDraftSettingsToPayload(
                staged = staged,
                draft = cp.draft,
                creatorAccountId = "self",
                creatorRole = cp.creatorRole,
                isGroup = state.isGroup,
                nowMs = now
            )
            val wireContent = PollWireCodec.encodePoll(finalPayload)
            val msgId = "demo_poll_${UUID.randomUUID()}"
            val expiresAt = if (state.disappearingSeconds > 0L) now + state.disappearingSeconds * 1000L else 0L
            val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
            val demoMsg = ChatMessage(
                id = msgId,
                text = wireContent,
                senderName = "Me",
                isFromMe = true,
                timestamp = timeFormat.format(Date(now)),
                timestampMillis = now,
                status = "DELIVERED",
                isDelivered = true,
                isRead = true,
                isEncrypted = true,
                isPinned = finalPayload.autoPin,
                messageType = "POLL",
                expiresAt = expiresAt,
                senderAccountId = "self",
                isConfidential = state.isConfidential
            )
            val record = PollRecord(
                pollId = finalPayload.pollId,
                messageId = msgId,
                conversationId = convId,
                creatorAccountId = "self",
                creatorRoleSnapshot = finalPayload.creatorRole,
                mode = PollMode.fromWire(finalPayload.mode),
                choiceCap = finalPayload.choiceCap,
                question = finalPayload.question,
                visibilityRule = PollVisibilityRule.fromWire(finalPayload.visibility),
                shieldMode = PollShieldMode.fromWire(finalPayload.shield),
                closeRule = PollCloseRule.fromWire(finalPayload.closeRule),
                closeAtMs = finalPayload.closeAtMs,
                quorumTarget = finalPayload.quorumTarget,
                eligibility = PollEligibility.fromWire(finalPayload.eligibility),
                snapshotMemberIds = finalPayload.snapshotMemberIds,
                allowChange = finalPayload.allowChange,
                allowSuggestOptions = finalPayload.allowSuggest,
                autoPin = finalPayload.autoPin,
                verifiedOnly = finalPayload.verifiedOnly,
                redactPreview = finalPayload.redactPreview,
                shuffleOptions = finalPayload.shuffle,
                allowNote = finalPayload.allowNote,
                createdAtMs = now,
                updatedAtMs = now
            )
            demoPollsById[record.pollId] = record
            demoPollOptionsById[record.pollId] = finalPayload.options.mapIndexed { i, opt ->
                PollOptionRecord(
                    pollId = record.pollId,
                    optionId = opt.id,
                    optionIndex = i,
                    label = opt.label,
                    addedByAccountId = "self",
                    createdAtMs = now
                )
            }.toMutableList()
            demoPollVotesById.getOrPut(record.pollId) { LinkedHashMap() }

            _uiState.update { cur ->
                val updatedMsgs = (if (finalPayload.autoPin) cur.messages.map { it.copy(isPinned = false) } else cur.messages) + demoMsg
                demoThreads[convId] = updatedMsgs
                cur.copy(
                    messages = updatedMsgs,
                    pinnedMessage = if (finalPayload.autoPin) demoMsg else cur.pinnedMessage,
                    createPollState = CreatePollUiState()
                )
            }
            refreshDemoPolls(convId)
            ConversationSoundEngine.playOutgoingFeedback(context)
            Toast.makeText(context, "Encrypted poll sent", Toast.LENGTH_SHORT).show()
            return
        }

        _uiState.update {
            it.copy(createPollState = cp.copy(isCreating = true))
        }
        viewModelScope.launch {
            val targetPeerId = state.peerId.ifBlank { convId }
            val res = pollRepository.applySettingsAndSendPoll(
                context = context,
                conversationId = convId,
                peerAccountId = targetPeerId,
                stagedPayload = staged,
                updatedDraft = cp.draft
            )
            res.onSuccess { chatMsg ->
                _uiState.update { cur ->
                    val alreadyPresent = cur.messages.any { it.id == chatMsg.id }
                    val baseList = if (chatMsg.isPinned) {
                        cur.messages.map { it.copy(isPinned = false) }
                    } else {
                        cur.messages
                    }
                    val updatedMsgs = if (alreadyPresent) baseList else baseList + chatMsg
                    cur.copy(
                        messages = updatedMsgs,
                        pinnedMessage = if (chatMsg.isPinned) chatMsg else cur.pinnedMessage,
                        createPollState = CreatePollUiState()
                    )
                }
                refreshPollsForConversation(context, convId, state.peerName)
                ConversationSoundEngine.playOutgoingFeedback(context)
                Toast.makeText(context, "Encrypted poll sent", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                val reason = err.message?.takeIf { it.isNotBlank() } ?: "Failed to send poll"
                _uiState.update { cur ->
                    cur.copy(createPollState = cur.createPollState.copy(isCreating = false, validationError = reason))
                }
                Toast.makeText(context, reason, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun togglePollVoteOption(context: Context, pollId: String, optionId: String) {
        val state = _uiState.value
        val summary = state.pollSummariesByMessageId.values.firstOrNull { it.poll.pollId == pollId } ?: return
        val poll = summary.poll
        if (poll.isClosed) {
            Toast.makeText(context, "Poll is closed and locked", Toast.LENGTH_SHORT).show()
            return
        }
        if (summary.eligibilityReason.isNotBlank()) {
            Toast.makeText(context, summary.eligibilityReason, Toast.LENGTH_SHORT).show()
            return
        }
        if (!poll.allowChange && summary.hasViewerVoted) {
            Toast.makeText(context, "Final vote mode: your vote is locked", Toast.LENGTH_SHORT).show()
            return
        }

        val currentPicks = summary.options
            .filter { it.isSelected }
            .let { selected ->
                if (poll.mode == PollMode.RANKED) {
                    selected.sortedBy { it.selectedRank }.map { it.optionId }
                } else {
                    selected.map { it.optionId }
                }
            }

        val nextPicks: List<String> = when {
            poll.mode == PollMode.PULSE || (poll.mode == PollMode.CHOICE && poll.choiceCap == 1) -> {
                if (currentPicks.firstOrNull() == optionId) emptyList() else listOf(optionId)
            }
            poll.mode == PollMode.RANKED -> {
                val next = currentPicks.toMutableList()
                val idx = next.indexOf(optionId)
                if (idx >= 0) {
                    next.removeAt(idx)
                } else {
                    val rankCap = minOf(3, summary.options.size)
                    if (next.size >= rankCap) {
                        Toast.makeText(context, "Top $rankCap ranked slots full — tap a pick to remove", Toast.LENGTH_SHORT).show()
                        return
                    }
                    next.add(optionId)
                }
                next
            }
            else -> {
                val next = currentPicks.toMutableList()
                val idx = next.indexOf(optionId)
                if (idx >= 0) {
                    next.removeAt(idx)
                } else {
                    if (poll.choiceCap > 0 && next.size >= poll.choiceCap) {
                        Toast.makeText(context, "Max ${poll.choiceCap} picks allowed", Toast.LENGTH_SHORT).show()
                        return
                    }
                    next.add(optionId)
                }
                next
            }
        }

        val convId = currentChat?.id ?: state.peerId
        if (isUiTestMode(context)) {
            val rec = demoPollsById[pollId] ?: return
            val votesMap = demoPollVotesById.getOrPut(pollId) { LinkedHashMap() }
            val existing = votesMap["self"]
            votesMap["self"] = PollVoteRecord(
                pollId = pollId,
                voterAccountId = "self",
                selectedOptionIds = nextPicks,
                note = existing?.note.orEmpty(),
                voteSeq = (existing?.voteSeq ?: 0L) + 1L,
                updatedAtMs = System.currentTimeMillis()
            )
            if (rec.closeRule == PollCloseRule.QUORUM_CUSTOM && rec.quorumTarget > 0) {
                val count = votesMap.values.count { it.selectedOptionIds.isNotEmpty() }
                if (count >= rec.quorumTarget) {
                    demoPollsById[pollId] = rec.copy(isClosed = true, closedAtMs = System.currentTimeMillis())
                    Toast.makeText(context, "Quorum reached — Poll decided!", Toast.LENGTH_SHORT).show()
                }
            }
            refreshDemoPolls(convId)
            return
        }

        viewModelScope.launch {
            val targetPeerId = state.peerId.ifBlank { convId }
            when (val res = pollRepository.castOrUpdateVote(context, convId, targetPeerId, pollId, nextPicks)) {
                is PollActionOutcome.Success -> {
                    if (res.message.isNotBlank()) {
                        Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                    }
                    refreshPollsForConversation(context, convId, state.peerName)
                }
                is PollActionOutcome.Rejected -> {
                    Toast.makeText(context, res.reason, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun openViewVotesSheet(pollId: String) {
        _uiState.update { it.copy(activeViewVotesPollId = pollId) }
    }

    fun dismissViewVotesSheet() {
        _uiState.update { it.copy(activeViewVotesPollId = null) }
    }

    fun openVoteNoteSheet(pollId: String) {
        _uiState.update { it.copy(activeVoteNotePollId = pollId) }
    }

    fun dismissVoteNoteSheet() {
        _uiState.update { it.copy(activeVoteNotePollId = null) }
    }

    fun savePollVoteNote(context: Context, pollId: String, note: String) {
        val state = _uiState.value
        val summary = state.pollSummariesByMessageId.values.firstOrNull { it.poll.pollId == pollId } ?: run {
            dismissVoteNoteSheet()
            return
        }
        val currentPicks = summary.options
            .filter { it.isSelected }
            .let { sel -> if (summary.poll.mode == PollMode.RANKED) sel.sortedBy { it.selectedRank } else sel }
            .map { it.optionId }
        val cleanNote = note.trim().take(PollLimits.MAX_NOTE_LEN)
        if (currentPicks.isEmpty()) {
            dismissVoteNoteSheet()
            Toast.makeText(context, "Select an option before adding a note", Toast.LENGTH_SHORT).show()
            return
        }
        val convId = currentChat?.id ?: state.peerId
        val targetPeerId = state.peerId.ifBlank { convId }
        dismissVoteNoteSheet()

        if (isUiTestMode(context)) {
            val votesMap = demoPollVotesById.getOrPut(pollId) { LinkedHashMap() }
            val existing = votesMap["self"]
            votesMap["self"] = PollVoteRecord(
                pollId = pollId,
                voterAccountId = "self",
                selectedOptionIds = existing?.selectedOptionIds ?: currentPicks,
                note = cleanNote,
                voteSeq = (existing?.voteSeq ?: 0L) + 1L,
                updatedAtMs = System.currentTimeMillis()
            )
            refreshDemoPolls(convId)
            Toast.makeText(context, "Vote note saved", Toast.LENGTH_SHORT).show()
            return
        }

        viewModelScope.launch {
            when (val res = pollRepository.castOrUpdateVote(context, convId, targetPeerId, pollId, currentPicks, noteOverride = cleanNote)) {
                is PollActionOutcome.Success -> {
                    refreshPollsForConversation(context, convId, state.peerName)
                    Toast.makeText(context, "Vote note saved", Toast.LENGTH_SHORT).show()
                }
                is PollActionOutcome.Rejected -> {
                    Toast.makeText(context, res.reason, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun openSuggestPollOptionSheet(pollId: String) {
        _uiState.update { it.copy(activeSuggestOptionPollId = pollId) }
    }

    fun dismissSuggestPollOptionSheet() {
        _uiState.update { it.copy(activeSuggestOptionPollId = null) }
    }

    fun submitSuggestedPollOption(context: Context, pollId: String, label: String) {
        val clean = label.trim().take(PollLimits.MAX_OPTION_LEN)
        if (clean.isEmpty()) {
            Toast.makeText(context, "Enter an option first", Toast.LENGTH_SHORT).show()
            return
        }
        val state = _uiState.value
        val convId = currentChat?.id ?: state.peerId
        dismissSuggestPollOptionSheet()

        if (isUiTestMode(context)) {
            val poll = demoPollsById[pollId] ?: return
            if (poll.isClosed || !poll.allowSuggestOptions || poll.mode == PollMode.PULSE) {
                Toast.makeText(context, "Suggestions are closed for this poll", Toast.LENGTH_SHORT).show()
                return
            }
            val list = demoPollOptionsById[pollId] ?: return
            if (list.size >= PollLimits.MAX_OPTIONS) {
                Toast.makeText(context, "Maximum 12 options reached", Toast.LENGTH_SHORT).show()
                return
            }
            val isCreator = poll.creatorAccountId == "self"
            if (!isCreator && list.any { it.addedByAccountId == "self" }) {
                Toast.makeText(context, "You already added an option", Toast.LENGTH_SHORT).show()
                return
            }
            list.add(
                PollOptionRecord(
                    pollId = pollId,
                    optionId = "sug_${UUID.randomUUID().toString().take(8)}",
                    optionIndex = list.size,
                    label = clean,
                    addedByAccountId = "self"
                )
            )
            refreshDemoPolls(convId)
            Toast.makeText(context, "Option added to poll", Toast.LENGTH_SHORT).show()
            return
        }

        viewModelScope.launch {
            val targetPeerId = state.peerId.ifBlank { convId }
            when (val res = pollRepository.suggestOption(context, convId, targetPeerId, pollId, clean)) {
                is PollActionOutcome.Success -> {
                    refreshPollsForConversation(context, convId, state.peerName)
                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                }
                is PollActionOutcome.Rejected -> {
                    Toast.makeText(context, res.reason, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun closePollNow(context: Context, pollId: String) {
        val state = _uiState.value
        val convId = currentChat?.id ?: state.peerId
        if (isUiTestMode(context)) {
            val existing = demoPollsById[pollId] ?: return
            demoPollsById[pollId] = existing.copy(
                isClosed = true,
                closedByAccountId = "self",
                closedAtMs = System.currentTimeMillis()
            )
            refreshDemoPolls(convId)
            Toast.makeText(context, "Poll locked · Winner finalized", Toast.LENGTH_SHORT).show()
            return
        }

        viewModelScope.launch {
            val targetPeerId = state.peerId.ifBlank { convId }
            when (val res = pollRepository.closePollNow(context, convId, targetPeerId, pollId)) {
                is PollActionOutcome.Success -> {
                    refreshPollsForConversation(context, convId, state.peerName)
                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                }
                is PollActionOutcome.Rejected -> {
                    Toast.makeText(context, res.reason, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun pinWinningPollDecision(context: Context, summary: PollUiSummary) {
        val targetMsg = _uiState.value.messages.firstOrNull { it.id == summary.poll.messageId } ?: return
        if (!targetMsg.isPinned) {
            togglePin(context, targetMsg)
        }
        dismissViewVotesSheet()
        Toast.makeText(context, "Pinned poll decision", Toast.LENGTH_SHORT).show()
    }

    fun scheduleReminderForPollWinner(context: Context, summary: PollUiSummary) {
        val targetMsg = _uiState.value.messages.firstOrNull { it.id == summary.poll.messageId } ?: return
        dismissViewVotesSheet()
        openReminderForMessage(context, targetMsg)
    }

    private fun resolveLocalViewerRole(context: Context, state: ChatUiState): String {
        if (!state.isGroup) return "OWNER"
        val myId = SessionManager.getInstance(context).getAccountId()?.trim().orEmpty()
        val myMember = state.groupMembers.firstOrNull {
            (myId.isNotBlank() && it.id.equals(myId, ignoreCase = true)) || it.id == "self"
        }
        return myMember?.role?.name ?: "MEMBER"
    }

    private fun buildDemoWirePayload(draft: CreatePollDraft, creatorRole: String): PollWirePayload {
        val now = System.currentTimeMillis()
        val options = if (draft.mode == PollMode.PULSE) {
            PollWireCodec.pulseDefaultOptions("self")
        } else {
            draft.options.map { it.trim().take(PollLimits.MAX_OPTION_LEN) }
                .filter { it.isNotEmpty() }
                .take(PollLimits.MAX_OPTIONS)
                .mapIndexed { idx, label ->
                    PollOptionWirePayload(id = "opt_${idx + 1}_${UUID.randomUUID().toString().take(6)}", label = label, addedBy = "self")
                }
        }
        return PollWirePayload(
            pollId = UUID.randomUUID().toString(),
            creatorAccountId = "self",
            creatorRole = creatorRole,
            mode = draft.mode.wireValue,
            choiceCap = when (draft.mode) {
                PollMode.PULSE -> 1
                PollMode.RANKED -> minOf(3, options.size)
                PollMode.CHOICE -> draft.choiceCap.coerceIn(0, options.size)
            },
            question = draft.question.trim().take(PollLimits.MAX_QUESTION_LEN),
            visibility = draft.visibilityRule.wireValue,
            shield = draft.shieldMode.wireValue,
            closeRule = draft.closeRule.wireValue,
            closeAtMs = PollPolicyEngine.computeAutoCloseAtMs(draft.closeRule, now, draft.customCloseAtMs),
            quorumTarget = if (draft.closeRule == PollCloseRule.QUORUM_CUSTOM) draft.customQuorumTarget else 0,
            eligibility = draft.eligibility.wireValue,
            allowChange = draft.allowChange,
            allowSuggest = draft.allowSuggestOptions && draft.mode != PollMode.PULSE,
            autoPin = draft.autoPin,
            verifiedOnly = draft.verifiedOnly,
            redactPreview = draft.redactPreview,
            shuffle = draft.shuffleOptions,
            allowNote = draft.allowNote,
            createdAtMs = now,
            options = options
        )
    }

    private fun applyDraftSettingsToPayload(
        staged: PollWirePayload,
        draft: CreatePollDraft,
        creatorAccountId: String,
        creatorRole: String,
        isGroup: Boolean,
        nowMs: Long
    ): PollWirePayload {
        val vis = PollPolicyEngine.sanitizeVisibilityForRole(draft.visibilityRule, creatorRole, isGroup)
        val pollMode = PollMode.fromWire(staged.mode)
        return staged.copy(
            creatorAccountId = creatorAccountId,
            creatorRole = creatorRole,
            choiceCap = when (pollMode) {
                PollMode.PULSE -> 1
                PollMode.RANKED -> minOf(3, staged.options.size)
                PollMode.CHOICE -> draft.choiceCap.coerceIn(0, staged.options.size)
            },
            visibility = vis.wireValue,
            shield = draft.shieldMode.wireValue,
            closeRule = draft.closeRule.wireValue,
            closeAtMs = PollPolicyEngine.computeAutoCloseAtMs(draft.closeRule, nowMs, draft.customCloseAtMs),
            quorumTarget = if (draft.closeRule == PollCloseRule.QUORUM_CUSTOM) draft.customQuorumTarget.coerceIn(2, 500) else 0,
            eligibility = draft.eligibility.wireValue,
            allowChange = draft.allowChange,
            allowSuggest = draft.allowSuggestOptions && pollMode != PollMode.PULSE,
            autoPin = draft.autoPin,
            verifiedOnly = draft.verifiedOnly,
            redactPreview = draft.redactPreview,
            shuffle = draft.shuffleOptions,
            allowNote = draft.allowNote,
            createdAtMs = nowMs
        )
    }

    private fun refreshDemoPolls(conversationId: String) {
        val state = _uiState.value
        val now = System.currentTimeMillis()
        val memberRecords = state.groupMembers.map {
            app.platform.client.core.database.dao.GroupMemberRecord(
                groupId = conversationId,
                accountId = it.id,
                displayName = it.name,
                username = it.username,
                role = it.role.name,
                initials = it.initials
            )
        }
        val map = LinkedHashMap<String, app.platform.client.core.database.polls.PollUiSummary>()
        demoPollsById.values.filter { it.conversationId == conversationId }.forEach { rec ->
            val opts = demoPollOptionsById[rec.pollId].orEmpty()
            val votes = demoPollVotesById[rec.pollId]?.values?.toList().orEmpty()
            map[rec.messageId] = PollPolicyEngine.buildUiSummary(
                poll = rec,
                options = opts,
                votes = votes,
                viewerAccountId = "self",
                members = memberRecords,
                isGroup = state.isGroup,
                peerDisplayName = state.peerName,
                blockedAccountIds = state.blockedGroupIdentifiers,
                nowMs = now
            )
        }
        _uiState.update { cur ->
            cur.copy(
                pollSummariesByMessageId = map,
                pinnedPollSummary = selectPinnedPollSummary(map, cur.pinnedMessage)
            )
        }
    }

    private suspend fun refreshPollsForConversation(
        context: Context,
        conversationId: String,
        peerName: String
    ) {
        if (conversationId.isBlank()) return
        val summaries = pollRepository.loadSummariesForConversation(
            context = context,
            conversationId = conversationId,
            peerDisplayName = peerName
        )
        _uiState.update { state ->
            state.copy(
                pollSummariesByMessageId = summaries,
                pinnedPollSummary = selectPinnedPollSummary(summaries, state.pinnedMessage)
            )
        }
        scheduleNextPollExpiryTick(context, conversationId, peerName, summaries.values)
    }

    private fun selectPinnedPollSummary(
        summaries: Map<String, app.platform.client.core.database.polls.PollUiSummary>,
        pinnedMessage: ChatMessage?
    ): app.platform.client.core.database.polls.PollUiSummary? {
        return pinnedMessage?.let { summaries[it.id] }
    }

    private fun scheduleNextPollExpiryTick(
        context: Context,
        conversationId: String,
        peerName: String,
        summaries: Collection<app.platform.client.core.database.polls.PollUiSummary>
    ) {
        pollExpiryTimerJob?.cancel()
        val now = System.currentTimeMillis()
        val earliestCloseAt = summaries
            .map { it.poll }
            .filter { !it.isClosed && it.closeAtMs > now }
            .minOfOrNull { it.closeAtMs }
            ?: return
        val delayMs = (earliestCloseAt - now + 250L).coerceIn(1_000L, 3_600_000L)
        pollExpiryTimerJob = viewModelScope.launch {
            delay(delayMs)
            refreshPollsForConversation(context, conversationId, peerName)
        }
    }
}

internal object BatchMediaQueuePlanner {
    const val MAX_BATCH_FILES = 10

    data class BatchMergeResult<T>(
        val items: List<T>,
        val droppedOverflowCount: Int
    )

    fun validateFileBounds(knownSizeBytes: Long): String? {
        return when {
            knownSizeBytes == 0L -> "Cannot send empty file (0 B)"
            knownSizeBytes > SovereignChunkCrypto.MAX_FILE_BYTES -> "Exceeds 100 MB encrypted limit"
            else -> null
        }
    }

    fun <T> mergePendingBatch(
        existing: List<T>,
        incoming: List<T>,
        idSelector: (T) -> String,
        maxItems: Int = MAX_BATCH_FILES
    ): BatchMergeResult<T> {
        val seenKeys = LinkedHashSet<String>()
        val result = ArrayList<T>(minOf(existing.size + incoming.size, maxItems))
        var overflow = 0

        for (item in existing) {
            val k = idSelector(item)
            if (seenKeys.add(k) && result.size < maxItems) {
                result.add(item)
            }
        }
        for (item in incoming) {
            val k = idSelector(item)
            if (!seenKeys.add(k)) continue
            if (result.size < maxItems) {
                result.add(item)
            } else {
                overflow++
            }
        }
        return BatchMergeResult(result, overflow)
    }
}
