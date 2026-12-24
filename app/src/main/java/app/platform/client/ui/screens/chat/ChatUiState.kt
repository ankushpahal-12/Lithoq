package app.platform.client.ui.screens.chat

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import app.platform.client.core.database.dao.GroupPolicyRecord
import app.platform.client.core.database.polls.CreatePollDraft
import app.platform.client.core.database.polls.PollUiSummary
import app.platform.client.core.database.polls.PollWirePayload
import app.platform.client.core.text.LithoqMentionSpan
import app.platform.client.core.text.LithoqRichTextCodec
import app.platform.client.core.text.LithoqTextSpan
import app.platform.client.core.text.MentionQueryMatch
import app.platform.client.core.text.MentionSuggestion
import app.platform.client.core.text.MentionTargetType
import app.platform.client.core.network.api.MediaTransferProgress
import app.platform.client.core.notifications.BlockedGroupMessageMode
import app.platform.client.ui.screens.chat.components.ContactEntry
import app.platform.client.ui.screens.chat.components.FileTransferUiError
import app.platform.client.ui.screens.chat.components.group.GroupMemberItem
import app.platform.client.ui.screens.chat.components.group.GroupRole
import app.platform.client.repository.SavedReminderUiItem
import app.platform.client.repository.SavedScheduledUiItem
import app.platform.client.ui.screens.chat.remainders.SetReminderSheetTarget
import app.platform.client.ui.screens.chat.scheduled.ScheduleMessageSheetTarget

@Immutable
data class ChatMessage(
    val id: String,
    val text: String,
    val senderName: String,
    val isFromMe: Boolean,
    val timestamp: String,
    val timestampMillis: Long = System.currentTimeMillis(),
    val status: String = "DELIVERED", // "SENDING", "SENT", "DELIVERED", "READ", "FAILED"
    val isDelivered: Boolean = true,
    val isRead: Boolean = true,
    val isEncrypted: Boolean = true,
    val isStarred: Boolean = false,
    val isPinned: Boolean = false,
    val replyToId: String? = null,
    val replyToText: String? = null,
    val replyToSender: String? = null,
    val senderDisplayName: String? = null,
    val messageType: String = "TEXT",
    val expiresAt: Long = 0L,
    val senderAccountId: String = "",
    val senderUsername: String = "",
    val isReplyTargetBlocked: Boolean = false,
    val isConfidential: Boolean = false,
    val mentionsMe: Boolean = false
)

@Immutable
data class PendingBatchAttachment(
    val id: String,
    val uri: Uri,
    val fileName: String,
    val mimeType: String,
    val knownSizeBytes: Long,
    val validationError: String? = null
)

@Immutable
data class ChatItem(
    val id: String,
    val name: String,
    val username: String = "",
    val avatarUrl: String? = null,
    val initials: String = "",
    val isGroup: Boolean = false,
    val lastMessage: String = "",
    val time: String = "",
    val unreadCount: Int = 0,
    val isPinned: Boolean = false,
    val isMuted: Boolean = false,
    val isVerified: Boolean = true,
    val safetyNumber: String = "",
    val groupMembers: List<GroupMemberItem> = emptyList(),
    val isBlocked: Boolean = false,
    val disappearingSeconds: Long = 0L,
    val isConfidential: Boolean = false,
    val unreadMentionCount: Int = 0
)

