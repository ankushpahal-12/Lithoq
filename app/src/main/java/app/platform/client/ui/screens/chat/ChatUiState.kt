package app.platform.client.ui.screens.chat

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import app.platform.client.core.database.dao.GroupPolicyRecord
import app.platform.client.core.network.api.MediaTransferProgress
import app.platform.client.core.notifications.BlockedGroupMessageMode
import app.platform.client.ui.screens.chat.components.ContactEntry
import app.platform.client.ui.screens.chat.components.FileTransferUiError
import app.platform.client.ui.screens.chat.components.group.GroupMemberItem
import app.platform.client.ui.screens.chat.components.group.GroupRole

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
    val isReplyTargetBlocked: Boolean = false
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
    val disappearingSeconds: Long = 0L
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
    val statusSubtitle: String = "Online • End-to-End Encrypted",
    val messages: List<ChatMessage> = emptyList(),
    val inputText: String = "",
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
    val blockedGroupMode: BlockedGroupMessageMode = BlockedGroupMessageMode.FOLD_RED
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
        GroupMemberItem("m_alice", "Alice Vance", "@alice", GroupRole.ADMIN, "AV", Color(0xFFE0E7FF), Color(0xFF4338CA)),
        GroupMemberItem("m_charlie", "Charlie Crypto", "@charlie", GroupRole.MEMBER, "CC", Color(0xFFFEF3C7), Color(0xFF92400E)),
        GroupMemberItem("m_elena", "Elena Rostova", "@elena", GroupRole.MEMBER, "ER", Color(0xFFEDE9FE), Color(0xFF6D28D9))
    )

    val demoChats: List<ChatItem> by lazy {
        listOf(
            ChatItem(
                id = DEMO_CHAT_ALICE_ID,
                name = "Alice Vance",
                username = "@alice",
                initials = "AV",
                isGroup = false,
                lastMessage = "Sent an encrypted voice note & PDF spec",
                time = "10:42 AM",
                unreadCount = 2,
                isPinned = true,
                isVerified = true,
                safetyNumber = "48291 03948 57192 60481 73920 11847 59302 84716 92034 61528 74910 38264"
            ),
            ChatItem(
                id = DEMO_GROUP_CORE_ID,
                name = "Engineering Core",
                username = "@eng_core",
                initials = "EC",
                isGroup = true,
                lastMessage = "@alice: All updates verified and ready.",
                time = "9:15 AM",
                unreadCount = 1,
                isPinned = false,
                isVerified = true,
                groupMembers = demoGroupMembers
            ),
            ChatItem(
                id = DEMO_CHAT_CHARLIE_ID,
                name = "Charlie Crypto",
                username = "@charlie",
                initials = "CC",
                isGroup = false,
                lastMessage = "Strict DoH + Sphinx relay checks look clean.",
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
            ContactEntry(name = "Alice Vance", sovereignId = "@alice • VERIFIED", isVerified = true),
            ContactEntry(name = "Charlie Crypto", sovereignId = "@charlie • VERIFIED", isVerified = true),
            ContactEntry(name = "Elena Rostova", sovereignId = "@elena • VERIFIED", isVerified = true)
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
                    text = "Morning team! All Sphinx onion file relays are green on Android.",
                    senderName = "@alice",
                    isFromMe = false,
                    timestamp = "9:10 AM",
                    timestampMillis = nowMs - 900_000L,
                    isPinned = true,
                    senderDisplayName = "Alice Vance",
                    senderAccountId = "m_alice",
                    senderUsername = "@alice"
                ),
                ChatMessage(
                    id = "demo_grp_2",
                    text = "Confirmed — Fail-Closed build audit and DoH fallback verified too.",
                    senderName = "@charlie",
                    isFromMe = false,
                    timestamp = "9:12 AM",
                    timestampMillis = nowMs - 600_000L,
                    replyToId = "demo_grp_1",
                    replyToSender = "@alice",
                    replyToText = "Morning team! All Sphinx onion file relays are green on Android.",
                    senderDisplayName = "Charlie Crypto",
                    senderAccountId = "m_charlie",
                    senderUsername = "@charlie"
                ),
                ChatMessage(
                    id = "demo_grp_3",
                    text = "Awesome! Let's run a final UI walkthrough across phone and foldable widths.",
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
                    text = "Strict DoH + Sphinx relay checks look clean.",
                    senderName = "Charlie Crypto",
                    isFromMe = false,
                    timestamp = "Yesterday",
                    timestampMillis = yesterdayMs
                ),
                ChatMessage(
                    id = "demo_ch_2",
                    text = "Great, keep automatic failover armed in release builds.",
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
                    text = "Hey! PQXDH session initialized. ML-KEM-1024 + Curve25519 keys verified cleanly.",
                    senderName = "Alice Vance",
                    isFromMe = false,
                    timestamp = "6:18 PM",
                    timestampMillis = yesterdayMs,
                    isPinned = true
                ),
                ChatMessage(
                    id = "demo_msg_2",
                    text = "Confirmed — Key Transparency inclusion proof matched silently in the background.",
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
                    text = "Let's test quoted replies, voice notes, PDF attachments, and responsive bubbles right here.",
                    senderName = "Me",
                    isFromMe = true,
                    timestamp = "10:36 AM",
                    timestampMillis = nowMs - 360_000L,
                    status = "READ",
                    isDelivered = true,
                    isRead = true,
                    isStarred = true,
                    replyToId = "demo_msg_1",
                    replyToSender = "Alice Vance",
                    replyToText = "Hey! PQXDH session initialized. ML-KEM-1024 + Curve25519 keys verified cleanly."
                ),
                ChatMessage(
                    id = "demo_msg_4",
                    text = "[MEDIA:audio/mp4:demo_voice_01:token:key:hash:voice_note_preview.m4a]",
                    senderName = "Alice Vance",
                    isFromMe = false,
                    timestamp = "10:38 AM",
                    timestampMillis = nowMs - 240_000L
                ),
                ChatMessage(
                    id = "demo_msg_5",
                    text = "[MEDIA:application/pdf:demo_doc_02:token:key:hash:Lithoq_ZeroTrust_Architecture.pdf]",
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
                    text = "Looks super clean! Long-press any bubble to test Reply, Pin, Star, Info, Forward, or Delete.",
                    senderName = "Alice Vance",
                    isFromMe = false,
                    timestamp = "10:42 AM",
                    timestampMillis = nowMs - 30_000L
                )
            )
        }
    }
}