@Immutable
data class ChatUiState(
    val peerId: String = "",
    val peerName: String = "",
    val peerUsername: String = "",
    val peerAvatarUrl: String? = null,
    val peerInitials: String = "",
    val isGroup: Boolean = false,
    val isOnline: Boolean = true,
    val statusSubtitle: String = "End-to-end encrypted",
    val messages: List<ChatMessage> = emptyList(),
    val inputText: String = "",
    val inputFormatSpans: List<LithoqTextSpan> = emptyList(),
    val inputMentions: List<LithoqMentionSpan> = emptyList(),
    val activeMentionQuery: MentionQueryMatch? = null,
    val mentionSuggestions: List<MentionSuggestion> = emptyList(),
    val unreadMentionMessageIds: List<String> = emptyList(),
    val tappedMentionMember: GroupMemberItem? = null,
    val isAttachmentSheetOpen: Boolean = false,
    val isViewOnceUploadEnabled: Boolean = false,
    val isStrictFlattenPdfEnabled: Boolean = false,
    val pendingBatchAttachments: List<PendingBatchAttachment> = emptyList(),
    val isBatchSheetOpen: Boolean = false,
    val isSafetyNumberModalOpen: Boolean = false,
    val isSafetyNumberLoading: Boolean = false,
    val safetyNumber: String = "",
    val qrCodePayload: String = "",
    val isSafetyNumberVerified: Boolean = true,
    val groupMembers: List<GroupMemberItem> = emptyList(),
    val eligibleGroupAddCandidates: List<GroupMemberItem> = emptyList(),
    val groupPolicies: GroupPolicyRecord = GroupPolicyRecord(groupId = ""),
    val downloadingTicketIds: Set<String> = emptySet(),
    val mediaTransfers: Map<String, MediaTransferProgress> = emptyMap(),
    val activeFileError: FileTransferUiError? = null,
    val disclosedMacKeysCount: Int = 0,
    val selectedMessageForActions: ChatMessage? = null,
    val isMessageActionsOpen: Boolean = false,
    val replyingToMessage: ChatMessage? = null,
    val pinnedMessage: ChatMessage? = null,
    val infoMessage: ChatMessage? = null,
    val forwardingMessage: ChatMessage? = null,
    val availableChatsForForward: List<ChatItem> = emptyList(),
    val isThreeDotMenuOpen: Boolean = false,
    val isSearchActive: Boolean = false,
    val searchQuery: String = "",
    val searchMatchIndex: Int = 0,
    val isStarredMessagesOpen: Boolean = false,
    val starredMessages: List<ChatMessage> = emptyList(),
    val focusedMessageId: String? = null,
    val isContactInfoOpen: Boolean = false,
    val isBlocked: Boolean = false,
    val disappearingSeconds: Long = 0L,
    val isConfidential: Boolean = false,
    val isConfidentialInfoOpen: Boolean = false,
    val isMuted: Boolean = false,
    val isDisappearingModalOpen: Boolean = false,
    val isMediaLightboxOpen: Boolean = false,
    val lightboxMediaIndex: Int = 0,
    val activeSingleViewerMessage: ChatMessage? = null,
    val viewOnceLocalFilePath: String? = null,
    val conversationMediaMessages: List<ChatMessage> = emptyList(),
    val keyChangeWarning: String? = null,
    val continuityNotice: String? = null,
    val ktGossipAlert: String? = null,
    val isRecordingVoice: Boolean = false,
    val isRecordingLocked: Boolean = false,
    val recordingDurationMs: Long = 0L,
    val recordingAmplitude: Float = 0f,
    val playingMessageId: String? = null,
    val isAudioPlaying: Boolean = false,
    val audioPositionMs: Long = 0L,
    val audioDurationMs: Long = 0L,
    val audioPlaybackSpeed: Float = 1.0f,
    val blockedGroupIdentifiers: Set<String> = emptySet(),
    val blockedGroupMode: BlockedGroupMessageMode = BlockedGroupMessageMode.FOLD_RED,
    val activeReminderMessageIds: Set<String> = emptySet(),
    val dismissedReminderSuggestionIds: Set<String> = emptySet(),
    val reminderSheetTarget: SetReminderSheetTarget? = null,
    val isSavedRemindersOpen: Boolean = false,
    val demoSavedReminderItems: List<SavedReminderUiItem> = emptyList(),
    val activeScheduledCount: Int = 0,
    val nextScheduledSendLabel: String? = null,
    val scheduleSheetTarget: ScheduleMessageSheetTarget? = null,
    val isSavedScheduledOpen: Boolean = false,
    val demoSavedScheduledItems: List<SavedScheduledUiItem> = emptyList(),
    val pollSummariesByMessageId: Map<String, PollUiSummary> = emptyMap(),
    val pinnedPollSummary: PollUiSummary? = null,
    val createPollState: CreatePollUiState = CreatePollUiState(),
    val activeViewVotesPollId: String? = null,
    val activeVoteNotePollId: String? = null,
    val activeSuggestOptionPollId: String? = null
)

enum class CreatePollStep {
    MODE, COMPOSE, CREATED, SETTINGS
}

@Immutable
data class CreatePollUiState(
    val isOpen: Boolean = false,
    val step: CreatePollStep = CreatePollStep.MODE,
    val draft: CreatePollDraft = CreatePollDraft(),
    val isCreating: Boolean = false,
    val stagedPayload: PollWirePayload? = null,
    val creatorRole: String = "MEMBER",
    val validationError: String? = null
)

/**
 * Shared UI test / Compose Preview conversation fixtures rendered in UI Test Mode (TEST-8842-DEM9)
 * and Android Studio @Preview canvases without touching production SQLCipher storage or network.
 */
object DemoTestChatData {

    const val DEMO_CHAT_ALICE_ID = "demo_chat_alice"
    const val DEMO_GROUP_CORE_ID = "demo_group_core"
    const val DEMO_CHAT_CHARLIE_ID = "demo_chat_charlie"

    val demoGroupMembers = listOf(
        GroupMemberItem("self", "You", "@demo_user", GroupRole.OWNER, "ME", Color(0xFFEFF7F9), Color(0xFF1E758C)),
        GroupMemberItem("m_alice", "Alice Rivera", "@alice", GroupRole.ADMIN, "AR", Color(0xFFE0E7FF), Color(0xFF4338CA)),
        GroupMemberItem("m_charlie", "Charlie Brooks", "@charlie", GroupRole.MEMBER, "CB", Color(0xFFFEF3C7), Color(0xFF92400E)),
        GroupMemberItem("m_elena", "Elena Rostova", "@elena", GroupRole.MEMBER, "ER", Color(0xFFEDE9FE), Color(0xFF6D28D9))
    )

    val demoChats: List<ChatItem> by lazy {
        listOf(
            ChatItem(
                id = DEMO_CHAT_ALICE_ID,
                name = "Alice Rivera",
                username = "@alice",
                initials = "AR",
                isGroup = false,
                lastMessage = "Sent the design notes and a voice memo",
                time = "10:42 AM",
                unreadCount = 2,
                isPinned = true,
                isVerified = true,
                safetyNumber = "48291 03948 57192 60481 73920 11847 59302 84716 92034 61528 74910 38264"
            ),
            ChatItem(
                id = DEMO_GROUP_CORE_ID,
                name = "Product Team",
                username = "@eng_core",
                initials = "PT",
                isGroup = true,
                lastMessage = "@demo_user Please check layouts before 4 PM.",
                time = "9:15 AM",
                unreadCount = 1,
                isPinned = false,
                isMuted = true,
                isVerified = true,
                groupMembers = demoGroupMembers,
                unreadMentionCount = 1
            ),
            ChatItem(
                id = DEMO_CHAT_CHARLIE_ID,
                name = "Charlie Brooks",
                username = "@charlie",
                initials = "CB",
                isGroup = false,
                lastMessage = "Sounds good, let me know when you're free",
                time = "Yesterday",
                unreadCount = 0,
                isPinned = false,
                isVerified = true,
                safetyNumber = "77102 99410 31827 55601 84729 20193 66402 18592 73014 82910 46572 91038"
            )
        )
    }

    val demoContacts: List<ContactEntry> by lazy {
        listOf(
            ContactEntry(name = "Alice Rivera", sovereignId = "@alice • Verified", isVerified = true),
            ContactEntry(name = "Charlie Brooks", sovereignId = "@charlie • Verified", isVerified = true),
            ContactEntry(name = "Elena Rostova", sovereignId = "@elena • Verified", isVerified = true)
        )
    }

    fun getInitialMessages(chatId: String, nowMs: Long = System.currentTimeMillis()): List<ChatMessage> {
        val yesterdayMs = nowMs - 86_400_000L
        return when (chatId) {
            DEMO_GROUP_CORE_ID -> listOf(
                ChatMessage(
                    id = "demo_grp_sys_1",
                    text = "Group created",
                    senderName = "System",
                    isFromMe = false,
                    timestamp = "9:00 AM",
                    timestampMillis = yesterdayMs,
                    messageType = "SYSTEM"
                ),
                ChatMessage(
                    id = "demo_grp_1",
                    text = "Morning everyone! Updated the draft screens for today's sync.",
                    senderName = "@alice",
                    isFromMe = false,
                    timestamp = "9:10 AM",
                    timestampMillis = nowMs - 900_000L,
                    isPinned = true,
                    senderDisplayName = "Alice Rivera",
                    senderAccountId = "m_alice",
                    senderUsername = "@alice"
                ),
                ChatMessage(
                    id = "demo_grp_2",
                    text = LithoqRichTextCodec.encode(
                        body = "@demo_user Looks clean — let's review the layouts before 4 PM.",
                        spans = emptyList(),
                        mentions = listOf(
                            LithoqMentionSpan(
                                start = 0,
                                end = 10,
                                targetType = MentionTargetType.USER,
                                targetAccountId = "self",
                                targetUsername = "demo_user"
                            )
                        )
                    ),
                    senderName = "@charlie",
                    isFromMe = false,
                    timestamp = "9:12 AM",
                    timestampMillis = nowMs - 600_000L,
                    status = "DELIVERED",
                    isRead = false,
                    replyToId = "demo_grp_1",
                    replyToSender = "@alice",
                    replyToText = "Morning everyone! Updated the draft screens for today's sync.",
                    senderDisplayName = "Charlie Brooks",
                    senderAccountId = "m_charlie",
                    senderUsername = "@charlie",
                    mentionsMe = true
                ),
                ChatMessage(
                    id = "demo_grp_3",
                    text = "Perfect, I'll bring the mobile checklist too.",
                    senderName = "Me",
                    isFromMe = true,
                    timestamp = "9:15 AM",
                    timestampMillis = nowMs - 300_000L,
                    status = "READ",
                    isDelivered = true,
                    isRead = true,
                    isStarred = true
                )
            )
            DEMO_CHAT_CHARLIE_ID -> listOf(
                ChatMessage(
                    id = "demo_ch_1",
                    text = "Hey, are we still on for Thursday?",
                    senderName = "Charlie Brooks",
                    isFromMe = false,
                    timestamp = "Yesterday",
                    timestampMillis = yesterdayMs
                ),
                ChatMessage(
                    id = "demo_ch_2",
                    text = "Sounds good, let me know when you're free",
                    senderName = "Me",
                    isFromMe = true,
                    timestamp = "Yesterday",
                    timestampMillis = yesterdayMs + 120_000L,
                    status = "DELIVERED",
                    isDelivered = true,
                    isRead = false
                )
            )
            else -> listOf(
                ChatMessage(
                    id = "demo_msg_1",
                    text = "Hey! Just landed — do you have a minute to catch up later?",
                    senderName = "Alice Rivera",
                    isFromMe = false,
                    timestamp = "6:18 PM",
                    timestampMillis = yesterdayMs,
                    isPinned = true
                ),
                ChatMessage(
                    id = "demo_msg_2",
                    text = "Yes! Free after 6 PM today.",
                    senderName = "Me",
                    isFromMe = true,
                    timestamp = "6:20 PM",
                    timestampMillis = yesterdayMs + 120_000L,
                    status = "READ",
                    isDelivered = true,
                    isRead = true
                ),
                ChatMessage(
                    id = "demo_msg_3",
                    text = "Great, I'll send the file over in a bit.",
                    senderName = "Me",
                    isFromMe = true,
                    timestamp = "10:36 AM",
                    timestampMillis = nowMs - 360_000L,
                    status = "READ",
                    isDelivered = true,
                    isRead = true,
                    isStarred = true,
                    replyToId = "demo_msg_1",
                    replyToSender = "Alice Rivera",
                    replyToText = "Hey! Just landed — do you have a minute to catch up later?"
                ),
                ChatMessage(
                    id = "demo_msg_4",
                    text = "[MEDIA:audio/mp4:demo_voice_01:token:key:hash:voice_note_preview.m4a]",
                    senderName = "Alice Rivera",
                    isFromMe = false,
                    timestamp = "10:38 AM",
                    timestampMillis = nowMs - 240_000L
                ),
                ChatMessage(
                    id = "demo_msg_5",
                    text = "[MEDIA:application/pdf:demo_doc_02:token:key:hash:Project_Notes.pdf]",
                    senderName = "Me",
                    isFromMe = true,
                    timestamp = "10:40 AM",
                    timestampMillis = nowMs - 120_000L,
                    status = "DELIVERED",
                    isDelivered = true,
                    isRead = false,
                    expiresAt = nowMs + 86_400_000L
                ),
                ChatMessage(
                    id = "demo_msg_6",
                    text = "Sent the design notes and a voice memo",
                    senderName = "Alice Rivera",
                    isFromMe = false,
                    timestamp = "10:42 AM",
                    timestampMillis = nowMs - 30_000L
                )
            )
        }
    }
}
